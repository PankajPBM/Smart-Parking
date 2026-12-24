package com.smartparking.app.security

/**
 * Low-level JNI bridge to libpbshield.so (stripped C++17 native integrity & key store).
 * Methods are dynamically registered via JNI_OnLoad with minimal neutral names.
 */
internal object NativeShield {

    @Volatile
    private var loaded: Boolean = false

    init {
        try {
            System.loadLibrary("pbshield")
            loaded = true
        } catch (_: Throwable) {
            loaded = false
        }
    }

    fun isAvailable(): Boolean = loaded

    @JvmStatic
    external fun n1(pkgName: String, certSha256Hex: String, isDebug: Boolean, hardKill: Boolean): Int

    @JvmStatic
    external fun n2(): String

    @JvmStatic
    external fun n3(): String
}
