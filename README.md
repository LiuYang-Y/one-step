<div align="center">

<img src="docs/images/one-step-banner.svg" alt="One Step" width="100%" />

# One Step

### 把 Android 多任务操作，变成一个连续的工作空间

基于 Virtual Display 的 Android 多窗口工作区：多应用并行 · 跨窗口触控 · 内容拖放传递

**简体中文** · [English](README.en.md)

![Platform](https://img.shields.io/badge/Platform-Android-42D6C5?style=flat-square)
![minSdk](https://img.shields.io/badge/minSdk-26-42D6C5?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-8B6CFF?style=flat-square)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-8B6CFF?style=flat-square)
![Version](https://img.shields.io/badge/version-1.0.2-555?style=flat-square)
[![Stars](https://img.shields.io/github/stars/LiuYang-Y/one-step?style=flat-square&color=F5C542)](https://github.com/LiuYang-Y/one-step/stargazers)
![Last commit](https://img.shields.io/github/last-commit/LiuYang-Y/one-step?style=flat-square)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)](LICENSE)
[![Release](https://img.shields.io/github/v/release/LiuYang-Y/one-step?style=flat-square)](https://github.com/LiuYang-Y/one-step/releases)


[核心能力](#-核心能力) ·
[系统架构](#-系统架构) ·
[快速开始](#-快速开始) ·
[技术栈](#-技术栈) ·
[技术文档](#-技术文档) ·
[参与贡献](#-参与贡献)

</div>

---

<!-- ═══════════════ 截图 / 演示区（暂未启用） ═══════════════
添加真机截图后：
1. 把图片放进 docs/images/ ，文件名见 docs/images/SCREENSHOTS.md
2. 删除本段最开头的 HTML 注释起始符，以及最末尾的结束符（取消注释即可）

## 📸 演示

<div align="center">
  <img src="docs/images/workspace.png" width="30%" alt="工作区主界面" />
  <img src="docs/images/multitasking.png" width="30%" alt="多应用并排" />
  <img src="docs/images/transfer.gif" width="30%" alt="内容拖放" />
</div>
═══════════════════════════════════════════════════════════ -->

## 💡 为什么做 One Step

Android 应用通常以独立任务和窗口为中心。One Step 尝试把多个应用组织进一个**可持续管理的工作区**：

- 由宿主应用管理**窗口槽位（Slot）**
- 通过 **Hosting 模块**承载目标应用的显示
- 在工作区内协调**触控、焦点与内容流转**

## ✨ 核心能力

| | 能力 | 实现方向 |
| :-: | --- | --- |
| 🪟 | **多应用工作区** | 以 Slot 为管理单元，维护目标应用、显示参数与 Surface 状态 |
| 🖥 | **Virtual Display** | Hosting 模块创建、更新和释放显示承载资源 |
| 👆 | **多点触控转发** | 输入校验、pointer 状态跟踪与事件注入 |
| 📦 | **内容传递** | 接收系统分享（图片 / 文本 / 文件），解析拖放目标（Quick App、主 / 侧边 / 顶部 Slot），构造目标显示命令 |
| 🔌 | **ADB / Shizuku** | 系统能力门控、无线 ADB 服务发现与连接路径 |
| ♻️ | **资源管理** | Live Slot 预算控制，回收非保护槽位的显示资源 |
| ⚡ | **快捷触发** | 前台服务提供屏幕顶角斜滑热区，快速进入工作区 |

## 🧩 系统架构

<div align="center">
  <img src="docs/images/architecture.svg" alt="One Step architecture overview" width="90%" />
</div>

<br />

```mermaid
flowchart TB
  U["用户交互"] --> A[":app · 工作区 UI"]
  A --> S["Slot / Transfer 状态"]
  S --> C["VdHostController / ShellPort"]
  C --> H[":hosting · HostShellService"]
  H --> V["Virtual Display / Surface"]
  H --> I["触控校验与事件注入"]
  A --> P["Shizuku / Wireless ADB"]
  P --> C
```

| 模块 | 职责 |
| --- | --- |
| `:app` | 应用入口、Compose 工作区 UI、Slot 展示与状态、拖放和内容传递 |
| `:hosting` | 宿主服务、显示槽位生命周期、Surface 管理、触控注入及资源释放 |

> `:hosting` 目前是由 `:app` 引用的 Android library module，并非已承诺兼容性的通用 SDK。

<details>
<summary><b>Slot 生命周期（点击展开）</b></summary>

<br />

```mermaid
stateDiagram-v2
  [*] --> Idle
  Idle --> Starting: 请求显示
  Starting --> Live: 显示资源就绪
  Starting --> Failed: 重试耗尽
  Live --> Idle: 预算回收
  Live --> Releasing: 关闭
  Idle --> Releasing: 关闭
  Releasing --> [*]
```

</details>

## 🚀 快速开始

### 下载体验（推荐）

无需编译，直接安装即可体验：

1. 前往 [Releases](https://github.com/LiuYang-Y/one-step/releases) 下载最新版本 APK 并安装（支持 Android 8.0 / API 26 及以上）。
2. 启动 [Shizuku](https://shizuku.rikka.app/)（无线调试或 Root 模式均可），在 Shizuku 中为 **One Step** 授权。
3. 打开应用并授予悬浮窗（显示在其他应用上层）及所需交互权限，即可通过边缘手势呼出多窗口工作区。

### 从源码构建

### 环境要求

| 项目 | 要求 |
| --- | --- |
| JDK | 17 |
| Android Studio | 支持 AGP 9.5.x 的版本（以官方兼容表为准） |
| Android SDK | Platform 37（`compileSdk`） |
| 运行设备 | Android 8.0（API 26）及以上 |
| 系统能力 | 通过 Shizuku 或无线 ADB 授权接入，见 [ADB / Shizuku](docs/ADB_SETUP.md) |

### 构建

```bash
git clone https://github.com/LiuYang-Y/one-step.git
cd one-step
./gradlew :app:assembleDebug
```

Debug APK 位于 `app/build/outputs/apk/debug/`。

> **关于 Gradle 下载源**：`gradle/wrapper/gradle-wrapper.properties` 当前使用腾讯云镜像下载 Gradle 9.6.0。若你的网络可访问官方源，可按该文件内的注释切换回 `services.gradle.org`。
>
> 构建结果取决于 Gradle Wrapper、Android Gradle Plugin、SDK 与本机环境。

### 运行测试

```bash
./gradlew testDebugUnitTest
```

仓库包含 `:app`（4 个）与 `:hosting`（12 个）单元测试文件。测试通过不等于设备兼容性已验证。

## 🛠 技术栈

| 类别 | 内容 |
| --- | --- |
| 语言 / 构建 | Kotlin 2.4.20 · Android Gradle Plugin 9.5.1 · Gradle 9.6.0 · Java 17 |
| UI | Jetpack Compose（BOM 2026.09.00）· Material 3 · Activity Compose |
| 系统接入 | Shizuku API 13.1.5 · libadb-android 3.1.1 · Conscrypt 2.5.3 · AndroidHiddenApiBypass 6.1 |
| SDK 版本 | minSdk 26 · targetSdk 36 · compileSdk 37 |

> 版本以 [`gradle/libs.versions.toml`](gradle/libs.versions.toml) 为准。

## 📁 项目结构

```text
.
├── app/                    # Android 主应用与工作区 UI
├── hosting/                # 显示承载与宿主服务
├── docs/                   # 技术文档与图片素材
│   └── images/
├── .github/                # Issue / PR 模板
├── CONTRIBUTING.md
└── CHANGELOG.md
```

## 📚 技术文档

| 文档 | 内容 |
| --- | --- |
| [总体架构](docs/ARCHITECTURE.md) | 模块划分、关键组件与调用边界 |
| [Virtual Display](docs/VIRTUAL_DISPLAY.md) | Slot、Display、Surface 与资源预算 |
| [输入管线](docs/INPUT_PIPELINE.md) | 多点触控、事件校验与注入 |
| [多任务与内容传递](docs/MULTITASKING.md) | Live Slot、拖放目标与剪贴板 |
| [ADB / Shizuku](docs/ADB_SETUP.md) | 权限入口、无线 ADB 发现与连接 |
| [变更记录](CHANGELOG.md) | 文档与版本历史 |

## 🔐 权限与安全

<details>
<summary><b>权限一览（点击展开）</b></summary>

<br />

根据 Manifest 静态整理。声明权限不代表系统一定授予，运行时授权、特殊应用访问权限与 ADB 授权仍需分别处理。

| 权限 / 组件 | 说明 |
| --- | --- |
| 通知 `POST_NOTIFICATIONS` | 前台服务通知 |
| 悬浮窗 `SYSTEM_ALERT_WINDOW` | 工作区悬浮层 |
| 前台服务 `FOREGROUND_SERVICE_SPECIAL_USE` | 虚拟屏持有者与顶角快捷触发服务 |
| 读取图片 `READ_MEDIA_IMAGES` 等 | 内容传递；API 32 及以下使用 `READ_EXTERNAL_STORAGE` |
| 网络 / WLAN / 多播 | 无线 ADB 服务发现与连接相关 |
| 无障碍服务 | `AdbPairingAccessibilityService`，与无线调试配对流程相关 |

</details>

调试与授权能力会改变设备的系统访问边界，**请只在自己拥有或获准管理的设备上启用**。反馈问题时请遮挡配对码、设备标识等个人信息。

## 🧭 Roadmap

- [ ] 补充真机截图与演示 GIF
- [x] 发布第一个可安装的 Release（APK）
- [ ] 多 Android 版本 / 多厂商 ROM 兼容性验证
- [ ] Slot 重建与资源回收的压力场景测试
- [ ] 多指、快速切换、异常中断下的输入事件测试
- [ ] 无线 ADB 在不同网络环境下的连接验证

## 🤝 参与贡献

欢迎提交 [Issue](https://github.com/LiuYang-Y/one-step/issues/new/choose) 与 Pull Request。开始之前请阅读 [贡献指南](CONTRIBUTING.md)。

如果这个项目对你有启发，点一个 ⭐ 就是最大的支持。


## 📄 开源协议

本项目基于 [GPL-3.0](LICENSE) 开源。


## 🙏 致谢

- [Shizuku](https://github.com/RikkaApps/Shizuku) / [Shizuku-API](https://github.com/RikkaApps/Shizuku-API)
- [libadb-android](https://github.com/MuntashirAkon/libadb-android)
- [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass)
- [Conscrypt](https://github.com/google/conscrypt)

## ⭐ Star History

<a href="https://star-history.com/#LiuYang-Y/one-step&Date">
  <img src="https://api.star-history.com/svg?repos=LiuYang-Y/one-step&type=Date" alt="Star History Chart" width="600" />
</a>

---

<details>
<summary><b>项目状态与已知边界</b></summary>

<br />

### 兼容性与测试状态

- **已验证环境**：已在 `一加ace5 pro coloros17 android17，xiaomi pad6 pro` 上完成基础多窗口并行、跨窗口触控与内容拖放验证。
- **厂商 ROM 适配**：不同定制 ROM 对 Virtual Display、输入法焦点及后台保活的策略存在差异，部分功能在特定系统上可能表现不一致。
- **问题反馈**：如果你在其他机型或系统版本上遇到兼容问题，欢迎携带**机型、Android 版本、ROM 版本与复现步骤**提交 [Issue](https://github.com/LiuYang-Y/one-step/issues)。
</details>

<div align="center">

**One Step — 多窗口，不止于切换。**

</div>
