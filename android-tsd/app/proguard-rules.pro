# Preserve annotations, generics, and Kotlin metadata needed by Retrofit / Room / Serialization
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations, RuntimeVisibleParameterAnnotations

# Room DB entities, DAOs, and generated implementations
-keep class com.warehouse.tsd.core.database.** { *; }
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# Network DTOs, Retrofit service interfaces, OTA & Auth models
-keep class com.warehouse.tsd.core.network.** { *; }
-keep class com.warehouse.tsd.core.update.** { *; }
-keep class com.warehouse.tsd.core.auth.** { *; }
-keep class com.warehouse.tsd.core.mdm.ScannerInputMode { *; }
-keep class com.warehouse.tsd.core.mdm.HidTerminatorKey { *; }
-keep class com.warehouse.tsd.ui.i18n.AppLanguage { *; }

# kotlinx.serialization
-keep,includedescriptorclasses class com.warehouse.tsd.**$$serializer { *; }
-keepclassmembers class com.warehouse.tsd.** {
    *** Companion;
}
-keepclasseswithmembers class com.warehouse.tsd.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep class kotlinx.serialization.** { *; }

# Retrofit & OkHttp
-keepattributes Exceptions
-keepclasseswithmembers,allowshrinking interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn retrofit2.**
-dontwarn org.codehaus.mojo.animal_sniffer.**

# WorkManager workers
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
