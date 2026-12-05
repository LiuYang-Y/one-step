# Shizuku UserService 反射实例化入口与成员
-keep class com.qingke.desk.hosting.HostShellService {
    public <init>(...);
    *;
}

# 内置无线调试 app_process 入口与 Binder 回传 Provider
-keep class com.qingke.desk.hosting.EmbeddedShellMain {
    public static void main(java.lang.String[]);
    *;
}
-keep class com.qingke.desk.hosting.EmbeddedShellProvider { *; }

# AIDL 接口与 Stub/Proxy
-keep class com.qingke.desk.hosting.IHostShell { *; }
-keep class com.qingke.desk.hosting.IHostShell$Stub { *; }
-keep class com.qingke.desk.hosting.IHostShell$Stub$Proxy { *; }

# Shizuku, HiddenApiBypass, Conscrypt & libadb-android
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn org.lsposed.hiddenapibypass.**
-keep class org.conscrypt.** { *; }
-dontwarn org.conscrypt.**
-keep class io.github.muntashirakon.adb.** { *; }
-dontwarn io.github.muntashirakon.adb.**
-keep class io.github.muntashirakon.crypto.spake2.** { *; }
-dontwarn io.github.muntashirakon.crypto.spake2.**
-keep class moe.shizuku.** { *; }
-dontwarn moe.shizuku.**
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
