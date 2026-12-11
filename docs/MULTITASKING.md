# Workspace and multitasking model

## Workspace presentation

The application layer is built with Jetpack Compose. The workspace code is organized around pane/layout models, overlays and live-slot presentation:

- `WorkspaceModels.kt` — workspace-related models and app indexing.
- `WorkspacePanes.kt` — primary and auxiliary workspace panes.
- `WorkspaceOverlays.kt` — settings and overlay surfaces.
- `SlotTransitionEffects.kt` — unified live-slot layer and animated slot cards.
- `GraceMotionEffects.kt` — motion and gesture presentation helpers.

The main workspace can present a primary app area alongside additional task slots. Layout decisions differ according to available bounds and orientation. Avoid describing a particular layout as universally available unless verified on the target form factor.

## Logical slots versus live displays

The most important scheduling distinction is between:

- **Logical slot** — a workspace record that identifies a task, target app and viewport information.
- **Live display** — an allocated display resource currently associated with a hosted app/surface.
- **Surface attachment** — the output surface currently connected to a live display.

The hosting service can preserve slot-level metadata while releasing a display resource under pressure. Therefore “unlimited windows” or “all slots run concurrently” would be inaccurate descriptions.

## Scheduling and hibernation

`VdHostService.enforceLiveSlotBudget(...)` enforces a configured maximum for live slots. When necessary, it selects a non-protected candidate using surface presence and last-active time, releases its display and changes its state to idle/hibernated.

The exact user-visible restoration experience depends on the rebuild and launch path and on the target app. Documentation should avoid promising that every app resumes at precisely the same internal state.

## Slot transitions

`UnifiedLiveSlotsLayer(...)` receives placements, bounds, orientation and controller callbacks for main/side/top slot interactions. `AnimatedLiveSlotCard(...)` derives its presentation rectangle from the current layout bounds and zone key.

This supports a unified visual layer for live task cards. The precise animation timing and perceived latency should be measured rather than described as “0 ms” or “seamless” without profiling.

## Transfer shelf

`OneStepTransferShelf.kt` contains several concrete transfer helpers:

- `inferTransferKind(...)` identifies image/file transfer categories using MIME information and file extensions.
- `buildShareToDisplayCommand(...)` constructs an Android `am start --display ...` command and can include user, MIME, URI, text and target package information.
- `resolveTransferDropTarget(...)` maps a drop coordinate to a quick-app, main-slot, side-slot or top-slot destination.
- Clipboard history is deduplicated and bounded; the repository defines a maximum item count.

These are implementation helpers. Actual cross-app URI permissions, content-provider behavior and app compatibility must be tested with representative source and target apps.

## Rotation and configuration

`MainActivity` and the manifest declare handling for a set of configuration changes including orientation and screen-size-related changes. This is intended to let the activity adapt workspace layout without relying on a default activity recreation. It should not be marketed as a guarantee that every hosted app or virtual display remains uninterrupted during every rotation; validate that behavior on real devices.