# One Step

**An Android multitasking workspace built around virtual displays, Shizuku and Jetpack Compose.**

One Step is an Android workspace project that brings multiple app surfaces into a single interactive workspace. The repository contains an application module (`:app`) and a hosting library module (`:hosting`). The app module owns the workspace experience and UI; the hosting module contains the Shizuku-backed host service, virtual-display lifecycle management, input forwarding and wireless ADB support.

> 文档说明：本文档根据仓库当前源码和 Gradle 配置整理。它描述的是代码中可确认的实现，不代表所有设备上的行为都已通过实机验证。兼容性、性能和设备厂商差异仍需结合目标设备测试。

## What it does

- **Workspace UI** — Compose-based workspace with a main app area, additional task slots and adaptive layouts for portrait and landscape use.
- **Virtual-display hosting** — creates and manages app display slots through the hosting layer, including surface attachment, display resizing and cleanup.
- **Slot lifecycle management** — tracks slot state and activity, retries failed builds within a bounded policy, and can hibernate live displays when the configured live-display budget is reached.
- **Input forwarding** — forwards multi-pointer touch data to the hosted display and sanitizes event sequences before injection.
- **Wireless debugging support** — discovers Android wireless debugging services through NSD/mDNS and manages local ADB pairing and TLS connections.
- **Cross-window transfer helpers** — recognizes image/file transfer types, resolves drop targets and maintains a bounded clipboard history.

## Project structure

```text
.
├── app/       # Android application and Compose workspace
├── hosting/   # Android library: Shizuku host, virtual displays and input pipeline
├── docs/      # Architecture and implementation notes
├── gradle/
└── README.md
```

### Main components

| Component | Responsibility |
|---|---|
| `MainActivity.kt` | Application entry point, window configuration and incoming transfer state |
| `WorkspaceModels.kt` | Workspace and app-index models |
| `WorkspacePanes.kt` / `WorkspaceOverlays.kt` | Workspace panes and overlays |
| `SlotTransitionEffects.kt` | Live-slot layer, slot card presentation and transition interactions |
| `OneStepTransferShelf.kt` | Transfer-kind inference, drop-target resolution and clipboard history |
| `VdHostController.kt` | UI-facing hosting controller and slot state coordination |
| `VdHostService.kt` | Slot/display lifecycle, surface attachment, retry and live-display budget |
| `HostShellService.kt` | Shell-side display operations and input injection |
| `TouchStreamSanitizer.kt` | Per-display touch pointer state machine |
| `WirelessAdbDiscovery.kt` | NSD/mDNS discovery for wireless debugging endpoints |
| `LocalAdbConnectionManager.kt` | Local ADB pairing, connection and shell stream operations |

## Architecture at a glance

```text
Compose workspace (:app)
        |
        v
VdHostController
        |
        | Binder / AIDL boundary
        v
Shizuku UserService / shell-side host
        |
        +--> Virtual display lifecycle
        +--> Surface attachment and resizing
        +--> Input event sanitization and injection
        +--> Display/task and IME policies
```

The `:hosting` module is an Android library module consumed by `:app` through `implementation(project(":hosting"))`. It is not currently documented as a standalone, published SDK: its APIs, permissions, hidden-API usage and lifecycle assumptions should be reviewed before external reuse.

## Requirements

The checked-in version catalog currently specifies:

- `minSdk = 26` (Android 8.0)
- `targetSdk = 36`
- `compileSdk = 37`
- Java compatibility = 17
- Android Gradle Plugin and Kotlin versions are managed in `gradle/libs.versions.toml`.

The hosting path depends on Shizuku and Android platform capabilities. Actual feature availability can vary by Android release and device manufacturer. A working Shizuku environment and the required authorization are needed for the privileged hosting path.

## Build

Use a JDK 17 environment and install the Android SDK components required by the configured compile SDK.

```bash
# Debug APK
./gradlew :app:assembleDebug

# Release APK
./gradlew :app:assembleRelease

# Unit tests
./gradlew test
```

These are the repository's Gradle tasks; this documentation update does not claim that they were executed successfully. Release builds enable code minification and resource shrinking in the app module.

## Implementation notes

- A workspace slot is a logical task record; it should not be confused with a display that is currently live.
- `VdHostService` enforces a configured live-slot budget. When the budget is reached, it can release a non-protected live display and mark the corresponding slot idle/hibernated.
- `TouchStreamSanitizer` keeps pointer state per display and repairs malformed or interrupted event streams, including dangling pointers before a new gesture.
- Wireless ADB discovery and ADB connection are separate steps: discovery finds pairing/connect endpoints; the connection manager performs pairing or TLS connection.
- Device-specific behavior such as focus, task placement, IME routing and trusted display flags requires real-device validation.

## Documentation

- [Architecture](docs/ARCHITECTURE.md)
- [Virtual display lifecycle](docs/VIRTUAL_DISPLAY.md)
- [Input pipeline](docs/INPUT_PIPELINE.md)
- [Workspace and slot scheduling](docs/MULTITASKING.md)
- [Wireless ADB](docs/ADB_SETUP.md)
- [Contributing](CONTRIBUTING.md)
- [Changelog](CHANGELOG.md)

## Screenshots and demo

Add real screenshots or a short screen recording here before publishing a public release. Suggested assets:

```text
docs/
└── images/
    ├── workspace-landscape.png
    ├── workspace-portrait.png
    ├── multi-window-demo.gif
    └── transfer-demo.gif
```

Do not use mock screenshots that imply unimplemented behavior. Include device model, Android version and relevant setup notes for demo recordings.

## Current limitations and verification status

- Android virtual-display and task-management behavior is platform- and OEM-dependent.
- The live-display budget means the number of logical slots is not the same as the number of simultaneously live displays.
- `:hosting` is currently an in-repository Android library dependency, not a versioned public SDK.
- Source inspection alone cannot establish latency, frame rate, battery use, stability or compatibility across devices.
- Build, unit-test and hardware-validation results should be added only after running them in the corresponding environment.

## License

No license file was found in the repository at the time this documentation was prepared. Until a license is selected and committed, do not describe the project as open-source under a particular license or assume others have permission to redistribute modified copies.

## Acknowledgements

This project uses or references upstream work including [Shizuku](https://github.com/RikkaApps/Shizuku), [AndroidHiddenApiBypass](https://github.com/LSPosed/AndroidHiddenApiBypass), [libadb-android](https://github.com/MuntashirAkon/libadb-android) and [Conscrypt](https://github.com/google/conscrypt). See their respective repositories for licenses and notices.