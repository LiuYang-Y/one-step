<div align="center">

<img src="docs/images/one-step-banner.svg" alt="One Step" width="100%" />

# One Step

### Turn Android multitasking into one continuous dual-mode workspace

A rootless multi-window workspace for Android built on Virtual Display & Shizuku: **Theater Workbench (Mode 1)** · **BSP Tiling Multi-Window (Mode 2)** · **DLNA TV Casting** · **Cross-window Touch & Drag-and-Drop**

[简体中文](README.md) · **English**

![Platform](https://img.shields.io/badge/Platform-Android-42D6C5?style=flat-square)
![minSdk](https://img.shields.io/badge/minSdk-26-42D6C5?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-8B6CFF?style=flat-square)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-8B6CFF?style=flat-square)
[![Stars](https://img.shields.io/github/stars/LiuYang-Y/one-step?style=flat-square&color=F5C542)](https://github.com/LiuYang-Y/one-step/stargazers)
![Last commit](https://img.shields.io/github/last-commit/LiuYang-Y/one-step?style=flat-square)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)](LICENSE)
[![Release](https://img.shields.io/github/v/release/LiuYang-Y/one-step?style=flat-square)](https://github.com/LiuYang-Y/one-step/releases)


[Dual Modes](#-dual-mode-workspace-v200) ·
[Features](#-features) ·
[Architecture](#-architecture) ·
[Quick Start](#-quick-start) ·
[Tech Stack](#-tech-stack) ·
[Documentation](#-documentation) ·
[Contributing](#-contributing)

</div>

---

## 📸 Demo

<div align="center">
  <img src="docs/images/workspace.png" width="23%" alt="Workspace" />
  <img src="docs/images/multitasking.png" width="23%" alt="Apps side by side" />
  <img src="docs/images/transfer.gif" width="23%" alt="Drag and drop" />
  <img src="docs/images/theater_auto_top.gif" width="23%" alt="Auto-top landscape theater" />
</div>

> Full HD real-device demo videos: [Drag-and-drop & multi-window](docs/videos/demo.mp4) · [Auto-top landscape theater mode](docs/videos/theater_auto_top.mp4)

## 💡 Why One Step

Android apps are usually organized around separate tasks and windows. One Step brings multiple apps into a **single, rootless, continuously managed workspace**:

- The host app manages **window slots (Slots)** and a **dual-mode layout engine**
- The **Hosting module** (trusted `VirtualDisplay` via Shizuku) renders live apps smoothly
- The workspace coordinates **120Hz touch injection, IME focus, DLNA top-screen casting, and cross-app content flow**

## 🪟 Dual-Mode Workspace (v2.0.0)

Switch seamlessly between two tailored workspace paradigms via the new **Mode Control Hub** while keeping live sessions intact:

| Mode | Best For | Highlights |
| --- | --- | --- |
| **Mode 1 · Theater / Workbench** | Watching landscape videos while chatting, tablet multi-tasking | Collapsible 16:9 top media zone (auto-promote landscape playback + **DLNA TV Cast receiver**) + sub-task rail + main stage; 1:4 phone landscape rail + 9:16 portrait side pane; home quick-action menu, pinyin initial search & adaptive bottom bar color matching |
| **Mode 2 · Progressive BSP Tiling** | Side-by-side multi-app workflows & stepless layout resizing | **BSP binary space partitioning** for 1–4+ tiled panes with automatic axis transpose on rotation/foldables; drag title bar to rearrange + **Win11 Snap templates**, 120Hz 1:1 divider resizing with **per-pane frosted Gaussian blur masks**, double-tap 50/50 split, global edge swipe "one-step split", saved combo presets & floating virtual proxy input |

## ✨ Features

| | Capability | Details |
| :-: | --- | --- |
| 🪟 | **Dual-mode multi-window** | Mode 1 Theater Workbench + Mode 2 BSP stepless tiling; automatic orientation & foldable transposition without dropping live streams |
| 📺 | **DLNA / UPnP TV Cast** | Built-in MediaRenderer server + Media3 ExoPlayer hardware decoding (MP4 / HLS / DASH / FLV / MKV), supporting both on-device and LAN casting |
| ⌨️ | **3 IME modes + Proxy input** | Switch between bottom-anchored pan (`adjustPan`), virtual display resize (`adjustResize`), and local display IME (`DISPLAY_IME_POLICY_LOCAL`) with interactive previews, plus a floating proxy input bar |
| 🫧 | **Smooth frosted resize masks** | 120Hz zero-lag divider dragging with over-drag drift prevention, 3-pass blurred frosted glass masks per pane, and frame-synced cross-dissolve on release |
| 🙈 | **Privacy hiding & clone apps** | Unified privacy app hiding across Mode 1 & Mode 2 (home, search, A–Z picker & edge drawer); detects and launches hidden clone apps (e.g. `userId=999`) accurately |
| 👆 | **120Hz TextureView & async touch** | `TextureView` full-refresh pipeline with `oneway` async touch dispatch (`ACTION_MOVE` coalescing), background stream suspension & idle pane auto-freeze |
| 📦 | **Transfer shelf & drag-and-drop** | Receive system shares (images / text / files) and clipboard snippets, then drop directly into any live window |
| ⚡ | **Global edge swipe drawer** | Gaussian wave A–Z alphabet rail accessible from outside the app for instant launching, one-step native split & live refresh for newly installed / clone apps |
| 🛡 | **Native fallback & rootless setup** | Native-display allowlist for payment/banking/camera apps + one-tap "eject to native display"; works via Shizuku or built-in Wireless ADB auto-pairing |

## 🧩 Architecture

<div align="center">
  <img src="docs/images/architecture.svg" alt="One Step architecture overview" width="90%" />
</div>

<br />

```mermaid
flowchart TB
  U["User interaction"] --> A[":app · Workspace UI"]
  A --> S["Slot / Transfer state"]
  S --> C["VdHostController / ShellPort"]
  C --> H[":hosting · HostShellService"]
  H --> V["Virtual Display / Surface"]
  H --> I["Touch validation & injection"]
  A --> P["Shizuku / Wireless ADB"]
  P --> C
```

| Module | Responsibility |
| --- | --- |
| `:app` | App entry, Mode Control Hub, Mode 1 & Mode 2 Compose workspaces, BSP tiling engine, global edge drawer, transfer shelf, and DLNA top-screen player |
| `:hosting` | Shizuku host service, trusted virtual display lifecycle, Surface snapshot/color sampling, async multi-touch/key injection, Wireless ADB pairing, and self-healing |

> `:hosting` is currently an Android library module referenced by `:app`. It is not a general-purpose SDK with compatibility guarantees.

<details>
<summary><b>Slot lifecycle (click to expand)</b></summary>

<br />

```mermaid
stateDiagram-v2
  [*] --> Idle
  Idle --> Starting: display requested
  Starting --> Live: display resources ready
  Starting --> Failed: retries exhausted
  Live --> Idle: reclaimed by budget
  Live --> Releasing: closed
  Idle --> Releasing: closed
  Releasing --> [*]
```

</details>

## 🚀 Quick Start

### Download & Try (Recommended)

No build required — install the APK directly:

1. Download and install the latest APK from [Releases](https://github.com/LiuYang-Y/one-step/releases) (latest: **[v2.0.0](https://github.com/LiuYang-Y/one-step/releases/tag/v2.0.0)**, requires Android 8.0 / API 26+; signed with the same certificate as `v1.0.3` / `v1.0.4` for seamless in-place upgrades).
2. Start [Shizuku](https://shizuku.rikka.app/) (via Wireless Debugging or Root) and grant permission to **One Step**, or use the in-app Wireless Debugging auto-pairing guide.
3. Open the app, grant the overlay permission ("Display over other apps") and required interaction permissions, choose Mode 1 or Mode 2 in the **Mode Control Hub**, and swipe from the screen edge to summon your workspace.

### Build from Source

### Requirements

| Item | Requirement |
| --- | --- |
| JDK | 17 |
| Android Studio | A version that supports AGP 9.5.x (see the official compatibility table) |
| Android SDK | Platform 37 (`compileSdk`) |
| Device | Android 8.0 (API 26) or later |
| System access | Via Shizuku or wireless ADB authorization, see [ADB / Shizuku](docs/ADB_SETUP.md) |

### Build

```bash
git clone https://github.com/LiuYang-Y/one-step.git
cd one-step
./gradlew :app:assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/`.

> **About the Gradle download source**: `gradle/wrapper/gradle-wrapper.properties` currently downloads Gradle 9.6.0 from a Tencent Cloud mirror. If you can reach the official source, switch back to `services.gradle.org` as described in the comments of that file.
>
> Build results depend on the Gradle Wrapper, Android Gradle Plugin, SDK and your local environment.

### Run tests

```bash
./gradlew testDebugUnitTest
```

The repository contains 22 unit test suites across `:app` (8) and `:hosting` (14). Passing unit tests do not imply compatibility across every device or custom ROM.

## 🛠 Tech Stack

| Category | Details |
| --- | --- |
| Language / build | Kotlin 2.4.20 · Android Gradle Plugin 9.5.1 · Gradle 9.6.0 · Java 17 |
| UI | Jetpack Compose (BOM 2026.09.00) · Material 3 · Activity Compose |
| Media & casting | Media3 ExoPlayer 1.11.1 (HLS / DASH / MP4 hardware decoding) · Pure-Kotlin UPnP / DLNA MediaRenderer |
| System access | Shizuku API 13.1.5 · libadb-android 3.1.1 · Conscrypt 2.5.3 · AndroidHiddenApiBypass 6.1 |
| SDK levels | minSdk 26 · targetSdk 36 · compileSdk 37 |

> Versions follow [`gradle/libs.versions.toml`](gradle/libs.versions.toml).

## 📁 Project Structure

```text
.
├── app/                    # Android app & dual-mode workspace UI
│   └── src/main/java/com/qingke/desk/
│       ├── cast/           # DLNA / UPnP top-screen receiver & Media3 player
│       ├── onestep/        # App entry, Mode Control Hub & global edge drawer
│       └── shell/          # Mode 1/2 workspaces, BSP engine, transfer shelf & updater
├── hosting/                # Trusted Virtual Display hosting, async input & Wireless ADB
├── docs/                   # Technical docs and real-device demo media
│   ├── images/
│   └── videos/
├── .github/                # Issue / PR templates
├── CONTRIBUTING.md
└── CHANGELOG.md
```

## 📚 Documentation

The technical docs are currently written in Chinese.

| Document | Contents |
| --- | --- |
| [Architecture](docs/ARCHITECTURE.md) | Module split, key components and call boundaries |
| [Virtual Display](docs/VIRTUAL_DISPLAY.md) | Slots, Displays, Surfaces and resource budget |
| [Input pipeline](docs/INPUT_PIPELINE.md) | Multi-touch, event validation and injection |
| [Multitasking & content transfer](docs/MULTITASKING.md) | Live Slots, drop targets and clipboard |
| [ADB / Shizuku](docs/ADB_SETUP.md) | Permission entry points, wireless ADB discovery and connection |
| [Changelog](CHANGELOG.md) | Documentation and version history |

## 🔐 Permissions & Safety

<details>
<summary><b>Permissions overview (click to expand)</b></summary>

<br />

Compiled statically from the manifests. A declared permission is not necessarily granted by the system; runtime grants, special app access and ADB authorization are handled separately.

| Permission / component | Purpose |
| --- | --- |
| Notifications `POST_NOTIFICATIONS` | Foreground service notification |
| Overlay `SYSTEM_ALERT_WINDOW` | Workspace overlay |
| Foreground service `FOREGROUND_SERVICE_SPECIAL_USE` | Virtual display holder and corner quick-trigger service |
| Image access `READ_MEDIA_IMAGES` etc. | Content transfer; `READ_EXTERNAL_STORAGE` on API 32 and below |
| Network / Wi-Fi / multicast | Wireless ADB service discovery and connection |
| Accessibility service | `AdbPairingAccessibilityService`, related to the wireless debugging pairing flow |

</details>

Debugging and authorization features change a device's system access boundary. **Enable them only on devices you own or are authorized to manage.** When reporting issues, redact pairing codes, device identifiers and other personal information.

## 🧭 Roadmap

- [x] Add real-device screenshots and demo GIFs
- [x] Publish installable Releases (APK) and in-app update checker
- [x] Mode 1: DLNA / UPnP top-screen TV casting with LAN support
- [x] Mode 2: BSP progressive tiling, Win11 Snap templates & frosted glass resize masks
- [x] Unified privacy app hiding & hidden clone-app support
- [x] 3 selectable IME modes & ROM compatibility fixes (ColorOS / HyperOS / One UI)
- [ ] Per-app preference memory (orientation preference / keep-live lock)
- [ ] Separate split-ratio memory for folded vs. unfolded foldable states
- [ ] Customizable edge-trigger bar style, opacity & haptics

## 🤝 Contributing & Community

- [Issues](https://github.com/LiuYang-Y/one-step/issues/new/choose) and Pull Requests are welcome. Please read the [contributing guide](CONTRIBUTING.md) first.
- Official QQ Group: `1139672822` (also accessible directly in-app via Settings → Updates & Community).

If this project gave you some ideas, a ⭐ is the best way to say thanks.

Released under the [GPL-3.0 License](LICENSE).

## 🙏 Acknowledgements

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

### Compatibility & Test Status

- **Verified environments**: Basic multi-window multitasking, cross-window touch forwarding, and drag-and-drop content transfer have been verified on `OnePlus Ace 5 Pro (ColorOS 17 / Android 17)` and `Xiaomi Pad 6 Pro`.
- **OEM ROM compatibility**: Custom ROMs handle Virtual Displays, IME focus, and background keep-alive differently, so behavior may vary across devices.
- **Feedback**: If you run into compatibility issues on another device or ROM, please open an [Issue](https://github.com/LiuYang-Y/one-step/issues) with your **device model, Android version, ROM version, and reproduction steps**.

<div align="center">

**One Step — more than switching windows.**

</div>
