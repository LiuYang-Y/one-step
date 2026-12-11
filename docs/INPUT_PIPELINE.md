# Input pipeline

## Overview

One Step forwards touch interaction from a workspace slot view to the Android display hosting the target app. The pipeline is stateful because Android multi-touch events describe transitions in a pointer set, not isolated coordinate samples.

Relevant implementation files:

- `app/.../OneStepSlotView.kt` — slot-side view/input surface (verify exact UI path when changing it).
- `hosting/.../VdHostController.kt` — app-facing coordination.
- `hosting/.../VdHostService.kt` — slot-level input routing.
- `hosting/.../HostShellService.kt` — shell-side validation and injection.
- `hosting/.../TouchStreamSanitizer.kt` — pointer-sequence state machine.

## Event flow

```text
Slot view
   |
   v
Controller / slot routing
   |
   v
VdHostService.injectSlotMultiTouch(...)
   |
   v
HostShellService.injectMultiTouchEvent(...)
   |
   +--> validate display ID and pointer arrays
   |
   +--> ACTION_DOWN: ensure target display focus
   |
   +--> TouchStreamSanitizer.sanitizeWithTrace(...)
   |
   v
serialized input injection
   |
   v
Android input dispatcher / target display
```

## Sanitizer model

`TouchStreamSanitizer` is a pure Kotlin state machine with per-display state. It tracks active pointer IDs and their most recent positions. Its stated contract is to keep `DOWN`, `POINTER_DOWN`, `MOVE`, `POINTER_UP`, `UP` and `CANCEL` sequences consistent with the active pointer set expected by the input verifier.

Notable behavior visible in the implementation:

- The effective pointer count is bounded by the supplied array lengths and `MAX_POINTERS`.
- Invalid or empty pointer input is rejected with a trace note.
- Event timestamps are normalized so the event time is not earlier than the safe down time.
- A new `ACTION_DOWN` can cause an automatic cancel when a previous gesture left dangling active pointers.
- `clearDisplay(...)` and `clearAll()` reset tracked state.

The sanitizer returns both generated events and optional trace information, allowing callers to log why an input event was altered or skipped.

## Injection-side safeguards

`HostShellService.injectMultiTouchEvent(...)` validates display and pointer data before injection. On an `ACTION_DOWN`, it ensures the virtual display focus path is prepared. Sanitized events are injected under an input lock; if sanitization produces no events, the input is skipped rather than forwarding an invalid sequence.

## Important distinctions

- Pointer IDs are not necessarily the same as pointer array indexes.
- `POINTER_UP` identifies the pointer being lifted through the encoded action index.
- `CANCEL` resets the active gesture; it is not equivalent to a normal `UP`.
- A correct event stream does not by itself guarantee that every target app handles multi-touch identically.
- This document intentionally does not claim a specific maximum finger count without a verified constant/test matrix.

## Testing recommendations

Add or maintain JVM tests for:

1. Normal single-pointer down/move/up.
2. Additional pointer down and pointer-up ordering.
3. Non-contiguous pointer IDs.
4. Missing or duplicated pointer IDs.
5. A new down arriving while old pointers remain active.
6. Invalid pointer counts and mismatched coordinate arrays.
7. Event-time values earlier than down time.
8. Independent state for multiple display IDs.
9. Explicit `CANCEL` and state cleanup.

For device validation, test drag, pinch, rotation gestures and app-specific interactions on multiple Android versions. Record device model, OS build and whether the shell-owned or local display path was used.