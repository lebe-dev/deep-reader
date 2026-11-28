# R8 configuration for the minified release build.
#
# Every block below covers reflection that a dependency performs at runtime. The
# rules stay scoped to the library or to this app's packages so unused code keeps
# being shrunk and obfuscated.
#
# Keep verification for a release build:
# - app/build/outputs/mapping/release/mapping.txt lists every kept class and the
#   name it keeps; the classes named in this file must appear there unrenamed.
# - app/build/outputs/mapping/release/usage.txt lists removed code.
# - a missing app/build/outputs/mapping/release/missing_rules.txt means R8 found
#   no unresolved reference that needed a -dontwarn rule.
# - apkanalyzer dex packages app-release.apk lists the classes in the shipped dex.

# Reflection attributes -----------------------------------------------------
# Retrofit reads generic signatures, enclosing methods, and runtime annotations.
# kotlinx.serialization, Room, Hilt, and Sentry read annotations as well.
-keepattributes Signature,InnerClasses,EnclosingMethod
-keepattributes *Annotation*,AnnotationDefault
# Sentry decodes file names and line numbers to show readable stack traces.
-keepattributes LineNumberTable,SourceFile

# kotlinx.serialization -----------------------------------------------------
# The Retrofit converter resolves serializers from java.lang.reflect.Type, which
# reads the "Companion" field and its serializer() method by name. The rules
# apply to the wire DTOs of :core and to the payloads of :app.
-keepclassmembers @kotlinx.serialization.Serializable class ru.tinyops.deepreader.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
# Generated serializers are the entry points of that lookup, including the
# polymorphic OutboxPayload hierarchy.
-keep,allowoptimization class ru.tinyops.deepreader.**$$serializer { *; }

# Retrofit and OkHttp -------------------------------------------------------
# Retrofit creates a dynamic proxy per service interface and reflects over its
# methods, parameter annotations, and generic return types.
-keep,allowobfuscation interface ru.tinyops.deepreader.data.api.DeepReaderApi {
    <methods>;
}
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
# Suspend calls are wrapped in a continuation, and the generic type arguments of
# the call and of retrofit2.Response are read from the kept signatures.
-keep,allowobfuscation,allowshrinking class retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
# OkHttp and Tink probe optional security providers (Conscrypt, BouncyCastle,
# OpenJSSE) at runtime. None of them are packaged, so their missing references
# must not fail the build.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Room ----------------------------------------------------------------------
# The generated <database>_Impl is created through Class.forName, so the database
# class and its implementation keep their names and constructors.
-keep,allowoptimization class * extends androidx.room.RoomDatabase {
    <init>(...);
}
-dontwarn androidx.room.paging.**

# Hilt and WorkManager ------------------------------------------------------
# WorkManager persists worker class names and the Hilt worker factory is keyed by
# them, so the injected workers keep their names and constructors.
-keepnames @androidx.hilt.work.HiltWorker class * extends androidx.work.ListenableWorker
-keep,allowoptimization class ru.tinyops.deepreader.data.work.*Worker {
    <init>(...);
}

# SLF4J ---------------------------------------------------------------------
# Readability4J logs through the slf4j-api facade. The facade probes the
# optional binding by name and falls back to a no-op logger when none is
# packaged, which is the case here, so the lookup must not fail the build.
-dontwarn org.slf4j.impl.StaticLoggerBinder

# HTML extraction -----------------------------------------------------------
# jsoup parses through direct class references, and Readability4J only calls
# jsoup plus slf4j. Neither library resolves a class name through reflection,
# so they are shrunk and obfuscated with the rest of the app and need no keeps.

# Credential Manager --------------------------------------------------------
# Passkey cancellation is recognised by the class simple name and the exception
# name is reported to Sentry, so it must survive obfuscation.
-keepnames class androidx.credentials.exceptions.**

# Tink ----------------------------------------------------------------------
# Tink resolves primitives through a registry built from constant type URLs and
# only reflects over its shaded protobuf messages, whose field rules ship with
# tink-android. No Tink class name is load-bearing.

# Compile-only annotations --------------------------------------------------
# Referenced by dependencies but not shipped in the APK.
-dontwarn org.jetbrains.annotations.**

# youtubedl-android ---------------------------------------------------------
# yt-dlp invokes the Python payload, and the bundled FFmpeg entry point is
# resolved through its native library name, so neither package may be shrunk
# or renamed.
-keep class com.yausername.youtubedl_android.** { *; }
-keep class com.yausername.ffmpeg.** { *; }
