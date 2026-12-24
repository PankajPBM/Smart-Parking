package com.smartparking.app.security

import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import android.os.Debug
import android.os.Process
import android.util.Base64
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.net.Socket
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.system.exitProcess

/**
 * Multi-Layer Anti-Tamper, Native Integrity & RSA Attestation Engine.
 * Defends against:
 * 1. APK Repackaging & Cloning (Native C++ certificate + package name verification)
 * 2. Smali Patching & Native Library Stripping (Fail-closed if libpbshield.so is absent)
 * 3. Dynamic Hooking & Instrumentation (Native /proc/self/maps + TracerPid + Frida ports)
 * 4. MITM / Fake License Servers (RSA-2048 SHA256withRSA attestation verified via native public key)
 * 5. Vault Tampering (Hardware-backed EncryptedSharedPreferences + native-peppered HMAC)
 */
object SecurityGuard {

    private const val LEGACY_HMAC_SALT = "PB_SECURITY_SEAL_V1_2026_SMART_PARKING_KTM"
    private val secureRandom = SecureRandom()

    data class SecurityStatus(
        val isTampered: Boolean,
        val violationReason: String? = null
    )

    /**
     * Executes full native + runtime integrity audit.
     * In release builds, tampering terminates via native SIGKILL + exitProcess.
     */
    fun verifyAppIntegrity(context: Context, enforceHardExit: Boolean = true): SecurityStatus {
        val isDebug = com.smartparking.app.BuildConfig.DEBUG

        // 1. Fail-closed if native shield library was stripped or replaced in release APK
        if (!NativeShield.isAvailable()) {
            if (!isDebug) {
                val reason = "Integrity module unavailable"
                if (enforceHardExit) killProcess(reason)
                return SecurityStatus(isTampered = true, violationReason = reason)
            }
        }

        // 2. Extract signing certificate SHA-256 and validate inside native C++ shield
        val certSha256 = extractCertificateSha256(context)
        if (certSha256.isNullOrBlank()) {
            val reason = "Missing signing certificate"
            if (enforceHardExit && !isDebug) killProcess(reason)
            return SecurityStatus(isTampered = true, violationReason = reason)
        }

        if (NativeShield.isAvailable()) {
            val nativeFlags = try {
                NativeShield.n1(context.packageName, certSha256, isDebug, enforceHardExit)
            } catch (_: Throwable) {
                if (!isDebug) 255 else 0
            }
            if (nativeFlags != 0) {
                val reason = "Integrity check failed (0x${nativeFlags.toString(16)})"
                if (enforceHardExit && !isDebug) killProcess(reason)
                return SecurityStatus(isTampered = true, violationReason = reason)
            }
        }

        // 3. Anti-Debugging Check (JDWP + debuggable flag in release)
        if (isDebuggerAttached(context)) {
            val reason = "Debugger attached"
            if (enforceHardExit && !isDebug) killProcess(reason)
            return SecurityStatus(isTampered = true, violationReason = reason)
        }

        // 4. Secondary Java-layer Frida/Xposed & port detection
        val hookReason = detectDynamicHooking()
        if (hookReason != null) {
            if (enforceHardExit && !isDebug) killProcess(hookReason)
            return SecurityStatus(isTampered = true, violationReason = hookReason)
        }

        // 5. Build tags check for custom test-keys ROMs in release
        val tags = Build.TAGS
        if (!isDebug && tags != null && tags.contains("test-keys")) {
            val reason = "Unsupported rooted ROM"
            if (enforceHardExit) killProcess(reason)
            return SecurityStatus(isTampered = true, violationReason = reason)
        }

        return SecurityStatus(isTampered = false)
    }

