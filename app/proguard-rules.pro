# ──────────────────────────────────────────────────────────────────────────────
# Nexus-Support / MeshLink – Production ProGuard / R8 Rules
# ──────────────────────────────────────────────────────────────────────────────

# Keep stack trace line numbers for crash reports
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ── Kotlin ────────────────────────────────────────────────────────────────────
-keep class kotlin.Metadata { *; }
-keepclassmembers class **$WhenMappings { <fields>; }
-dontwarn kotlin.**

# ── Hilt / Dagger ─────────────────────────────────────────────────────────────
-keep class dagger.hilt.** { *; }
-keep class javax.inject.** { *; }
-keep @dagger.hilt.android.lifecycle.HiltViewModel class * { *; }
-keep @dagger.hilt.InstallIn class * { *; }

# ── Room ──────────────────────────────────────────────────────────────────────
-keep class androidx.room.** { *; }
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao class * { *; }
-keepclassmembers class * {
    @androidx.room.Query <methods>;
    @androidx.room.Insert <methods>;
    @androidx.room.Update <methods>;
    @androidx.room.Delete <methods>;
}

# ── SQLCipher (Legacy & net.zetetic:sqlcipher-android) ────────────────────────
-keep class net.zetetic.** { *; }
-keep class net.zetetic.database.** { *; }
-keep class net.sqlcipher.** { *; }
-keep class net.sqlcipher.database.** { *; }
-dontwarn net.zetetic.**
-dontwarn net.sqlcipher.**

# ── Retrofit / Gson ───────────────────────────────────────────────────────────
-keep class com.squareup.retrofit2.** { *; }
-keep interface com.squareup.retrofit2.** { *; }
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-keepattributes Signature
-keepattributes Exceptions
-keep class com.google.gson.** { *; }
-keep class * implements com.google.gson.TypeAdapterFactory
-dontwarn retrofit2.**
-dontwarn okhttp3.**
-dontwarn okio.**

# ── OsmDroid / Mapsforge ──────────────────────────────────────────────────────
-keep class org.osmdroid.** { *; }
-keep class org.mapsforge.** { *; }
-dontwarn org.osmdroid.**
-dontwarn org.mapsforge.**

# ── Google Nearby / Play Services ─────────────────────────────────────────────
-keep class com.google.android.gms.nearby.** { *; }
-keep class com.google.android.gms.** { *; }
-keep class com.google.android.gms.internal.location.** { *; }
-keepclassmembers class com.google.android.gms.internal.location.** { *; }
-dontwarn com.google.android.gms.**
-dontwarn com.google.android.gms.internal.location.**

# ── WorkManager ───────────────────────────────────────────────────────────────
-keep class androidx.work.** { *; }
-keep class * extends androidx.work.Worker
-keep class * extends androidx.work.CoroutineWorker
-keepclassmembers class * extends androidx.work.CoroutineWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# ── Timber ────────────────────────────────────────────────────────────────────
# Strip all Timber debug/verbose logs from release
-assumenosideeffects class timber.log.Timber {
    public static void v(...);
    public static void d(...);
}

# ── App domain model ──────────────────────────────────────────────────────────
# Keep all entities and domain models intact for Room and JSON serialisation
-keep class com.meshlink.app.domain.model.** { *; }
-keep class com.meshlink.app.data.local.entity.** { *; }
-keep class com.meshlink.app.data.remote.** { *; }

# ── Protobuf ──────────────────────────────────────────────────────────────────
-keep class com.google.protobuf.** { *; }
-dontwarn com.google.protobuf.**

# ── Coroutines ────────────────────────────────────────────────────────────────
-keep class kotlinx.coroutines.** { *; }
-dontwarn kotlinx.coroutines.**

# ── MediaPipe Tasks GenAI & ML Kit ───────────────────────────────────────────
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**
-keep class com.google.mlkit.** { *; }
-dontwarn com.google.mlkit.**

# ── Annotation Processors / AutoValue ─────────────────────────────────────────
-dontwarn javax.lang.model.**
-dontwarn autovalue.shaded.**
-dontwarn com.google.auto.value.**
-dontwarn javax.annotation.processing.**

# ── Google Tink ───────────────────────────────────────────────────────────────
-keep class com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# ── Kotlinx Serialization ─────────────────────────────────────────────────────
-keepattributes *Annotation*,InnerClasses
-dontnote kotlinx.serialization.SerializationKt
-keepclassmembers class * {
    *** Companion;
}
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,allowobfuscation,allowshrinking class * {
    <init>(...);
}

# ── Security, Boot Receiver, & OkHttp ─────────────────────────────────────────
-keep class com.meshlink.app.service.BootCompletedReceiver { *; }
-keep class com.meshlink.app.service.NearbyService { *; }
-keep class com.meshlink.app.data.security.** { *; }
-keep class com.meshlink.app.crypto.** { *; }
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**