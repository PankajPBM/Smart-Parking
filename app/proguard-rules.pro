# Proguard Rules for Smart Parking - Anti-Reverse Engineering & Obfuscation

# Optimization & Obfuscation Tweaks (Strip source filenames & line numbers from release APK)
-repackageclasses ''
-allowaccessmodification
-mergeinterfacesaggressively
-renamesourcefileattribute SourceFile

# Strip all debug logs in release build so no secrets or internal logic leak into Logcat
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# SUNMI Official SDK & AIDL Services (Required for hardware printer communication)
-keep class com.sunmi.** { *; }
-keep interface com.sunmi.** { *; }
-dontwarn com.sunmi.**
-keep class woyou.aidlservice.jiuiv5.** { *; }
-keep interface woyou.aidlservice.jiuiv5.** { *; }

# Room Database Entities and DAOs
-keep class * extends androidx.room.RoomDatabase
-keep class com.smartparking.app.data.local.entity.** { *; }
-keep interface com.smartparking.app.data.local.dao.** { *; }
-dontwarn androidx.room.paging.**

# NativeShield JNI bridge (methods bound dynamically via JNI_OnLoad)
-keep class com.smartparking.app.security.NativeShield {
    public static native int n1(java.lang.String, java.lang.String, boolean, boolean);
    public static native java.lang.String n2();
    public static native java.lang.String n3();
}

# AndroidX Security Crypto / Tink compile-time annotations
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.annotation.**

# ZXing QR Code & Embedded Camera Scanner
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
-keep class com.journeyapps.barcodescanner.** { *; }
-dontwarn com.journeyapps.barcodescanner.**
-keep class com.smartparking.app.hardware.scanner.QrCaptureActivity { *; }
