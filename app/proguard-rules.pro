# SQLCipher JNI classes must not be stripped/renamed.
-keep class net.zetetic.database.sqlcipher.** { *; }
-keep class net.zetetic.database.** { *; }

# Keep Room-generated code.
-keep class androidx.room.** { *; }

# kotlinx.serialization keeps generated serializers for @Serializable classes.
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class com.rfwatch.core.rules.** { *; }
