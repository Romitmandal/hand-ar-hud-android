# Hand AR HUD (`hand-ar-hud-android`)

Lightweight, real-time Android Hand-Tracking AR HUD & Gesture Control app built with **Kotlin**, **CameraX**, and **MediaPipe Tasks Vision** (`HandLandmarker` in `LIVE_STREAM` mode).

## Features

- **Low-latency front-camera tracking:** CameraX `STRATEGY_KEEP_ONLY_LATEST` + `OUTPUT_IMAGE_FORMAT_RGBA_8888` feeding MediaPipe `HandLandmarker` (`numHands = 1`).
- **Sci-fi AR HUD overlay:** Allocation-free `Canvas` overlay drawing a glowing cyan 21-landmark skeleton, pinch gauge, rotating dual-arc palm reticle scaled to hand size, action pulse feedback, and live FPS / inference telemetry.
- **Modular gesture engine (`GestureDetector.kt`):** Pure-Kotlin, UI-independent rule-based engine with a `GestureClassifier` interface ready for future custom pose-recorder / k-NN / TFLite models.
- **Built-in gestures (750 ms per-action cooldown):**
  - **Open Palm (5 fingers):** `READY` active HUD glow
  - **Pinch (thumb tip + index tip < 0.05):** Play / Pause media
  - **Move Hand Up:** Volume Up (`STREAM_MUSIC` with UI)
  - **Move Hand Down:** Volume Down (`STREAM_MUSIC` with UI)
  - **Victory / Peace Sign:** Launch selected app (default: YouTube, fallback: Chrome)
  - **Fist:** Toggle Gesture Lock / Pause commands
- **Size optimized:** Restricted to `arm64-v8a` native ABI so the APK stays compact (~35–55 MB).

## Architecture

| File | Responsibility |
| --- | --- |
| `MainActivity.kt` | Runtime `CAMERA` permission flow, CameraX preview/analyzer setup, dark sci-fi top controls (status badge, gesture toggle, app selector), safe lifecycle cleanup |
| `HandLandmarkerHelper.kt` | MediaPipe `HandLandmarker` wrapper, safe stride-aware RGBA bitmap conversion, rotation, front-camera mirroring, async `LIVE_STREAM` inference |
| `GestureDetector.kt` | Orientation-aware finger extension detection, dynamic vertical palm motion tracking, per-action cooldown, pluggable `GestureClassifier` interface |
| `ActionController.kt` | Volume control, `KEYCODE_MEDIA_PLAY_PAUSE` media dispatch, and app launcher with graceful Chrome fallback |
| `HudOverlayView.kt` | Custom allocation-free `Canvas` AR HUD matching CameraX `FILL_CENTER` projection with natural front-camera X mirroring |

## Build & Model Setup

The float16 MediaPipe model (`hand_landmarker.task`) is excluded from Git and fetched automatically during GitHub Actions CI.

### Local Build

```bash
./gradlew :app:downloadHandLandmarkerModel
./gradlew assembleDebug
```

The build fails fast via `verifyHandLandmarkerModel` if `app/src/main/assets/hand_landmarker.task` is missing or invalid.

Model source:
`https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task`

### GitHub Actions CI

- Workflow: `.github/workflows/android-build.yml`
- Triggers: push to `main` and manual `workflow_dispatch`
- Output: `hand-ar-hud-debug-apk` artifact (`app-debug.apk`)
- Consistent debug signing:
  - Uses `secrets.DEBUG_KEYSTORE_BASE64` if configured.
  - Otherwise generates and persists `~/.android/debug.keystore` via `actions/cache@v4` so rebuilds upgrade cleanly in-place without signature conflicts.
