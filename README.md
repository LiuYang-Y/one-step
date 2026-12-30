<div align="center">

<img src="docs/images/one-step-banner.svg" alt="One Step" width="100%" />

# One Step

### 把 Android 多任务操作，变成一个连续的双模式工作空间

基于 Virtual Display 与 Shizuku 的 Android 多窗口工作区：**影院工作台（模式一）** · **BSP 平铺多窗（模式二）** · **DLNA 顶屏投屏** · **跨窗口触控与内容拖放**

**简体中文** · [English](README.en.md)

![Platform](https://img.shields.io/badge/Platform-Android-42D6C5?style=flat-square)
![minSdk](https://img.shields.io/badge/minSdk-26-42D6C5?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-8B6CFF?style=flat-square)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-8B6CFF?style=flat-square)
[![Stars](https://img.shields.io/github/stars/LiuYang-Y/one-step?style=flat-square&color=F5C542)](https://github.com/LiuYang-Y/one-step/stargazers)
![Last commit](https://img.shields.io/github/last-commit/LiuYang-Y/one-step?style=flat-square)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)](LICENSE)
[![Release](https://img.shields.io/github/v/release/LiuYang-Y/one-step?style=flat-square)](https://github.com/LiuYang-Y/one-step/releases)


[双模式工作区](#-双模式工作区) ·
[核心能力](#-核心能力) ·
[系统架构](#-系统架构) ·
[快速开始](#-快速开始) ·
[技术栈](#-技术栈) ·
[技术文档](#-技术文档) ·
[参与贡献](#-参与贡献)

</div>

---

## 📸 演示

<div align="center">
  <img src="docs/images/workspace.png" width="23%" alt="工作区主界面" />
  <img src="docs/images/multitasking.png" width="23%" alt="多应用并排" />
  <img src="docs/images/transfer.gif" width="23%" alt="内容拖放" />
  <img src="docs/images/theater_auto_top.gif" width="23%" alt="横屏播放自动置顶" />
</div>

> 完整高清实机演示视频：[内容拖放与多窗切换](docs/videos/demo.mp4) · [横屏播放自动置顶（竖屏影院模式）](docs/videos/theater_auto_top.mp4)

## 💡 为什么做 One Step

Android 应用通常以独立任务和窗口为中心。One Step 尝试把多个应用组织进一个**可持续管理、免 Root 的连续工作空间**：

- 由宿主应用管理**窗口槽位（Slot）**与**双模式布局引擎**
- 通过 **Hosting 模块**（Shizuku 受信任 `VirtualDisplay`）承载多应用实时渲染
- 在工作区内统一协调 **120Hz 触控注入、输入法焦点、DLNA 顶屏投屏与跨应用内容流转**

## 🪟 双模式工作区

通过全新**模式控制中心（Mode Control Hub）**，可在两种工作区形态间按需切换并保留会话状态：

| 模式 | 适用场景 | 核心体验 |
| --- | --- | --- |
| **模式一 · 影院 / 工作台多窗** | 边看横屏视频边聊天/刷信息、平板多任务工作台 | 竖屏顶部 16:9 播放区（横屏播放自动升顶 + **DLNA TV 投屏硬解**）+ 副窗收纳轨 + 主舞台；手机横屏自动切换 1:4 黄金竖轨 + 9:16 独立侧窗；主页支持长按快捷菜单、拼音首字母搜索与底栏原底色自适应沉浸 |
| **模式二 · 渐进式平铺多窗** | 高效多应用并排协作、自由切分与无级调比例 | 基于 **BSP 二叉分割引擎** 的 1~4+ 窗自由平铺；支持长按标题栏重排 + **Win11 Snap 布局模板**、120Hz 零延迟无级拖分割线 + **独立高斯毛玻璃遮罩**、双击 50% 均分、全局侧滑「一步分屏」与拖入定向替换/切分、多窗组合预设与悬浮虚拟代理输入框 |

## ✨ 核心能力

| | 能力 | 实现与特性 |
| :-: | --- | --- |
| 🪟 | **双模式多窗引擎** | 模式一影院/工作台布局 + 模式二 BSP 无级平铺多窗，横竖屏及折叠屏展开自动轴向转置，全虚拟屏不断流 |
| 📺 | **顶屏 DLNA / UPnP 投屏** | 内置标准 MediaRenderer 服务端与 Media3 ExoPlayer 硬解播放器（MP4 / HLS / DASH / FLV / MKV），支持同机主屏 App 及局域网内其他设备 TV 投屏 |
| ⌨️ | **三方案软键盘 + 代理输入** | 支持底部锚定抬升（`adjustPan`）、虚拟屏高度缩放（`adjustResize`）与屏内原生键盘（`DISPLAY_IME_POLICY_LOCAL`）自由切换并带仿真预览；另提供看视频零遮挡的悬浮虚拟代理输入框 |
| 🫧 | **丝滑拖拽与毛玻璃遮罩** | 模式二调比例支持 120Hz 1:1 跟手与触边过拖防漂移，自动生成 3-pass 高斯毛玻璃独立遮罩，松手等待新分辨率首帧就绪再平滑溶解 |
| 🙈 | **隐私隐藏与隐藏分身支持** | 模式一/二统一隐私应用隐藏名单，覆盖主页、搜索、A–Z 面板与全局侧滑抽屉；自动发现并精准支持 ColorOS / MIUI 隐藏双开分身（如 `userId=999`）的托管与原生屏启动 |
| 👆 | **120Hz 满帧与异步触控** | 默认 `TextureView` 满帧引擎配合 `oneway` 异步触控队列（`ACTION_MOVE` 防积压），退后台自动断流省电、闲置副窗自动冻结秒醒 |
| 📦 | **一步中转匣与内容传递** | 接收系统分享（图片 / 文本 / 文件）与剪贴板流转，直接拖放至任意运行中窗口 |
| ⚡ | **全局边缘侧滑抽屉** | 屏幕边缘滑出 A–Z 高斯波浪字母索引，支持桌面外直呼、原生应用内「一步分屏」与新装应用/分身热刷新 |
| 🛡 | **高风控兜底与免 Root 接入** | 内置支付/银行/相机原生屏直出名单与标题栏一键「弹射回原生屏」；通过 Shizuku 或无线 ADB 自动配对接入，无需 Root |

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
| `:app` | 应用入口、双模式控制中心、模式一/二 Compose 工作区 UI、BSP 平铺引擎、全局侧滑抽屉、一步中转匣与顶屏 DLNA 投屏播放器 |
| `:hosting` | Shizuku 宿主服务、受信任虚拟屏生命周期、Surface 同步截帧与取色、异步多指触控/按键注入、无线 ADB 自动配对与资源自愈 |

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

1. 前往 [Releases](https://github.com/LiuYang-Y/one-step/releases) 下载最新版 APK（当前最新为 **[v2.0.0](https://github.com/LiuYang-Y/one-step/releases/tag/v2.0.0)**，支持 Android 8.0 / API 26 及以上，与 `v1.0.3` / `v1.0.4` 同签名可无损覆盖升级）。
2. 启动 [Shizuku](https://shizuku.rikka.app/)（无线调试或 Root 模式均可），在 Shizuku 中为 **One Step** 授权；也可在应用内使用无线调试引导完成自动配对。
3. 打开应用并授予悬浮窗（显示在其他应用上层）及所需交互权限，在**模式控制中心**选择模式一或模式二，即可通过边缘手势随时呼出多窗口工作区。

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

仓库包含 `:app`（8 个）与 `:hosting`（14 个）共 22 个单元测试套件。测试通过不等于所有机型与定制 ROM 兼容性已验证。

## 🛠 技术栈

| 类别 | 内容 |
| --- | --- |
| 语言 / 构建 | Kotlin 2.4.20 · Android Gradle Plugin 9.5.1 · Gradle 9.6.0 · Java 17 |
| UI | Jetpack Compose（BOM 2026.09.00）· Material 3 · Activity Compose |
| 媒体与投屏 | Media3 ExoPlayer 1.11.1（HLS / DASH / MP4 硬解）· 自研纯 Kotlin UPnP / DLNA MediaRenderer |
| 系统接入 | Shizuku API 13.1.5 · libadb-android 3.1.1 · Conscrypt 2.5.3 · AndroidHiddenApiBypass 6.1 |
| SDK 版本 | minSdk 26 · targetSdk 36 · compileSdk 37 |

> 版本以 [`gradle/libs.versions.toml`](gradle/libs.versions.toml) 为准。

## 📁 项目结构

```text
.
├── app/                    # Android 主应用与双模式工作区 UI
│   └── src/main/java/com/qingke/desk/
│       ├── cast/           # 顶屏 DLNA / UPnP 接收端与 Media3 播放器
│       ├── onestep/        # 主入口、双模式控制中心与全局边缘侧滑抽屉
│       └── shell/          # 模式一/二工作区、BSP 分割引擎、中转匣与更新检测
├── hosting/                # 受信任虚拟屏承载、异步输入注入与无线 ADB 宿主服务
├── docs/                   # 技术文档与实机演示素材
│   ├── images/
│   └── videos/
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

- [x] 补充真机截图与演示 GIF
- [x] 发布可安装的 Release（APK）与应用内更新检测
- [x] 模式一：顶屏 DLNA / UPnP TV 投屏硬解接收与局域网互投
- [x] 模式二：BSP 渐进式平铺多窗、Win11 Snap 模板与毛玻璃跟手拖拽遮罩
- [x] 双模式隐私应用隐藏与隐藏双开分身精准支持
- [x] 主屏软键盘三方案自由切换与多厂商 ROM 兼容性验证（ColorOS / HyperOS / One UI）
- [ ] 单应用偏好独立记忆（横竖屏偏好 / 锁定实时刷新）
- [ ] 折叠屏展开/折叠态独立布局比例记忆
- [ ] 侧边呼出浮条样式、透明度与震动反馈自定义

## 🤝 参与贡献与交流

- 欢迎提交 [Issue](https://github.com/LiuYang-Y/one-step/issues/new/choose) 与 Pull Request，开始之前请阅读 [贡献指南](CONTRIBUTING.md)。
- 官方 QQ 交流群：`1139672822`（应用内「设置 → 更新与社群」支持一键加群或复制群号）。

如果这个项目对你有启发，点一个 ⭐ 就是最大的支持。


## 📄 开源协议

本项目基于 [GPL-3.0](LICENSE) 开源。


## 🙏 致谢

- [Shizuku](https://github.com/RikkaApps/Shizuku) / [Shizuku-API](https://github.com/RikkaApps/Shizuku-API)
- [AndroidX Media3](https://github.com/androidx/media)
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

- **已验证环境**：已在 `一加 Ace 5 Pro（ColorOS 17 / Android 17）`、`小米平板 6 Pro` 上完成基础多窗口并行、跨窗口触控与内容拖放验证。
- **厂商 ROM 适配**：不同定制 ROM 对 Virtual Display、输入法焦点及后台保活的策略存在差异，部分功能在特定系统上可能表现不一致。
- **问题反馈**：如果你在其他机型或系统版本上遇到兼容问题，欢迎携带**机型、Android 版本、ROM 版本与复现步骤**提交 [Issue](https://github.com/LiuYang-Y/one-step/issues)。
</details>

<div align="center">

**One Step — 多窗口，不止于切换。**

</div>
