package com.smartparking.app.sync

import android.content.Context
import android.os.Build
import com.smartparking.app.data.local.SmartParkingDatabase
import com.smartparking.app.data.local.entity.MembershipEntity
import com.smartparking.app.domain.tariff.TariffRepository
import com.smartparking.app.license.MachineFingerprint
import com.smartparking.app.license.PbLicenseService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Real-time synchronization service between Android POS terminal and Cloudflare D1 backend.
 * Pushes local terminal stats & pulls live tariffs and memberships configured by the client.
 */
class ParkingSyncService(private val context: Context) {

    private val db = SmartParkingDatabase.getInstance(context)
    private val tariffRepo = TariffRepository.getInstance(context)

    companion object {
        const val SYNC_URL = "https://pblicense.prakashkushwaha77.com.np/api/v1/parking/sync"

        @Volatile
        private var INSTANCE: ParkingSyncService? = null

        fun getInstance(context: Context): ParkingSyncService {
            return INSTANCE ?: synchronized(this) {
                val instance = ParkingSyncService(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }
    }

    data class SyncResult(
        val success: Boolean,
        val message: String,
        val tariffsCount: Int = 0,
        val membersCount: Int = 0
    )

    /**
     * Executes bi-directional sync with Cloudflare.
     */
    suspend fun syncWithCloud(): SyncResult = withContext(Dispatchers.IO) {
        val licensePrefs = context.getSharedPreferences("pb_sp_license_vault", Context.MODE_PRIVATE)
        val licenseKey = licensePrefs.getString("activated_license_key", "") ?: ""
        val machineHash = MachineFingerprint.getHardwareId(context)

        // If license key is not yet set, we cannot bind to a tenant in Cloudflare
        if (licenseKey.isBlank()) {
            return@withContext SyncResult(false, "App is running in local trial mode. Activate a PB License to enable Cloud Sync.")
        }

        try {
            // Calculate today's stats from Room DB
            val now = System.currentTimeMillis()
            val startOfDay = getStartOfDayMillis(now)
            val todayEntries: Int = db.parkingSessionDao().getTodayEntriesCount(startOfDay)
            val todayExitsList = db.parkingSessionDao().getTodayExits(startOfDay)
            val todayExitsCount: Int = todayExitsList.size
            val todayRevenue: Double = todayExitsList.sumOf { it.netAmount.toDoubleOrNull() ?: 0.0 }
            val activeParked: Int = db.parkingSessionDao().getCurrentlyParkedCount()

            val url = URL(SYNC_URL)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 12000
                readTimeout = 12000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
            }

            val statsObj = JSONObject()
            statsObj.put("activeParked", activeParked)
            statsObj.put("todayEntries", todayEntries)
            statsObj.put("todayExits", todayExitsCount)
            statsObj.put("todayRevenue", todayRevenue)

            // Attach unsynced local parking sessions so Client Portal Reports & Logs stay live
            val unsyncedSessions = db.parkingSessionDao().getUnsyncedSessions()
            val sessionsArray = org.json.JSONArray()
            for (s in unsyncedSessions) {
                val obj = JSONObject().apply {
                    put("id", s.id)
                    put("ticketNumber", s.ticketNumber)
                    put("vehicleNumber", s.vehicleNumber)
                    put("vehicleType", s.vehicleTypeId)
                    put("zoneName", s.zoneId ?: "")
                    put("customerPhone", s.customerPhone ?: "")
                    put("entryTime", s.entryTime)
                    if (s.exitTime != null) put("exitTime", s.exitTime)
                    put("durationMinutes", s.durationMinutes ?: 0)
                    put("grossAmount", s.grossAmount.toDoubleOrNull() ?: 0.0)
                    put("discountAmount", s.discountAmount.toDoubleOrNull() ?: 0.0)
                    put("netAmount", s.netAmount.toDoubleOrNull() ?: 0.0)
                    put("paymentMethod", s.paymentMethod ?: "")
                    put("paymentStatus", s.paymentStatus)
                    put("status", s.status)
                    put("notes", s.notes ?: "")
                }
                sessionsArray.put(obj)
            }

            val uptimeMinutes = (android.os.SystemClock.elapsedRealtime() / 60000L).toInt()
            val requestBody = JSONObject().apply {
                put("licenseKey", licenseKey)
                put("machineHash", machineHash)
                put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
                put("osVersion", "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                put("uptimeMinutes", uptimeMinutes)
                put("appVersion", com.smartparking.app.BuildConfig.VERSION_NAME)
                put("appVersionCode", com.smartparking.app.BuildConfig.VERSION_CODE)
                put("stats", statsObj)
                put("sessions", sessionsArray)
            }

            OutputStreamWriter(conn.outputStream, "UTF-8").use {
                it.write(requestBody.toString())
                it.flush()
            }

            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val responseText = BufferedReader(InputStreamReader(stream, "UTF-8")).use { it.readText() }

            val json = JSONObject(responseText)
            val success = json.optBoolean("success", false)
            if (!success) {
                val reason = json.optString("reason", "")
                val msg = json.optString("message", "Sync rejected by server.")
                if (reason == "DEVICE_REVOKED" || reason == "DEVICE_BLOCKED" || reason == "SUSPENDED") {
                    PbLicenseService.getInstance(context).revokeLocalActivation(msg)
                }
                return@withContext SyncResult(false, msg)
            }

            // 0. Mark synced parking sessions cleanly in local Room DB
            val syncedArr = json.optJSONArray("syncedSessionIds")
            if (syncedArr != null && syncedArr.length() > 0) {
                val syncedIds = mutableListOf<String>()
                for (i in 0 until syncedArr.length()) {
                    val idStr = syncedArr.optString(i, "")
                    if (idStr.isNotBlank()) syncedIds.add(idStr)
                }
                if (syncedIds.isNotEmpty()) {
                    db.parkingSessionDao().markSessionsSynced(syncedIds)
                }
            }

            // 1. Update Tariffs
            val tariffsArray = json.optJSONArray("tariffs")
            if (tariffsArray != null) {
                tariffRepo.saveCloudTariffs(tariffsArray)
            }

            // 2. Replace local memberships with authoritative cloud list (ensures portal deletions/revocations sync immediately)
            val membersArray = json.optJSONArray("memberships")
            var importedMembers = 0
            if (membersArray != null) {
                db.membershipDao().clearAllMemberships()
                for (i in 0 until membersArray.length()) {
                    val m = membersArray.getJSONObject(i)
                    val memberNo = m.optString("memberNo", "")
                    val vNo = m.optString("vehicleNo", "")
                    if (memberNo.isNotBlank() && vNo.isNotBlank()) {
                        val validFromStr = m.optString("validFrom", "")
                        val validUntilStr = m.optString("validUntil", "")
                        val validFromEpoch = parseDateToEpoch(validFromStr) ?: now
                        val validUntilEpoch = parseDateToEpoch(validUntilStr) ?: (now + (30L * 86400000L))

                        val entity = MembershipEntity(
                            id = m.optString("id", "${licenseKey}_$memberNo"),
                            memberNumber = memberNo,
                            fullName = m.optString("holderName", "VIP Member"),
                            phone = m.optString("phone", ""),
                            vehicleNumber = vNo,
                            vehicleTypeId = m.optString("vehicleType", "CAR"),
                            planType = m.optString("planType", "MONTHLY"),
                            startDate = validFromEpoch,
                            endDate = validUntilEpoch,
                            discountPercent = m.optInt("discountPercent", 100),
                            feePaid = m.optDouble("amountPaid", 0.0).toString(),
                            isActive = m.optString("status", "ACTIVE") == "ACTIVE"
                        )
                        db.membershipDao().insertMembership(entity)
                        importedMembers++
                    }
                }
            }

            // 3. Update POS Settings & Payments
            val settingsObj = json.optJSONObject("settings")
            if (settingsObj != null) {
                com.smartparking.app.domain.settings.PosSettingsRepository.getInstance(context).saveSettings(settingsObj)
            }

            SyncResult(
                success = true,
                message = "Cloud Sync complete! Rates & VIP passes updated.",
                tariffsCount = tariffsArray?.length() ?: 0,
                membersCount = importedMembers
            )

        } catch (e: Exception) {
            SyncResult(
                success = false,
                message = "Cloud Sync offline: ${e.localizedMessage ?: "No connection"}"
            )
        }
    }

    private fun getStartOfDayMillis(timeMillis: Long): Long {
        val cal = java.util.Calendar.getInstance()
        cal.timeInMillis = timeMillis
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun parseDateToEpoch(dateStr: String): Long? {
        return try {
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            sdf.parse(dateStr.take(10))?.time
        } catch (e: Exception) {
            null
        }
    }
}

