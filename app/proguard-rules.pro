# ---- SQLCipher (net.zetetic:sqlcipher-android) ----------------------------------------
# The AAR ships equivalent consumer rules; they are repeated here because the native
# library looks classes and members up by name over JNI, and a missing keep rule only
# fails at runtime (database open) on release builds.
-keep,includedescriptorclasses class net.zetetic.database.** { *; }
-keep,includedescriptorclasses interface net.zetetic.database.** { *; }
-keepclasseswithmembernames class net.zetetic.database.** {
    native <methods>;
}
-dontwarn net.zetetic.database.**

# ---- Room ---------------------------------------------------------------------------
# Room ships its own consumer rules; keep the generated database implementation that is
# instantiated reflectively by Room.databaseBuilder().
-keep class * extends androidx.room.RoomDatabase { <init>(); }

# ---- kotlinx.serialization (rule-pack models in :core) ----------------------------------
-keepattributes *Annotation*, InnerClasses, Signature
-keepclassmembers class **$$serializer { *; }
-keepclassmembers @kotlinx.serialization.Serializable class com.rfwatch.** {
    static ** Companion;
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclasseswithmembers class com.rfwatch.core.rules.** { *; }

# ---- osmdroid ---------------------------------------------------------------------------
-dontwarn org.osmdroid.**

# ---- Release logging ----------------------------------------------------------------------
# Strip verbose/debug/info logging from release builds so scan data (MACs, SSIDs, cell IDs)
# never reaches logcat on users' devices.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
