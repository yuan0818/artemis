# Continuous and multi-finger input

`perform_gesture` is a device action shared by the Pro Operator, Flash, and the
MCP action server. It lets the model choose touch paths from the current screen,
without adding case-specific tools such as `three_finger_screenshot`.

## Where the tool is defined

- `artemis/mcp/action_specs.py`: canonical description and model/wire schemas.
- `artemis/mcp/gestures.py`: typed phases, strict numeric limits and continuity checks.
- `artemis/mcp/action_manifest.py`: optional device capability.
- `artemis/agents/validator/tool_declarations.py`: Flash declaration, projected
  from the same canonical schema used by the Pro Operator.
- `artemis/mcp/action_executor.py` and `artemis/mcp/action_names.py`: lower
  Flash/Pro calls to the same wire action.
- `artemis/mcp/actuators/adb.py`, `controllers/unified_controller.py`,
  `drivers/android/adb_driver.py`, `clients/accessibility_client.py`: host execution.
- `packages/artemis-accessibility-helper/app/src/main/java/com/artemis/helper/CommandServer.java`:
  authenticated `perform_gesture` / `cancel_gesture` RPC routing.
- `ContinuousGesture.java` in the same directory: validation, simultaneous Android
  strokes, continuation, cancellation and confirmed release.

The model receives the tool description and parameter schema in its normal tool
list. No model training or per-case prompt patch is required. The existing
`GestureController.multiTouch()` Java entry point is preserved; the new RPC uses
`ContinuousGesture` so it can also maintain contacts across multiple phases.

## Contract

Model arguments are `phases` and a required `target_description`. The latter
records the intended target and purpose; it is not device evidence and is not
sent to the Android helper. Direct MCP callers provide only `phases`.

### Simple drag to an edge (preferred for directional icon dragging)

```json
{
  "target_description": "Long-press this icon, drag right, hold at the edge for 1200ms, then release",
  "phases": [{
    "kind": "drag_to_edge",
    "start": [300, 400],
    "direction": "right",
    "duration_ms": 800,
    "release_delay_ms": 1200
  }]
}
```

This is a single compound entry, not mixed with explicit phases. The model only
selects a start, direction (`left/right/up/down`) and optional timing. `EdgeDrag.java`
uses current display dimensions to compute an edge target and modest cubic
Bezier controls; Python does not calculate geometry. The target is normally
2% inside the chosen edge, or slightly farther outward if the start is already
in that region. An already extreme start is rejected before touching the device.
This is a geometric endpoint, not a guarantee of the Launcher's page-switch zone.

- `duration_ms`: movement duration only, 1–5000, default 800.
- `hold_ms`: initial stationary long press, 1–5000. If omitted, Java reads
  `ViewConfiguration.getLongPressTimeout()` and adds 150ms of execution margin.
  An out-of-budget device setting is rejected, never silently shortened.
- `release_delay_ms`: endpoint hold, 0–5000, default **0**. Zero makes the
  movement stroke the final stroke and lifts immediately on completion. A
  positive value continues the same held contact into a stationary endpoint
  stroke and lifts only after that delay. It is not a sleep after releasing.

The entire hold/move/dwell sequence is one bounded input transaction, using the
existing cancellation, exclusive input ownership and completion receipt. It
requires Android 8+ and Helper **1.3.3 / version code 10** with
`gesture_drag_to_edge`. Older helpers reject it before input. A normal SDK setup
upgrades the bundled helper. Observe the final screen to verify icon placement
or page switching; this API does not observe while holding or auto-place into
the centre of a new page. Use explicit phases for a preplanned placement path.

The helper enforces elapsed phase time even if Android completes a stationary
continued stroke immediately after DOWN. An early callback must not shorten the
initial long press into a swipe. Contact stays down while the main-thread timer
waits; cancellation releases it before any subsequent movement.

### Explicit phases

- Coordinates are integers from **0 to 1000**, relative to the full current
  display. The helper maps them to pixels on receipt.
- Each phase contains `duration_ms` and `pointers`.
- Each pointer contains an `id` and a `path` of `[x, y]` points.
- All pointers start together and use the phase's duration. A one-point path
  holds still. Multiple points describe a continuous polyline; use extra phases
  when an explicit pause or different speed is needed.
- Optional `control_points: [[c1x,c1y],[c2x,c2y]]` turns a two-point
  `path: [start,end]` into a cubic Bezier. Java builds it with Android
  `Path.cubicTo()` after mapping both endpoints and controls to display pixels;
  Python only validates and passes parameters through. Omit controls for holds
  and polylines. All control coordinates use the same integer 0–1000 bounds.
- IDs remain stable across phases. Each new path must begin at the previous
  path's endpoint. Pointer list order may change; identity does not.
- Contacts remain **down between phases**, and lift at the end of the final
  phase. Separate tool calls do not preserve a held finger.
- Limits: 1–10 pointers, 1–32 phases, 1–128 points per path, 1–5000 ms per phase,
  at most 30000 ms total. Both Python and Android validate the complete plan
  before dispatch; invalid later phases cannot cause a partial gesture.
- One phase supports Android 7+ (API 24); continuation requires Android 8+
  (API 26). Helper 1.3.0 / version code 7 advertises the capability in `/ping`.

### Three-finger downward swipe

Coordinates are illustrative: the model must select suitable positions based on
its current screenshot, language, settings and target behavior.

```json
{
  "target_description": "Perform a simultaneous three-finger downward swipe on the current screen",
  "phases": [{
    "duration_ms": 650,
    "pointers": [
      {"id": 0, "path": [[300, 300], [300, 750]]},
      {"id": 1, "path": [[500, 300], [500, 750]]},
      {"id": 2, "path": [[700, 300], [700, 750]]}
    ]
  }]
}
```

