# Architecture

## Scope

One Step is split into two Gradle modules:

- `:app` — Android application, Compose workspace, app discovery, workspace state and transfer UI.
- `:hosting` — Android library containing the Shizuku integration, host-side service, virtual-display management, input processing and wireless ADB support.

The modules are included by `settings.gradle.kts`. The app depends on the hosting module with `implementation(project(":hosting"))`.

## High-level component map

```text
MainActivity
  |
  +-- Workspace UI / state
  |     +-- WorkspaceModels
  |     +-- WorkspacePanes
  |     +-- WorkspaceOverlays
  |     +-- SlotTransitionEffects
  |     +-- OneStepTransferShelf
  |
  +-- VdHostController (:hosting)
          |
          +-- ShellPort / ShizukuGate
          |       |
          |       +-- IHostShell.aidl
          |               |
          |               v
          |        HostShellService (shell-side)
          |
          +-- VdHostService
                  |
                  +-- slot records and state
                  +-- display creation / resize / release
                  +-- surface attachment
                  +-- live-display budget
                  +-- bounded rebuild attempts
```

This diagram is a conceptual map of responsibilities. It does not imply that every UI action invokes every component synchronously.

## Application layer

`MainActivity.kt` is the Android entry point. It configures the app window and maintains incoming transfer-related state flows. The manifest declares configuration-change handling for orientation, screen size, density, keyboard visibility and UI mode. This is intended to let the activity handle relevant configuration changes without an automatic full recreation; device behavior should still be verified.

The workspace implementation is primarily in `app/src/main/java/com/qingke/desk/shell/`:

- `WorkspaceModels.kt` defines workspace data and app-index related models.
- `WorkspacePanes.kt` contains the main workspace panes.
- `WorkspaceOverlays.kt` contains workspace overlays and settings surfaces.
- `SlotTransitionEffects.kt` composes the live-slot layer and slot-card transitions.
- `GraceMotionEffects.kt` contains motion and visual interaction helpers.
- `OneStepTransferShelf.kt` handles transfer classification, drop-target selection and clipboard history.

## Hosting boundary

The app-facing controller coordinates hosting operations. The hosting module contains both the UI-facing controller/service abstractions and the shell-side implementation.

`IHostShell.aidl` defines the Binder contract used across the host boundary. `ShellPort.kt`, `ShizukuGate.kt` and related classes manage the Shizuku authorization/connection lifecycle. `HostShellService.kt` performs privileged host operations, while `VdHostService.kt` maintains slot-oriented state and display lifecycle policy.

The code uses Android platform APIs and hidden/system-facing behavior. This makes Android version and OEM differences important; it should not be presented as a portable Android multi-window SDK without additional API and compatibility work.

## Main runtime flows

### Open or update a slot

1. The workspace/controller requests a slot operation.
2. `VdHostService.openOrUpdateSlot(...)` creates or updates the logical slot record.
3. The slot's target package and viewport/aspect information are updated.
4. If an existing display needs a changed configuration, the service routes the resize through the applicable host path.
5. When a surface becomes available, `attachSlotSurface(...)` attaches it and updates activity metadata.

### Input

1. The slot view receives touch input.
2. The controller forwards the event data with the target display identity.
3. The shell-side service validates the display and pointer arrays.
4. `TouchStreamSanitizer` repairs or rejects malformed pointer sequences.
5. Valid sanitized events are injected into the target display.

See [Input pipeline](INPUT_PIPELINE.md).

### Wireless debugging

1. `WirelessAdbDiscovery` listens for Android wireless-debugging NSD service records.
2. Pairing and connection endpoints are tracked separately.
3. `LocalAdbConnectionManager` uses the discovered endpoint and the local ADB library to pair/connect.
4. ADB shell streams are used for supported local commands.

See [Wireless ADB](ADB_SETUP.md).

## Resource and failure policy

The hosting layer distinguishes logical slot state from the set of currently live display resources. A configured live-slot budget prevents the service from retaining an unbounded number of active display resources. Non-protected candidates can be released and represented as idle/hibernated slots. Rebuild attempts are bounded; a slot can transition to a failed state after the configured attempt limit.

Cleanup is explicit: the shell service releases input/IME/audio-related helpers and display/surface resources during teardown.

## Design constraints

- Virtual displays are system resources, not merely UI containers.
- A valid `Surface` and display lifecycle are coupled; detachment, resizing and process death must be handled.
- Binder calls cross a process/service boundary and must tolerate service disconnection.
- Input event streams are stateful; pointer IDs and action ordering must remain coherent.
- Wireless debugging discovery does not guarantee that pairing or connection will succeed.
- Hidden APIs and privileged display flags can change across Android versions and OEM builds.

## Verification boundary

This document was prepared by source inspection. It does not claim a successful build, passing test suite, measured frame rate, measured input latency or broad device compatibility. Record those results only after running the relevant checks.