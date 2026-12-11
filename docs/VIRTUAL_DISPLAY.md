# Virtual display lifecycle

## Responsibilities

`VdHostService.kt` owns slot-oriented display lifecycle policy. `HostShellService.kt` performs shell-side display operations and input injection. `VdHostController.kt` exposes the hosting functionality to the application layer.

A slot is a logical unit representing a hosted app and its viewport configuration. A live display is an allocated Android display resource attached to a usable output surface. These are related, but not interchangeable concepts.

## Slot open/update

`openOrUpdateSlot(...)` updates the slot record, including target package and aspect/viewport information. For an existing slot it refreshes activity metadata. If the target or viewport configuration changes, the service may clear viewport overrides and resize the associated display.

The implementation supports more than one host path: shell-owned display operations are routed through the shell service, while a local VirtualDisplay path is also present. Documentation and diagnostics should identify which path was active rather than treating them as identical.

## Surface attachment

`attachSlotSurface(...)` updates the slot's surface token/reference and last-active timestamp. If a live display already exists, the service checks whether its dimensions/configuration need adjustment. The shell-owned path ensures the shell service is available before applying resize/surface/IME operations; the local path uses the local VirtualDisplay mechanism.

Surface lifecycle events matter: a display may need to be detached, rebound or released when its output surface changes or becomes invalid.

## Live-display budget and hibernation

`enforceLiveSlotBudget(protectedSlotId)` checks the number of live slots against `MAX_LIVE_SLOTS`. When the budget is reached, it chooses an eligible non-protected slot using surface availability and last-active metadata, releases that display and marks the slot idle/hibernated.

Consequences:

- The workspace can retain logical slot records without keeping every display allocated.
- The number of logical slots must not be advertised as the number of simultaneously live app displays.
- Resuming a hibernated slot may require display reconstruction and app relaunch/re-attachment behavior; exact continuity depends on the implementation path and target app.
- The configured budget is an implementation policy, not a hardware-independent concurrency guarantee.

## Rebuild and failure handling

`startOrRebuildSlot(...)` tracks attempts, cancels a previous build job and applies a configured retry delay. Once the attempt limit is exceeded, the slot is marked failed rather than retrying indefinitely.

This is a bounded recovery strategy. It does not guarantee that every app can always be launched or restored.

## Teardown

The shell-side service has a resource-release path that clears touch-sanitizer state and helper components, stops polling/checking work and releases display/surface resources. Service destruction should be treated as a lifecycle event that invalidates resources held by the UI/controller.

## Practical debugging checklist

- Confirm Shizuku is running and the required authorization is granted.
- Confirm whether the slot has a display ID and whether it is currently live.
- Confirm that the expected surface is attached and valid.
- Inspect slot state, rebuild attempt count and host logs.
- Check whether the live-display budget caused a slot to hibernate.
- Re-test focus, IME behavior and task placement on the target Android/OEM build.