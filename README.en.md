<div align="center">

<img src="docs/images/one-step-banner.svg" alt="One Step" width="100%" />

# One Step

### Turn Android multitasking into one continuous workspace

A multi-window workspace for Android built on Virtual Display: run apps side by side · route touch across windows · drag content between them

[简体中文](README.md) · **English**

![Platform](https://img.shields.io/badge/Platform-Android-42D6C5?style=flat-square)
![minSdk](https://img.shields.io/badge/minSdk-26-42D6C5?style=flat-square)
![Kotlin](https://img.shields.io/badge/Kotlin-2.4.20-8B6CFF?style=flat-square)
![UI](https://img.shields.io/badge/UI-Jetpack%20Compose-8B6CFF?style=flat-square)
![Version](https://img.shields.io/badge/version-1.0.2-555?style=flat-square)
[![Stars](https://img.shields.io/github/stars/LiuYang-Y/one-step?style=flat-square&color=F5C542)](https://github.com/LiuYang-Y/one-step/stargazers)
![Last commit](https://img.shields.io/github/last-commit/LiuYang-Y/one-step?style=flat-square)
[![License](https://img.shields.io/badge/License-GPL--3.0-blue?style=flat-square)](LICENSE)
[![Release](https://img.shields.io/github/v/release/LiuYang-Y/one-step?style=flat-square)](https://github.com/LiuYang-Y/one-step/releases)


[Features](#-features) ·
[Architecture](#-architecture) ·
[Quick Start](#-quick-start) ·
[Tech Stack](#-tech-stack) ·
[Documentation](#-documentation) ·
[Contributing](#-contributing)

</div>

---

<!-- ═══════════════ Screenshots / demo (not enabled yet) ═══════════════
After you add real device screenshots:
1. Put the images in docs/images/ (file names are listed in docs/images/SCREENSHOTS.md)
2. Remove the HTML comment opener at the very top of this block and the closer at the very end

## 📸 Demo

<div align="center">
  <img src="docs/images/workspace.png" width="30%" alt="Workspace" />
  <img src="docs/images/multitasking.png" width="30%" alt="Apps side by side" />
  <img src="docs/images/transfer.gif" width="30%" alt="Drag and drop" />
</div>
═══════════════════════════════════════════════════════════════════════ -->

## 💡 Why One Step

Android apps are usually organized around separate tasks and windows. One Step explores organizing several apps into a **single, manageable workspace**:

- The host app manages **window slots (Slots)**
- The **Hosting module** carries the display of target apps
- The workspace coordinates **touch input, focus and content flow**

## ✨ Features

| | Capability | Approach |
| :-: | --- | --- |
| 🪟 | **Multi-app workspace** | Slots as the management unit, tracking target app, display parameters and Surface state |
| 🖥 | **Virtual Display** | The Hosting module creates, updates and releases display resources |
| 👆 | **Multi-touch forwarding** | Input validation, per-pointer state tracking and event injection |
| 📦 | **Content transfer** | Receives system shares (images / text / files), resolves drop targets (Quick App, main / side / top Slot) and builds target-display commands |
| 🔌 | **ADB / Shizuku** | System capability gating, wireless ADB service discovery and connection |
| ♻️ | **Resource management** | Live Slot budget; reclaims display resources from non-protected Slots |
| ⚡ | **Quick trigger** | A foreground service provides a diagonal-swipe hot zone at a screen corner for fast entry |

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
| `:app` | App entry, Compose workspace UI, Slot presentation and state, drag-and-drop and content transfer |
| `:hosting` | Host services, display slot lifecycle, Surface management, touch injection and resource release |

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

## 🚀 Quick Start### Download & Try (Recommended)

No build required — install the APK directly:

1. Download and install the latest APK from [Releases](https://github.com/LiuYang-Y/one-step/releases) (requires Android 8.0 / API 26 or higher).
2. Start [Shizuku](https://shizuku.rikka.app/) (via Wireless Debugging or Root) and grant permission to **One Step**.
3. Open the app, grant the overlay permission ("Display over other apps") and required interaction permissions, then swipe diagonally from the top corner to open the multi-window workspace.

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
> Build results depend on the Gradle Wrapper, Android Gradle Plugin, SDK and your local environment. The commands above were not executed while preparing this document.

### Run tests

```bash
./gradlew testDebugUnitTest
```

The repository contains unit test files for `:app` (4) and `:hosting` (12). Passing tests do not imply that device compatibility has been verified.

## 🛠 Tech Stack

| Category | Details |
| --- | --- |
| Language / build | Kotlin 2.4.20 · Android Gradle Plugin 9.5.1 · Gradle 9.6.0 · Java 17 |
| UI | Jetpack Compose (BOM 2026.09.00) · Material 3 · Activity Compose |
| System access | Shizuku API 13.1.5 · libadb-android 3.1.1 · Conscrypt 2.5.3 · AndroidHiddenApiBypass 6.1 |
| SDK levels | minSdk 26 · targetSdk 36 · compileSdk 37 |

> Versions follow [`gradle/libs.versions.toml`](gradle/libs.versions.toml).

## 📁 Project Structure

```text
.
├── app/                    # Android app and workspace UI
├── hosting/                # Display hosting and host services
├── docs/                   # Technical docs and image assets
│   └── images/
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

- [ ] Add real-device screenshots and a demo GIF
- [x] Publish the first installable Release (APK)
- [ ] Verify compatibility across Android versions and vendor ROMs
- [ ] Stress-test Slot rebuild and resource reclamation
- [ ] Test input handling with multi-finger, rapid switching and abnormal interruptions
- [ ] Verify wireless ADB connection across different network environments

## 🤝 Contributing

[Issues](https://github.com/LiuYang-Y/one-step/issues/new/choose) and Pull Requests are welcome. Please read the [contributing guide](CONTRIBUTING.md) first.

If this project gave you some ideas, a ⭐ is the best way to say thanks.

Released under the [GPL-3.0 License](LICENSE).

## 🙏 Acknowledgements

- [Shizuku](https://github.com/RikkaApps/Shizuku) / [Shizuku-API](https://github.com/RikkaApps/Shizuku-API)
- [libadb-android](https://github.com/MuntashirAkon/libadb-android)
- [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass)
- [Conscrypt](https://github.com/google/conscrypt)

## ⭐ Star History

<a href="https://star-history.com/#LiuYang-Y/one-step&Date">
  <img src="https://api.star-history.com/svg?repos=LiuYang-Y/one-step&type=Date" alt="Star History Chart" width="600" />
</a>

---

- **Verified environments**: Basic multi-window multitasking, cross-window touch forwarding, and drag-and-drop content transfer have been verified on `OnePlus Ace 5 Pro (ColorOS 17 / Android 17)` and `Xiaomi Pad 6 Pro`.
- **OEM ROM compatibility**: Custom ROMs handle Virtual Displays, IME focus, and background keep-alive differently, so behavior may vary across devices.
- **Feedback**: If you run into compatibility issues on another device or ROM, please open an [Issue](https://github.com/LiuYang-Y/one-step/issues) with your **device model, Android version, ROM version, and reproduction steps**.

<div align="center">

**One Step — more than switching windows.**

</div>
