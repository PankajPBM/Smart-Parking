package com.smartparking.app.license

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.smartparking.app.security.SecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

/**
 * Hardened License Client for PB Systems Central License Authority.
 * - Hardware-backed AES-256-GCM EncryptedSharedPreferences vault (auto-migrates legacy vault)
 * - RSA-2048 SHA256withRSA server attestation + random challenge nonce verification
 * - 72-hour offline grace period & server-clock rollback protection
 */
class PbLicenseService(private val context: Context) {

    private val prefs: SharedPreferences = openSecureVault(context)

    val trialManager: PersistentTrialManager = PersistentTrialManager(context)

    companion object {
        const val BASE_URL = "https://pblicense.prakashkushwaha77.com.np"
        const val PRODUCT_CODE = "SMART_PARKING"
        const val PRODUCT_NAME = "Smart Parking (SUNMI POS)"

        private const val LEGACY_VAULT_NAME = "pb_sp_license_vault"
        private const val SECURE_VAULT_NAME = "pb_sp_license_vault_enc"

        private const val PREF_IS_ACTIVATED = "is_license_activated"
        private const val PREF_LICENSE_KEY = "activated_license_key"
        private const val PREF_CUSTOMER_NAME = "activated_customer_name"
        private const val PREF_CONTACT_EMAIL = "activated_contact_email"
        private const val PREF_CONTACT_PHONE = "activated_contact_phone"
        private const val PREF_BOUND_HARDWARE = "activated_bound_hardware"
        private const val PREF_MAX_DEVICES = "activated_max_devices"
        private const val PREF_ACTIVE_DEVICES = "activated_active_devices"
        private const val PREF_DEVICE_NAME = "activated_device_name"
        private const val PREF_LICENSE_TYPE = "activated_license_type"
        private const val PREF_EXPIRY_UTC = "activated_expiry_utc"
        private const val PREF_STATUS = "activated_status"
        private const val PREF_NOTES = "activated_notes"
        private const val PREF_PRODUCT_NAME = "activated_product_name"
        private const val PREF_LICENSE_ENVELOPE = "activated_license_envelope"
        private const val PREF_LAST_HEARTBEAT = "last_heartbeat_time"
        private const val PREF_LICENSE_HMAC = "activated_license_seal_hmac"
        private const val PREF_REVOKED_REASON = "revoked_reason_notice"

        // RSA-2048 server-signed attestation fields
        private const val PREF_ATTEST_PAYLOAD = "server_attest_payload"
        private const val PREF_ATTEST_SIG = "server_attest_sig"
        private const val PREF_LAST_SERVER_EPOCH = "last_verified_server_epoch"

        // 72-hour offline verification grace period so removed devices cannot run offline indefinitely
        private const val OFFLINE_GRACE_PERIOD_MS = 72L * 60L * 60L * 1000L
        // Maximum allowed device clock lag behind verified server time (2 hours)
        private const val CLOCK_ROLLBACK_TOLERANCE_MS = 2L * 60L * 60L * 1000L

        @Volatile
        private var INSTANCE: PbLicenseService? = null

        fun getInstance(context: Context): PbLicenseService {
            return INSTANCE ?: synchronized(this) {
                val instance = PbLicenseService(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }

        private fun openSecureVault(ctx: Context): SharedPreferences {
            return try {
                val masterKey = MasterKey.Builder(ctx)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                val secure = EncryptedSharedPreferences.create(
                    ctx,
                    SECURE_VAULT_NAME,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
                migrateLegacyVaultIfNeeded(ctx, secure)
                secure
            } catch (_: Throwable) {
                // Fallback on older SUNMI ROMs with restricted Keystore providers
                ctx.getSharedPreferences(LEGACY_VAULT_NAME, Context.MODE_PRIVATE)
            }
        }

        private fun migrateLegacyVaultIfNeeded(ctx: Context, secure: SharedPreferences) {
            val legacy = ctx.getSharedPreferences(LEGACY_VAULT_NAME, Context.MODE_PRIVATE)
            if (legacy.all.isEmpty()) return
            if (secure.contains(PREF_IS_ACTIVATED) || secure.contains(PREF_REVOKED_REASON)) {
                legacy.edit().clear().apply()
                return
            }
            val editor = secure.edit()
            for ((k, v) in legacy.all) {
                when (v) {
                    is Boolean -> editor.putBoolean(k, v)
                    is Int -> editor.putInt(k, v)
                    is Long -> editor.putLong(k, v)
                    is Float -> editor.putFloat(k, v)
                    is String -> editor.putString(k, v)
                }
            }
            editor.apply()
            legacy.edit().clear().apply()
        }
    }

    sealed class LicenseState {
        data class ProActive(
            val licenseKey: String,
            val customerName: String,
            val contactEmail: String = "",
            val contactPhone: String = "",
            val boundHardware: String = "",
            val maxDevices: Int = 1,
            val activeDevices: Int = 1,
            val deviceName: String = "",
            val licenseType: String = "PERPETUAL",
            val expiryDate: String = "Lifetime",
            val daysRemaining: Int? = null,
            val status: String = "Active",
            val notes: String = "",
            val productName: String = PRODUCT_NAME
        ) : LicenseState()

        data class TrialActive(
            val daysRemaining: Int,
            val expiryDate: String,
            val startDate: String,
            val boundHardware: String = "",
            val totalDays: Int = 7,
            val productName: String = PRODUCT_NAME
        ) : LicenseState()

        data class Expired(
            val reason: String,
            val expiryDate: String,
            val customerName: String = "",
            val boundHardware: String = "",
            val productName: String = PRODUCT_NAME
        ) : LicenseState()
    }

    data class ActivationResult(
        val success: Boolean,
        val message: String,
        val customerName: String? = null,
        val licenseType: String? = null,
        val expiryDate: String? = null,
        val contactEmail: String? = null,
        val maxDevices: Int? = null
    )

    private fun verifyStoredAttestation(
        payload: String,
        sig: String,
        expectedKey: String,
        expectedHw: String,
        expectedNonce: String? = null
    ): Long? {
        if (!SecurityGuard.verifyRsaSignature(payload, sig)) return null
        val parts = payload.split("|")
        // PB_SP_V2|licenseKey|boundHardware|expiryUtc_or_LIFETIME|valid|serverEpochMs|nonce|maxDevices|status
        if (parts.size < 9 || parts[0] != "PB_SP_V2") return null
        if (!parts[1].equals(expectedKey, ignoreCase = true)) return null
        if (!parts[2].equals(expectedHw, ignoreCase = true)) return null
        if (parts[4] != "1") return null
        val serverEpochMs = parts[5].toLongOrNull() ?: return null
        if (expectedNonce != null && parts[6] != expectedNonce) return null
        return serverEpochMs
    }

    /**
     * Determines current operational license state (RSA-verified Pro -> Server-Synced 7-Day Trial -> Expired)
     */
    fun getLicenseState(): LicenseState {
        // Distributed silent integrity audit inside license gate
        val integrity = SecurityGuard.verifyAppIntegrity(context, enforceHardExit = true)
        if (integrity.isTampered) {
            return LicenseState.Expired(
                reason = "Application integrity verification failed",
                expiryDate = "Blocked",
                customerName = "",
                boundHardware = "",
                productName = PRODUCT_NAME
            )
        }

        val currentHw = MachineFingerprint.getHardwareId(context)
        val isActivated = prefs.getBoolean(PREF_IS_ACTIVATED, false)

        if (isActivated) {
            val key = prefs.getString(PREF_LICENSE_KEY, "") ?: ""
            val customer = prefs.getString(PREF_CUSTOMER_NAME, "Licensed Customer") ?: "Licensed Customer"
            val email = prefs.getString(PREF_CONTACT_EMAIL, "") ?: ""
            val phone = prefs.getString(PREF_CONTACT_PHONE, "") ?: ""
            val boundHw = prefs.getString(PREF_BOUND_HARDWARE, "") ?: currentHw
            val maxDev = prefs.getInt(PREF_MAX_DEVICES, 1)
            val activeDevs = prefs.getInt(PREF_ACTIVE_DEVICES, 1)
            val devName = prefs.getString(PREF_DEVICE_NAME, "") ?: ""
            val type = prefs.getString(PREF_LICENSE_TYPE, "PERPETUAL") ?: "PERPETUAL"
            val status = prefs.getString(PREF_STATUS, "Active") ?: "Active"
            val notes = prefs.getString(PREF_NOTES, "") ?: ""
            val prodName = prefs.getString(PREF_PRODUCT_NAME, PRODUCT_NAME) ?: PRODUCT_NAME
            val expiryUtc = prefs.getString(PREF_EXPIRY_UTC, null)
            val lastHeartbeat = prefs.getLong(PREF_LAST_HEARTBEAT, 0L)
            val lastServerEpoch = prefs.getLong(PREF_LAST_SERVER_EPOCH, 0L)

            // Hardware lock verification (prevents cloning prefs from another SUNMI device)
            if (!boundHw.equals(currentHw, ignoreCase = true)) {
                return LicenseState.Expired(
                    reason = "Terminal hardware binding mismatch",
                    expiryDate = "Revoked",
                    customerName = customer,
                    boundHardware = currentHw,
                    productName = prodName
                )
            }

            // 1. Verify RSA-2048 Server Attestation if present (mandatory on all v1.2.7+ activations & heartbeats)
            val attestPayload = prefs.getString(PREF_ATTEST_PAYLOAD, null)
            val attestSig = prefs.getString(PREF_ATTEST_SIG, null)
            if (!attestPayload.isNullOrBlank() || !attestSig.isNullOrBlank()) {
                val verifiedEpoch = if (!attestPayload.isNullOrBlank() && !attestSig.isNullOrBlank()) {
                    verifyStoredAttestation(attestPayload, attestSig, key, currentHw, expectedNonce = null)
                } else null
                if (verifiedEpoch == null) {
                    return LicenseState.Expired(
                        reason = "Security integrity violation: Invalid license signature",
                        expiryDate = "Revoked",
                        customerName = customer,
                        boundHardware = currentHw,
                        productName = prodName
                    )
                }
            }

            // 2. Cryptographic Vault Seal Verification (native-peppered HMAC; allows 1-time legacy migration until first heartbeat)
            val storedHmac = prefs.getString(PREF_LICENSE_HMAC, null)
            val expectedNativeHmac = SecurityGuard.computeLicenseHmac(key, boundHw, expiryUtc ?: "LIFETIME")
            val expectedLegacyHmac = SecurityGuard.computeLegacyLicenseHmac(key, boundHw, expiryUtc ?: "LIFETIME")
            val hmacValid = storedHmac != null && (
                storedHmac == expectedNativeHmac ||
                    (attestPayload.isNullOrBlank() && storedHmac == expectedLegacyHmac)
            )
            if (!hmacValid) {
                return LicenseState.Expired(
                    reason = "Security integrity violation: Tampered license credentials detected",
                    expiryDate = "Revoked",
                    customerName = customer,
                    boundHardware = currentHw,
                    productName = prodName
                )
            }

            // 3. Server-Clock Rollback Detection
            val deviceNow = System.currentTimeMillis()
            if (lastServerEpoch > 0L && deviceNow < (lastServerEpoch - CLOCK_ROLLBACK_TOLERANCE_MS)) {
                return LicenseState.Expired(
                    reason = "Device clock mismatch detected. Please enable automatic date & time and tap Refresh.",
                    expiryDate = "Clock Check Required",
                    customerName = customer,
                    boundHardware = currentHw,
                    productName = prodName
                )
            }
            val effectiveNow = max(deviceNow, lastServerEpoch)

            // 4. 72-Hour Offline Verification Grace Period Check
            if (lastHeartbeat > 0L && (effectiveNow - lastHeartbeat) > OFFLINE_GRACE_PERIOD_MS) {
                return LicenseState.Expired(
                    reason = "Offline verification required (72h limit reached). Connect to internet and tap Refresh to verify this terminal seat.",
                    expiryDate = expiryUtc?.let { formatIsoToReadable(it) } ?: "Online Check Required",
                    customerName = customer,
                    boundHardware = currentHw,
                    productName = prodName
                )
            }

            var daysRemaining: Int? = null
            if (!expiryUtc.isNullOrBlank()) {
                val expiryEpoch = parseUtcDate(expiryUtc)
                if (expiryEpoch != null) {
                    val diff = expiryEpoch - effectiveNow
                    daysRemaining = (diff / (1000L * 60L * 60L * 24L)).toInt()
                    if (diff <= 0) {
                        val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                        return LicenseState.Expired(
                            reason = "Pro subscription period has ended",
                            expiryDate = dateFormat.format(Date(expiryEpoch)),
                            customerName = customer,
                            boundHardware = currentHw,
                            productName = prodName
                        )
                    }
                }
            }

            return LicenseState.ProActive(
                licenseKey = key,
                customerName = customer,
                contactEmail = email,
                contactPhone = phone,
                boundHardware = boundHw,
                maxDevices = maxDev,
                activeDevices = activeDevs,
                deviceName = devName,
                licenseType = type,
                expiryDate = expiryUtc?.let { formatIsoToReadable(it) } ?: "Lifetime / Perpetual",
                daysRemaining = daysRemaining,
                status = status,
                notes = notes,
                productName = prodName
            )
        }

        val revokedNotice = prefs.getString(PREF_REVOKED_REASON, null)
        if (!revokedNotice.isNullOrBlank()) {
            return LicenseState.Expired(
                reason = revokedNotice,
                expiryDate = "Deactivated",
                customerName = prefs.getString(PREF_CUSTOMER_NAME, "Terminal Deactivated") ?: "Terminal Deactivated",
                boundHardware = currentHw,
                productName = PRODUCT_NAME
            )
        }

        val trialStatus = trialManager.getTrialStatus()
        return if (trialStatus.isTrialActive) {
            LicenseState.TrialActive(
                daysRemaining = trialStatus.daysRemaining,
                expiryDate = trialStatus.expiryDateFormatted,
                startDate = trialStatus.startDateFormatted,
                boundHardware = currentHw,
                totalDays = trialStatus.totalDays,
                productName = PRODUCT_NAME
            )
        } else {
            val reason = if (trialStatus.isClockTampered) {
                "System clock manipulation detected"
            } else {
                "7-Day Trial period has completed"
            }
            LicenseState.Expired(
                reason = reason,
                expiryDate = trialStatus.expiryDateFormatted,
                customerName = "Trial User",
                boundHardware = currentHw,
                productName = PRODUCT_NAME
            )
        }
    }

    /**
     * Activates license online using PB License Cloud Authority with RSA-2048 challenge-nonce verification.
     */
    suspend fun activateOnline(licenseKey: String): ActivationResult = withContext(Dispatchers.IO) {
        val cleanKey = licenseKey.trim().uppercase(Locale.US)
        val machineHash = MachineFingerprint.getHardwareId(context)

        if (cleanKey.isBlank()) {
            return@withContext ActivationResult(false, "License key cannot be empty.")
        }

        val nonce = SecurityGuard.generateNonce()

        try {
            val url = URL("$BASE_URL/api/v1/activate-online")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }

            val requestJson = JSONObject().apply {
                put("licenseKey", cleanKey)
                put("machineHash", machineHash)
                put("hostName", "${Build.MANUFACTURER} ${Build.MODEL}")
                put("clientVersion", com.smartparking.app.BuildConfig.VERSION_NAME)
                put("appVersion", com.smartparking.app.BuildConfig.VERSION_NAME)
                put("productCode", PRODUCT_CODE)
                put("nonce", nonce)
            }

            OutputStreamWriter(conn.outputStream, "UTF-8").use { writer ->
                writer.write(requestJson.toString())
                writer.flush()
            }

            val responseCode = conn.responseCode
            val stream = if (responseCode in 200..299) conn.inputStream else conn.errorStream
            val responseText = BufferedReader(InputStreamReader(stream, "UTF-8")).use { it.readText() }

            val json = JSONObject(responseText)
            val success = json.optBoolean("success", false)
            val message = json.optString("message", "Activation response received.")

            if (success) {
                val boundHardware = json.optString("boundHardware", machineHash)
                val attestPayload = json.optString("attestPayload", "")
                val attestSignature = json.optString("attestSignature", "")

                // Mandatory cryptographic verification of server RSA-2048 signature + challenge nonce
                val verifiedServerEpoch = verifyStoredAttestation(
                    payload = attestPayload,
                    sig = attestSignature,
                    expectedKey = cleanKey,
                    expectedHw = machineHash,
                    expectedNonce = nonce
                )
                if (verifiedServerEpoch == null) {
                    return@withContext ActivationResult(
                        success = false,
                        message = "Server signature verification failed. Please ensure you have a direct internet connection."
                    )
                }

                val customerName = json.optString("customerName", "Valued Customer")
                val contactEmail = json.optString("contactEmail", "")
                val contactPhone = json.optString("contactPhone", "")
                val maxDevices = json.optInt("maxDevices", 1)
                val activeDevices = json.optInt("activeDevices", 1)
                val deviceName = json.optString("deviceName", "${Build.MANUFACTURER} ${Build.MODEL}")
                val licenseType = json.optString("licenseType", "PERPETUAL")
                val status = json.optString("status", "Active")
                val notes = json.optString("notes", "")
                val productName = json.optString("productName", PRODUCT_NAME)
                val expiryUtc = json.optString("expiryUtc", "").takeIf { it != "null" && it.isNotBlank() }
                val licenseEnvelope = json.optString("licenseFileContent", "")
                val sealHmac = SecurityGuard.computeLicenseHmac(
                    cleanKey, boundHardware, expiryUtc ?: "LIFETIME"
                )

                prefs.edit()
                    .remove(PREF_REVOKED_REASON)
                    .putBoolean(PREF_IS_ACTIVATED, true)
                    .putString(PREF_LICENSE_KEY, cleanKey)
                    .putString(PREF_CUSTOMER_NAME, customerName)
                    .putString(PREF_CONTACT_EMAIL, contactEmail)
                    .putString(PREF_CONTACT_PHONE, contactPhone)
                    .putString(PREF_BOUND_HARDWARE, boundHardware)
                    .putInt(PREF_MAX_DEVICES, maxDevices)
                    .putInt(PREF_ACTIVE_DEVICES, activeDevices)
                    .putString(PREF_DEVICE_NAME, deviceName)
                    .putString(PREF_LICENSE_TYPE, licenseType)
                    .putString(PREF_EXPIRY_UTC, expiryUtc)
                    .putString(PREF_STATUS, status)
                    .putString(PREF_NOTES, notes)
                    .putString(PREF_PRODUCT_NAME, productName)
                    .putString(PREF_LICENSE_ENVELOPE, licenseEnvelope)
                    .putString(PREF_LICENSE_HMAC, sealHmac)
                    .putString(PREF_ATTEST_PAYLOAD, attestPayload)
                    .putString(PREF_ATTEST_SIG, attestSignature)
                    .putLong(PREF_LAST_SERVER_EPOCH, verifiedServerEpoch)
                    .putLong(PREF_LAST_HEARTBEAT, verifiedServerEpoch)
                    .apply()

                val readableExpiry = expiryUtc?.let { formatIsoToReadable(it) } ?: "Lifetime"
                ActivationResult(
                    success = true,
                    message = message,
                    customerName = customerName,
                    licenseType = licenseType,
                    expiryDate = readableExpiry,
                    contactEmail = contactEmail,
                    maxDevices = maxDevices
                )
            } else {
                ActivationResult(false, message)
            }
        } catch (e: Exception) {
            ActivationResult(
                success = false,
                message = "Connection error: ${e.localizedMessage ?: "Unable to reach licensing server. Please check internet connection."}"
            )
        }
    }

    /**
     * Heartbeat check to sync license validity, verify RSA attestation & detect remote revocation.
     */
    suspend fun sendHeartbeat(): Boolean = withContext(Dispatchers.IO) {
        val isActivated = prefs.getBoolean(PREF_IS_ACTIVATED, false)
        if (!isActivated) return@withContext false
        val key = prefs.getString(PREF_LICENSE_KEY, null) ?: return@withContext false
        val machineHash = MachineFingerprint.getHardwareId(context)
        val nonce = SecurityGuard.generateNonce()

        try {
            val url = URL("$BASE_URL/api/v1/heartbeat")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 10000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }

            val uptimeMinutes = (android.os.SystemClock.elapsedRealtime() / 60000L).toInt()
            val metricsObj = JSONObject().apply {
                put("machineName", prefs.getString(PREF_DEVICE_NAME, null)?.ifBlank { null } ?: "${Build.MANUFACTURER} ${Build.MODEL}")
                put("osVersion", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                put("uptimeMinutes", uptimeMinutes)
                put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
            }

            try {
                val db = com.smartparking.app.data.local.SmartParkingDatabase.getInstance(context)
                val cal = java.util.Calendar.getInstance().apply {
                    set(java.util.Calendar.HOUR_OF_DAY, 0)
                    set(java.util.Calendar.MINUTE, 0)
                    set(java.util.Calendar.SECOND, 0)
                    set(java.util.Calendar.MILLISECOND, 0)
                }
                val startOfDay = cal.timeInMillis
                val activeParked = db.parkingSessionDao().getCurrentlyParkedCount()
                val todayEntries = db.parkingSessionDao().getTodayEntriesCount(startOfDay)
                val todayExitsList = db.parkingSessionDao().getTodayExits(startOfDay)
                val todayRevenue = todayExitsList.sumOf { it.netAmount.toDoubleOrNull() ?: 0.0 }

                metricsObj.put("activeParked", activeParked)
                metricsObj.put("todayEntries", todayEntries)
                metricsObj.put("todayExits", todayExitsList.size)
                metricsObj.put("todayRevenue", todayRevenue)
            } catch (_: Exception) {}

            val body = JSONObject().apply {
                put("licenseKey", key)
                put("machineHash", machineHash)
                put("productCode", PRODUCT_CODE)
                put("appVersion", com.smartparking.app.BuildConfig.VERSION_NAME)
                put("clientVersion", com.smartparking.app.BuildConfig.VERSION_NAME)
                put("nonce", nonce)
                put("metrics", metricsObj)
            }

            OutputStreamWriter(conn.outputStream).use { it.write(body.toString()) }

            if (conn.responseCode in 200..299) {
                val response = conn.inputStream.bufferedReader().use { it.readText() }
                val json = JSONObject(response)
                val valid = json.optBoolean("valid", false)
                if (!valid) {
                    val reason = json.optString("reason", "REVOKED")
                    val msg = json.optString("message", "").ifBlank {
                        when (reason) {
                            "DEVICE_BLOCKED" -> "This terminal has been permanently blocked by your administrator."
                            "DEVICE_REVOKED" -> "This terminal was deactivated from your Smart Parking portal."
                            "SUSPENDED" -> "Your license has been suspended."
                            "MACHINE_MISMATCH" -> "Terminal hardware binding mismatch."
                            else -> "License is no longer active on this terminal."
                        }
                    }
                    if (reason == "SUSPENDED" || reason == "MACHINE_MISMATCH" || reason == "DEVICE_REVOKED" || reason == "DEVICE_BLOCKED") {
                        revokeLocalActivation(msg)
                    }
                    false
                } else {
                    val attestPayload = json.optString("attestPayload", "")
                    val attestSignature = json.optString("attestSignature", "")
                    val verifiedServerEpoch = verifyStoredAttestation(
                        payload = attestPayload,
                        sig = attestSignature,
                        expectedKey = key,
                        expectedHw = machineHash,
                        expectedNonce = nonce
                    ) ?: return@withContext false

                    val editor = prefs.edit()
                        .remove(PREF_REVOKED_REASON)
                        .putString(PREF_ATTEST_PAYLOAD, attestPayload)
                        .putString(PREF_ATTEST_SIG, attestSignature)
                        .putLong(PREF_LAST_SERVER_EPOCH, verifiedServerEpoch)
                        .putLong(PREF_LAST_HEARTBEAT, verifiedServerEpoch)
                    if (json.has("customerName")) editor.putString(PREF_CUSTOMER_NAME, json.optString("customerName"))
                    if (json.has("contactEmail")) editor.putString(PREF_CONTACT_EMAIL, json.optString("contactEmail"))
                    if (json.has("contactPhone")) editor.putString(PREF_CONTACT_PHONE, json.optString("contactPhone"))
                    if (json.has("boundHardware")) editor.putString(PREF_BOUND_HARDWARE, json.optString("boundHardware"))
                    if (json.has("maxDevices")) editor.putInt(PREF_MAX_DEVICES, json.optInt("maxDevices"))
                    if (json.has("activeDevices")) editor.putInt(PREF_ACTIVE_DEVICES, json.optInt("activeDevices"))
                    if (json.has("deviceName") && !json.isNull("deviceName")) editor.putString(PREF_DEVICE_NAME, json.optString("deviceName"))
                    if (json.has("licenseType")) editor.putString(PREF_LICENSE_TYPE, json.optString("licenseType"))
                    if (json.has("expiryUtc")) editor.putString(PREF_EXPIRY_UTC, json.optString("expiryUtc"))
                    if (json.has("status")) editor.putString(PREF_STATUS, json.optString("status"))
                    if (json.has("notes")) editor.putString(PREF_NOTES, json.optString("notes"))
                    if (json.has("productName")) editor.putString(PREF_PRODUCT_NAME, json.optString("productName"))

                    val updatedExpiry = if (json.has("expiryUtc")) json.optString("expiryUtc") else prefs.getString(PREF_EXPIRY_UTC, null) ?: "LIFETIME"
                    val updatedHw = if (json.has("boundHardware")) json.optString("boundHardware") else prefs.getString(PREF_BOUND_HARDWARE, machineHash) ?: machineHash
                    val sealHmac = SecurityGuard.computeLicenseHmac(key, updatedHw, updatedExpiry)
                    editor.putString(PREF_LICENSE_HMAC, sealHmac)

                    editor.apply()
                    true
                }
            } else {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    fun revokeLocalActivation(reason: String) {
        prefs.edit()
            .putBoolean(PREF_IS_ACTIVATED, false)
            .putString(PREF_STATUS, "Deactivated")
            .putString(PREF_REVOKED_REASON, reason)
            .remove(PREF_ATTEST_PAYLOAD)
            .remove(PREF_ATTEST_SIG)
            .apply()
    }

    suspend fun deactivateOnline(clientPassword: String): ActivationResult = withContext(Dispatchers.IO) {
        val key = prefs.getString(PREF_LICENSE_KEY, null)
            ?: return@withContext ActivationResult(false, "No active license found on this terminal.")
        val machineHash = MachineFingerprint.getHardwareId(context)
        val cleanPw = clientPassword.trim()

        if (cleanPw.isBlank()) {
            return@withContext ActivationResult(false, "Client Portal password is required.")
        }

        try {
            com.smartparking.app.sync.ParkingSyncService.getInstance(context).syncWithCloud()
        } catch (_: Exception) {}

        try {
            val url = URL("$BASE_URL/api/v1/deactivate")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15000
                readTimeout = 15000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }

            val body = JSONObject().apply {
                put("licenseKey", key)
                put("machineHash", machineHash)
                put("password", cleanPw)
            }

            OutputStreamWriter(conn.outputStream, "UTF-8").use {
                it.write(body.toString())
                it.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = BufferedReader(InputStreamReader(stream, "UTF-8")).use { it.readText() }
            val json = JSONObject(responseText)
            val success = json.optBoolean("success", false)
            val message = json.optString("message", if (success) "Terminal deactivated." else "Deactivation failed.")

            if (success) {
                clearLicense()
            }
            ActivationResult(success, message)
        } catch (e: Exception) {
            ActivationResult(
                false,
                "Connection error: ${e.localizedMessage ?: "Unable to reach licensing server."}"
            )
        }
    }

    fun clearLicense() {
        prefs.edit().clear().apply()
    }

    private fun parseUtcDate(isoString: String): Long? {
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                timeZone = java.util.TimeZone.getTimeZone("UTC")
            }
            sdf.parse(isoString.take(19))?.time
        } catch (_: Exception) {
            null
        }
    }

    private fun formatIsoToReadable(isoString: String): String {
        return try {
            val epoch = parseUtcDate(isoString) ?: return isoString
            SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(epoch))
        } catch (_: Exception) {
            isoString
        }
    }
}
