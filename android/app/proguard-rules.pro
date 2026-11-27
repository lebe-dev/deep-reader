# Baseline rules for the minified release build.

# kotlinx.serialization keeps generated serializers next to the serializable classes.
-keepattributes *Annotation*,InnerClasses,Signature
-keepclassmembers @kotlinx.serialization.Serializable class * {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

# Retrofit relies on runtime annotations and generic signatures.
-keepattributes RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,EnclosingMethod
-keep,allowobfuscation,allowshrinking interface retrofit2.Call
-keep,allowobfuscation,allowshrinking class retrofit2.Response
-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}

# Room implementations are generated at compile time and looked up through the builder.
-keep class * extends androidx.room.RoomDatabase
-dontwarn androidx.room.paging.**

# OkHttp and its optional platform integrations.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# JetBrains annotations referenced by dependencies but not shipped.
-dontwarn org.jetbrains.annotations.**
