# Shizuku instantiates the user service by class name via reflection.
-keep class com.tribackup.app.shell.ShizukuShellService { <init>(...); *; }
-keep class com.tribackup.app.shell.IShellService { *; }
-keep class com.tribackup.app.shell.IShellService$* { *; }

# zstd-jni uses JNI callbacks into these classes.
-keep class com.github.luben.zstd.** { *; }
-dontwarn com.github.luben.zstd.**

# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers @kotlinx.serialization.Serializable class com.tribackup.app.** {
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}

-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# TDLib's native side calls back into its Java classes
-keep class org.drinkless.tdlib.** { *; }
-dontwarn androidx.annotation.**
