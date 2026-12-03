# Shizuku UserService 反射实例化入口与成员
-keep class com.qingke.desk.hosting.HostShellService {
    public <init>(...);
    *;
}

# AIDL 接口与 Stub/Proxy
-keep class com.qingke.desk.hosting.IHostShell { *; }
-keep class com.qingke.desk.hosting.IHostShell$Stub { *; }
-keep class com.qingke.desk.hosting.IHostShell$Stub$Proxy { *; }

# Shizuku & HiddenApiBypass
-keep class rikka.shizuku.** { *; }
-dontwarn rikka.shizuku.**
-keep class org.lsposed.hiddenapibypass.** { *; }
-dontwarn org.lsposed.hiddenapibypass.**
