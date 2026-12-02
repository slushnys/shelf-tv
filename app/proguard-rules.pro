# kotlinx.serialization: keep generated serializers for our Plex/cache models.
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class dev.shelf.tv.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class dev.shelf.tv.**$$serializer { *; }
-keepclasseswithmembers class dev.shelf.tv.** { kotlinx.serialization.KSerializer serializer(...); }
# DreamService / Activity are referenced from the manifest (kept by AAPT rules already).
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
