# Keep line numbers for readable crash stack traces
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, SourceFile, LineNumberTable
-renamesourcefileattribute SourceFile

# Keep JNI entry points for libsupersonic_hdmi.so
-keep class com.supersonic.remote.hdmi.HdmiFramebuffer {
    native <methods>;
}
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep kotlinx.serialization serializers
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class **
-keepclassmembers class <1> {
    static <1>$Companion Companion;
}
-if @kotlinx.serialization.Serializable class ** {
    static **$* *;
}
-keepclassmembers class <2>$<3> {
    kotlinx.serialization.KSerializer serializer(...);
}
-if @kotlinx.serialization.Serializable class ** {
    public static ** serializer(...);
}
-keepclassmembers class <1> {
    public static ** serializer(...);
}

# Keep Kotlin serialization generated serializer classes for config/HA/MA models
-keep class com.supersonic.remote.config.** { *; }
-keep class com.supersonic.ha.model.** { *; }
-keep class com.supersonic.ma.model.** { *; }

# Suppress optional desktop/JVM dependency warnings from OkHttp / Okio / Conscrypt
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.codehaus.mojo.animal_sniffer.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
