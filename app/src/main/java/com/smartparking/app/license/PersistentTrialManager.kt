package com.smartparking.app.license

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Environment
import com.smartparking.app.security.SecurityGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.math.max

/**
 * Manages the hardware-locked 7-Day Trial for Smart Parking.
 * Combines local persistent storage with Cloudflare D1 RSA-signed server trial attestation
 * so uninstalling/reinstalling or rolling back the clock on SUNMI V2 or V3 cannot reset the trial.
 */
class PersistentTrialManager(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("pb_sp_trial_vault", Context.MODE_PRIVATE)

    companion object {
        const val TRIAL_DURATION_DAYS = 7L
        private const val TRIAL_DURATION_MILLIS = TRIAL_DURATION_DAYS * 24 * 60 * 60 * 1000L
        private const val HMAC_KEY_SEED = "PB-TECH-ZONE-SMART-PARKING-TRIAL-V2026"
        private const val CLOCK_TOLERANCE_MS = 2L * 60L * 60L * 1000L

        private const val PREF_TRIAL_START = "trial_start_epoch"
        private const val PREF_TRIAL_EXPIRY = "trial_expiry_epoch"
        private const val PREF_LAST_SEEN_CLOCK = "trial_last_seen_clock"
        private const val PREF_LAST_SERVER_CLOCK = "trial_last_server_clock"
        private const val PREF_CLOCK_TAMPERED = "trial_clock_tampered"

        private const val FILE_NAME_PRIMARY = ".pb_smart_parking_trial.dat"
        private const val FILE_NAME_BACKUP = ".pb_sp_trial_cache.dat"
    }

    data class TrialStatus(
        val isTrialActive: Boolean,
        val isExpired: Boolean,
        val isClockTampered: Boolean,
        val daysRemaining: Int,
        val startDateFormatted: String,
        val expiryDateFormatted: String,
        val totalDays: Int = 7
    )

    init {
        ensureTrialInitialized()
    }

    @Synchronized
    fun ensureTrialInitialized() {
        val machineHash = MachineFingerprint.getHardwareId(context)
        val now = System.currentTimeMillis()

        val externalRecord = readFromExternalStorage(machineHash)
        val prefStart = prefs.getLong(PREF_TRIAL_START, 0L)
        val prefExpiry = prefs.getLong(PREF_TRIAL_EXPIRY, 0L)

        val resolvedStart: Long
        val resolvedExpiry: Long

        when {
            externalRecord != null -> {
                resolvedStart = if (prefStart in 1 until externalRecord.first) prefStart else externalRecord.first
                resolvedExpiry = resolvedStart + TRIAL_DURATION_MILLIS
                prefs.edit()
                    .putLong(PREF_TRIAL_START, resolvedStart)
                    .putLong(PREF_TRIAL_EXPIRY, resolvedExpiry)
                    .apply()
            }
            prefStart > 0L && prefExpiry > 0L -> {
                resolvedStart = prefStart
                resolvedExpiry = prefExpiry
                writeToExternalStorage(machineHash, resolvedStart, resolvedExpiry)
            }
            else -> {
                resolvedStart = now
                resolvedExpiry = now + TRIAL_DURATION_MILLIS
                prefs.edit()
                    .putLong(PREF_TRIAL_START, resolvedStart)
                    .putLong(PREF_TRIAL_EXPIRY, resolvedExpiry)
                    .putLong(PREF_LAST_SEEN_CLOCK, now)
                    .apply()
                writeToExternalStorage(machineHash, resolvedStart, resolvedExpiry)
            }
        }

        val lastClock = prefs.getLong(PREF_LAST_SEEN_CLOCK, now)
        if (now < resolvedStart - (15 * 60 * 1000L) || now < lastClock - (15 * 60 * 1000L)) {
            prefs.edit().putBoolean(PREF_CLOCK_TAMPERED, true).apply()
        } else {
            prefs.edit().putLong(PREF_LAST_SEEN_CLOCK, now).apply()
        }
    }

    /**
     * Synchronizes trial dates with Cloudflare D1 server-side trial registry (RSA-2048 signed).
     * Prevents trial reset via reinstall even on Android 13 (SUNMI V3) where scoped storage blocks external files.
     */
    suspend fun syncTrialWithServer(): Boolean = withContext(Dispatchers.IO) {
        val machineHash = MachineFingerprint.getHardwareId(context)
        val nonce = SecurityGuard.generateNonce()
        try {
            val url = URL("${PbLicenseService.BASE_URL}/api/v1/parking/trial-check")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10000
                readTimeout = 10000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
            }

            val req = JSONObject().apply {
                put("machineHash", machineHash)
                put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
                put("nonce", nonce)
            }
            OutputStreamWriter(conn.outputStream, "UTF-8").use { it.write(req.toString()) }

            if (conn.responseCode !in 200..299) return@withContext false
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(text)
            if (!json.optBoolean("success", false)) return@withContext false

            val trialPayload = json.optString("trialPayload", "")
            val trialSig = json.optString("trialSignature", "")
            if (!SecurityGuard.verifyRsaSignature(trialPayload, trialSig)) return@withContext false

            // PB_SP_TRIAL_V1|machineHash|firstSeenMs|expiryMs|serverEpochMs|nonce
            val parts = trialPayload.split("|")
            if (parts.size < 6 || parts[0] != "PB_SP_TRIAL_V1") return@withContext false
            if (!parts[1].equals(machineHash, ignoreCase = true)) return@withContext false
            if (parts[5] != nonce) return@withContext false

            val serverFirstSeen = parts[2].toLongOrNull() ?: return@withContext false
            val serverExpiry = parts[3].toLongOrNull() ?: return@withContext false
            val serverNow = parts[4].toLongOrNull() ?: return@withContext false

            val localStart = prefs.getLong(PREF_TRIAL_START, serverFirstSeen)
            val earliestStart = if (localStart in 1 until serverFirstSeen) localStart else serverFirstSeen
            val lockedExpiry = minOf(earliestStart + TRIAL_DURATION_MILLIS, serverExpiry)

            val deviceNow = System.currentTimeMillis()
            val clockRolledBack = deviceNow < (serverNow - CLOCK_TOLERANCE_MS)

            prefs.edit()
                .putLong(PREF_TRIAL_START, earliestStart)
                .putLong(PREF_TRIAL_EXPIRY, lockedExpiry)
                .putLong(PREF_LAST_SERVER_CLOCK, serverNow)
                .putLong(PREF_LAST_SEEN_CLOCK, max(deviceNow, serverNow))
                .putBoolean(PREF_CLOCK_TAMPERED, clockRolledBack)
                .apply()

            writeToExternalStorage(machineHash, earliestStart, lockedExpiry)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun getTrialStatus(): TrialStatus {
        val deviceNow = System.currentTimeMillis()
        val lastServerClock = prefs.getLong(PREF_LAST_SERVER_CLOCK, 0L)
        val effectiveNow = max(deviceNow, lastServerClock)

        val startEpoch = prefs.getLong(PREF_TRIAL_START, effectiveNow)
        val expiryEpoch = prefs.getLong(PREF_TRIAL_EXPIRY, effectiveNow + TRIAL_DURATION_MILLIS)
        var isClockTampered = prefs.getBoolean(PREF_CLOCK_TAMPERED, false)

        if (deviceNow < startEpoch - (15 * 60 * 1000L) ||
            (lastServerClock > 0L && deviceNow < lastServerClock - CLOCK_TOLERANCE_MS)
        ) {
            isClockTampered = true
            prefs.edit().putBoolean(PREF_CLOCK_TAMPERED, true).apply()
        }

        val millisRemaining = expiryEpoch - effectiveNow
        val daysRemaining = if (millisRemaining > 0 && !isClockTampered) {
            ((millisRemaining + (24 * 3600 * 1000L - 1)) / (24 * 3600 * 1000L)).toInt().coerceAtMost(7)
        } else {
            0
        }

        val isExpired = daysRemaining <= 0 || isClockTampered
        val dateFormat = SimpleDateFormat("dd MMM yyyy", Locale.getDefault())

        return TrialStatus(
            isTrialActive = !isExpired,
            isExpired = isExpired,
            isClockTampered = isClockTampered,
            daysRemaining = daysRemaining,
            startDateFormatted = dateFormat.format(Date(startEpoch)),
            expiryDateFormatted = dateFormat.format(Date(expiryEpoch)),
            totalDays = 7
        )
    }

    private fun readFromExternalStorage(machineHash: String): Pair<Long, Long>? {
        val targetFiles = listOfNotNull(
            getPublicFile(Environment.DIRECTORY_DOCUMENTS, FILE_NAME_PRIMARY),
            getPublicFile(Environment.DIRECTORY_DOWNLOADS, FILE_NAME_BACKUP),
            File(context.filesDir.parentFile, FILE_NAME_PRIMARY)
        )

        for (file in targetFiles) {
            try {
                if (file.exists() && file.canRead()) {
                    val content = file.readText(Charsets.UTF_8).trim()
                    if (content.isNotBlank()) {
                        val json = JSONObject(content)
                        val fileHash = json.optString("machineHash")
                        val start = json.optLong("startEpoch", 0L)
                        val expiry = json.optLong("expiryEpoch", 0L)
                        val signature = json.optString("signature")

                        if (start > 0 && expiry > start && fileHash == machineHash) {
                            val expectedSig = computeHmac(machineHash, start, expiry)
                            if (signature == expectedSig) {
                                return Pair(start, expiry)
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
        return null
    }

    private fun writeToExternalStorage(machineHash: String, startEpoch: Long, expiryEpoch: Long) {
        val signature = computeHmac(machineHash, startEpoch, expiryEpoch)
        val isoFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        val json = JSONObject().apply {
            put("product", "Smart Parking")
            put("machineHash", machineHash)
            put("startEpoch", startEpoch)
            put("expiryEpoch", expiryEpoch)
            put("trialDays", TRIAL_DURATION_DAYS)
            put("startedAtUtc", isoFormat.format(Date(startEpoch)))
            put("expiresAtUtc", isoFormat.format(Date(expiryEpoch)))
            put("signature", signature)
            put("issuer", "PB Systems Central Authority")
        }

        val content = json.toString(2)
        val targetFiles = listOfNotNull(
            getPublicFile(Environment.DIRECTORY_DOCUMENTS, FILE_NAME_PRIMARY),
            getPublicFile(Environment.DIRECTORY_DOWNLOADS, FILE_NAME_BACKUP)
        )

        for (file in targetFiles) {
            try {
                file.parentFile?.mkdirs()
                file.writeText(content, Charsets.UTF_8)
            } catch (_: Exception) {}
        }
    }

    private fun getPublicFile(directoryType: String, fileName: String): File? {
        return try {
            val dir = Environment.getExternalStoragePublicDirectory(directoryType)
            File(dir, fileName)
        } catch (_: Exception) {
            null
        }
    }

    private fun computeHmac(machineHash: String, start: Long, expiry: Long): String {
        return try {
            val raw = "$machineHash::$start::$expiry::$HMAC_KEY_SEED"
            val mac = Mac.getInstance("HmacSHA256")
            val secretKey = SecretKeySpec(HMAC_KEY_SEED.toByteArray(Charsets.UTF_8), "HmacSHA256")
            mac.init(secretKey)
            val bytes = mac.doFinal(raw.toByteArray(Charsets.UTF_8))
            bytes.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            MachineFingerprint.sha256("$machineHash:$start:$expiry")
        }
    }
}