    /**
     * Generates a cryptographically random 32-char hex challenge nonce for server attestation.
     */
    fun generateNonce(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /**
     * Verifies an RSA-2048 RSASSA-PKCS1-v1_5 SHA-256 signature from Cloudflare License Authority
     * using the public key reconstructed natively inside libpbshield.so.
     */
    fun verifyRsaSignature(payload: String, signatureBase64: String): Boolean {
        if (payload.isBlank() || signatureBase64.isBlank()) return false
        return try {
            val pubSpkiB64 = if (NativeShield.isAvailable()) NativeShield.n2() else return false
            val pubBytes = Base64.decode(pubSpkiB64, Base64.DEFAULT)
            val keySpec = X509EncodedKeySpec(pubBytes)
            val publicKey = KeyFactory.getInstance("RSA").generatePublic(keySpec)

            val sigBytes = Base64.decode(signatureBase64.trim(), Base64.DEFAULT)
            val verifier = java.security.Signature.getInstance("SHA256withRSA")
            verifier.initVerify(publicKey)
            verifier.update(payload.toByteArray(Charsets.UTF_8))
            verifier.verify(sigBytes)
        } catch (_: Throwable) {
            false
        }
    }

    private fun extractCertificateSha256(context: Context): String? {
        return try {
            val pm = context.packageManager
            val packageName = context.packageName
            val signatures: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val packageInfo = pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                val signingInfo = packageInfo.signingInfo ?: return null
                if (signingInfo.hasMultipleSigners()) {
                    signingInfo.apkContentsSigners
                } else {
                    signingInfo.signingCertificateHistory
                }
            } else {
                @Suppress("DEPRECATION")
                val packageInfo = pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                @Suppress("DEPRECATION")
                packageInfo.signatures
            } ?: return null

            val firstSig = signatures.firstOrNull() ?: return null
            val digest = MessageDigest.getInstance("SHA-256").digest(firstSig.toByteArray())
            digest.joinToString("") { "%02X".format(it) }
        } catch (_: Exception) {
            null
        }
    }

    fun isDebuggerAttached(context: Context): Boolean {
        if (Debug.isDebuggerConnected() || Debug.waitingForDebugger()) return true
        val isDebuggable = (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (!com.smartparking.app.BuildConfig.DEBUG && isDebuggable) return true
        return false
    }

    private fun detectDynamicHooking(): String? {
        try {
            val mapsFile = File("/proc/self/maps")
            if (mapsFile.exists()) {
                BufferedReader(FileReader(mapsFile)).use { reader ->
                    var line = reader.readLine()
                    while (line != null) {
                        val lower = line.lowercase()
                        if (lower.contains("frida-agent") ||
                            lower.contains("frida-gadget") ||
                            lower.contains("xposedbridge") ||
                            lower.contains("libxposed") ||
                            lower.contains("lsposed") ||
                            lower.contains("substrate")
                        ) {
                            return "Dynamic instrumentation detected"
                        }
                        line = reader.readLine()
                    }
                }
            }
        } catch (_: Exception) {}

        for (port in listOf(27042, 27043)) {
            try {
                Socket("127.0.0.1", port).use {
                    return "Instrumentation port detected"
                }
            } catch (_: Exception) {}
        }

        return null
    }

    /**
     * Computes native-peppered HMAC-SHA256 integrity seal for local license vault.
     */
    fun computeLicenseHmac(licenseKey: String, machineHash: String, expiryUtc: String): String {
        val pepper = if (NativeShield.isAvailable()) {
            try { NativeShield.n3() } catch (_: Throwable) { LEGACY_HMAC_SALT }
        } else {
            LEGACY_HMAC_SALT
        }
        return computeHmacInternal("$licenseKey|$machineHash|$expiryUtc|$pepper", pepper)
    }

    /**
     * Legacy v1.2.6 HMAC check used ONLY for one-time migration on first launch before heartbeat upgrades vault to RSA-signed attestation.
     */
    fun computeLegacyLicenseHmac(licenseKey: String, machineHash: String, expiryUtc: String): String {
        return computeHmacInternal("$licenseKey|$machineHash|$expiryUtc|$LEGACY_HMAC_SALT", LEGACY_HMAC_SALT)
    }

    private fun computeHmacInternal(raw: String, secret: String): String {
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            val secretKey = SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256")
            mac.init(secretKey)
            val bytes = mac.doFinal(raw.toByteArray(Charsets.UTF_8))
            bytes.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun killProcess(reason: String) {
        try {
            Process.killProcess(Process.myPid())
            exitProcess(-1)
        } catch (_: Exception) {
            exitProcess(-1)
        }
    }
}