### Hold, drag to the edge, dwell, then place

```json
{
  "target_description": "Hold the chosen launcher icon, drag to the right edge, wait for page switching, then place it",
  "phases": [
    {"duration_ms": 700, "pointers": [{"id": 0, "path": [[300, 400]]}]},
    {"duration_ms": 800, "pointers": [{"id": 0, "path": [[300, 400], [980, 400]]}]},
    {"duration_ms": 1200, "pointers": [{"id": 0, "path": [[980, 400]]}]},
    {"duration_ms": 500, "pointers": [{"id": 0, "path": [[980, 400], [600, 400]]}]}
  ]
}
```

This is one bounded, preplanned transaction. The model observes again after it
finishes; it cannot inspect a screenshot between its phases. It can adjust its
next transaction from new evidence. Adding or removing fingers midway through a
transaction is not supported in this version.

### Native Bezier drag

Use the same continuous gesture with controls on the movement phase:

```json
{
  "target_description": "Long-hold the chosen icon, curve toward the right edge, dwell, then place inside the next page",
  "phases": [
    {"duration_ms": 700, "pointers": [{"id": 0, "path": [[300, 400]]}]},
    {"duration_ms": 1000, "pointers": [{"id": 0, "path": [[300, 400], [980, 400]], "control_points": [[450, 300], [800, 300]]}]},
    {"duration_ms": 1000, "pointers": [{"id": 0, "path": [[980, 400]]}]},
    {"duration_ms": 500, "pointers": [{"id": 0, "path": [[980, 400], [600, 400]]}]}
  ]
}
```

The model chooses the icon, direction, control points, edge target, placement,
and durations from the current screen and task. Coordinates and timing above
are examples, not device-specific defaults. For monotonically rightward motion,
order start/control/end X coordinates increasingly (reverse for leftward; use Y
for vertical motion). A curve changes geometry, not the evidence required to
confirm Launcher page switching or icon placement. Inspect after completion.

Native curves require Helper **1.3.1 / version code 8**, advertising
`gesture_cubic_bezier` alongside `perform_gesture`. Older helpers still accept
ordinary paths; curve requests return `unsupported` before input is sent.
The normal SDK setup upgrades the bundled helper. Direct clients must arrange
that upgrade themselves. Python does not sample or silently straighten curves.

## Outcomes and cancellation

`success=true` requires Android's completion callback for every phase, including
final lift. It means **input delivery completed**, not that a screenshot was
created, an icon moved, or a test assertion passed. Observe the resulting screen
and assert the actual expected behavior. OEM system gestures may treat injected
accessibility input differently from physical input; real-device validation is
still required.

The helper returns `request_id`, `status`, `phases_completed`,
`release_confirmed`, and an error when applicable. The host includes the helper
result in action `detail` and its completion/release receipt in the model-facing
message. Pro persists this executor message into execution history; its earlier
`Action Recorded` tool-shell response is only a planned intent. The validator
does not automatically retry a `perform_gesture` action on failure. An old helper returns `UNSUPPORTED`; invalid plans,
rejected dispatches, timeouts and cancelled gestures remain failures. There is
no sequential-swipe fallback and action requests are not replayed on a lost
network response.

Driver cancellation targets the same request ID. The helper finishes the current
bounded phase (at most 5 seconds), then continues held strokes with a stationary
final lift. If release cannot be confirmed, the helper fences further touch
injection through its gesture APIs. This is not a device-wide lock: existing raw
ADB commands bypass the helper, so the caller must stop further input on an
unknown outcome. Do not automatically retry a drag after an unknown outcome. Inspect
and recover the device/helper before reuse; restarting the helper clears the
in-process fence but does not prove the screen has returned to the expected state.

## Build and verify

From the repository root:

```sh
bash packages/artemis-accessibility-helper/build_apk.sh
.venv/bin/python -m pytest tests/unit/mcp/test_gestures.py tests/unit/mcp/test_action_specs.py tests/unit/runtime/test_helper_bundle.py -q
cd packages/artemis-accessibility-helper
./gradlew :app:testDebugUnitTest
```

The APK and `helper_manifest.json` must be shipped together. The normal Artemis
helper setup uses this manifest to detect an upgrade; a standalone direct client
returns an unsupported error until the compatible helper is installed/enabled.
Use this working copy (or a package built from it) for the Python runtime too.
Updating the APK alone does not expose the tool to a model running old code.

Validation covers model schemas, Pro/Flash lowering, one atomic MCP action,
no-replay transport, cancellation, Android stroke timing/continuation and release
failure. JVM tests simulate Android callbacks; they are not proof of an OEM's
screenshot or launcher behavior. This change does not switch Panoptes's deployed
Artemis runtime or install anything on a phone.

## Local validation result

- 189 targeted Python tests passed, including the shared model schemas, Pro/Flash
  lowering, MCP, driver cancellation and history rendering.
- 7 Robolectric tests passed, covering synchronized strokes, continuation,
  whole-plan rejection, cancellation/release, fencing and Android 7 compatibility.
- Helper 1.3.0 compiled; the APK/manifest bundle checks and Ruff checks passed.
- A wider MCP regression run had 262 passes, 1 skip and 1 unrelated failure:
  `test_mobile_inspect_trace_invalid_action` encounters a missing local
  `traces/data_engine.db` before action validation. Its handler is unchanged
  from the repository HEAD.
- No real phone actions or live model requests were made.
