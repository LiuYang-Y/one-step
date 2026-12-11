# 05 / ADB 与 Shizuku 接入

> **System Access** · 权限入口、无线 ADB 发现与连接

## 为什么需要系统授权

Virtual Display、跨应用承载和输入注入涉及 Android 系统能力。普通应用权限不足以覆盖所有场景，因此项目包含 Shizuku 与 ADB 相关接入代码。

## Shizuku

`ShizukuGate.kt` 提供 Shizuku 能力门控相关逻辑。具体功能是否可用，取决于设备上的 Shizuku 服务状态、授权状态和系统版本。

## 无线 ADB 组件

项目包含 `LocalAdbConnectionManager.kt`、`WirelessAdbDiscovery.kt` 与 `EmbeddedShellBridge.kt` 等组件。`WirelessAdbDiscovery` 使用 Android NSD / mDNS 发现 `_adb-tls-pairing._tcp` 和 `_adb-tls-connect._tcp` 服务。

服务发现与实际配对、TLS 连接是不同步骤。发现到服务并不意味着连接或授权已经成功。

```mermaid
flowchart LR
 A["启用无线调试"] --> B["发现配对服务"]
 B --> C["完成配对流程"]
 C --> D["发现连接服务"]
 D --> E["建立 TLS 连接"]
 E --> F["Shell Bridge / 系统操作"]
```

## Manifest 权限概览

Manifest 声明了通知、悬浮窗、前台服务和媒体读取等权限。部分权限存在 Android 版本差异；声明权限不代表系统一定会授予，运行时授权、特殊应用访问权限和 ADB 授权仍需分别处理。

## 排障建议

1. 确认设备 Android 版本及开发者选项状态。
2. 按系统设置完成无线调试配对。
3. 确认配对与连接端口用途没有混淆。
4. 检查 Shizuku 服务是否运行及 One Step 是否获授权。
5. 反馈问题时记录系统版本、设备型号、连接方式和日志。

请只在自己拥有或获准管理的设备上启用调试与授权能力。

[← 文档导航](README.md) · [← 多任务与传递](MULTITASKING.md)
