# E Board Defect Inspection

PCB defect detection on a **RealWear Navigator 520**, controlled from an Android phone or tablet running **Display Mode** (called "the Display" below).
The same app (one APK) runs on both devices; each device picks its role the first time it opens.

| Device | Mode | What it does |
|---|---|---|
| RealWear Navigator 520 | **RealWear mode** | Camera → YOLO11 NCNN model → boxes and a "DEFECT" banner on the RealWear screen. Voice: "Start detection", "Stop detection", "Focus". Keeps a model for Board A and Board B. |
| Display (phone / tablet) | **Display Mode** | Choose Board A / B, import models, START / STOP, focus, live view with HUD, saves defect photos to an inspection history, full-screen image viewer, settings. |

```
 RealWear 520 — RealWear mode                      Display (phone / tablet) — Display Mode
 ┌──────────────────────────────┐                 ┌──────────────────────────────┐
 │ Camera → AI model (NCNN)     │  video + boxes  │ Live view with HUD           │
 │ → boxes + banner on screen   │ ──────────────▶ │ Saves defect photos (history)│
 │ Voice: Start / Stop / Focus  │ ◀────────────── │ Board A/B, import model,     │
 │ Stores Board A + B models    │ start / stop /  │ START / STOP / Focus /       │
 └──────────────────────────────┘ model / settings│ Capture, Settings            │
        Wi-Fi or Display hotspot (USB + adb forward when testing at a desk), port 8765
```

The models are trained on the PC with the web training platform; the app only runs them.

**Contents**
1. [Install the tools on your PC](#1-install-the-tools-on-your-pc-one-time)
2. [Build the APK](#2-build-the-apk)
3. [Install on the RealWear 520](#3-install-on-the-realwear-520)
4. [Install on the Display (phone / tablet)](#4-install-on-the-display-phone--tablet)
5. [Connect the two devices](#5-connect-the-two-devices)
6. [Train and load the models (Board A and Board B)](#6-train-and-load-the-models-board-a-and-board-b)
7. [Using the app](#7-using-the-app)
8. [Settings](#8-settings)
9. [Testing at your desk (emulator + USB)](#9-testing-at-your-desk-emulator--usb)
10. [Applying an update pack](#10-applying-an-update-pack)
11. [Speed and accuracy](#11-speed-and-accuracy)
12. [Troubleshooting](#12-troubleshooting)
13. [How it works / project map](#13-how-it-works--project-map)

---

## 1. Install the tools on your PC (one time)

1. **Android Studio** — install the latest stable version from <https://developer.android.com/studio> with the default options. On first launch choose **Standard** setup.
2. **SDK packages** — Android Studio → **Tools → SDK Manager**:
   - *SDK Platforms*: tick **Android 16 (API 36)**.
   - *SDK Tools*: tick **NDK (Side by side)**, **CMake**, **Android SDK Platform-Tools**.
   - **Apply** and wait.
3. **ncnn for Android** (the inference library; not included because it is large)
   - Download the newest `ncnn-YYYYMMDD-android-vulkan.zip` from <https://github.com/Tencent/ncnn/releases>.
   - Unzip it **into** `EBoxDefectDetect\app\src\main\cpp\`, so this folder exists:
     `app\src\main\cpp\ncnn-YYYYMMDD-android-vulkan\arm64-v8a\`
   - Any release date works; the build finds the folder by itself.

## 2. Build the APK

1. Unzip the project to a short path, e.g. `C:\Users\<you>\Desktop\Ebox\EBoxDefectDetect`.
2. Android Studio → **File → Open** → the `EBoxDefectDetect` folder → **Trust Project**.
3. Wait for **Gradle sync** (first time 5–15 min). Accept any "install missing component" prompt.
4. **Build → Build App Bundle(s) / APK(s) → Build APK(s)** → **locate**:
   `app\build\outputs\apk\debug\app-debug.apk` — the same APK goes on both devices.

The project uses Android Gradle Plugin 9.4 / Gradle 9.6, Java 17, minSdk 26, targetSdk 36, 64-bit ARM (`arm64-v8a`) only.

Naming: the two roles are always called **RealWear** and **Display** (the phone or tablet). The source code uses the same words: packages `com.eboard.defect.realwear`, `com.eboard.defect.display` and `com.eboard.defect.common`; the app ID is `com.eboard.defect`. Only the project folder keeps its original name (`EBoxDefectDetect`). Everything people see is named **E Board Defect Inspection**.

## 3. Install on the RealWear 520

1. **Developer options** (voice): "MY SETTINGS" → "ADVANCED SETTINGS" → "ABOUT DEVICE" → "PAGE DOWN" until *Build number* → say **"BUILD NUMBER"** ~7 times → "NAVIGATE BACK" → "SYSTEM" → "DEVELOPER OPTIONS". Make sure **USB debugging** is on.
2. Connect the RealWear by USB-C; accept "Allow USB debugging" on the RealWear.
3. In Android Studio choose the RealWear in the device list → **Run ▶**.
   (Alternatives: drag the APK into RealWear Explorer, or `adb install -r app-debug.apk`.)
4. First launch: say **"REALWEAR MODE"**, then allow the camera.

## 4. Install on the Display (phone / tablet)

1. On the phone / tablet: **Settings → About phone (or About tablet) → tap Build number 7 times**, then **Developer options → USB debugging ON**.
2. Plug it in, choose it in Android Studio → **Run ▶** (or copy the APK over and open it).
3. First launch: tap **Display Mode**.

To change a device's role later: **Change mode** (RealWear button / ⋮ menu on the display).

## 5. Connect the two devices

Both devices must be on the **same network**. Company Wi-Fi often blocks device-to-device traffic, so the **Display's hotspot** is the reliable choice on site.

1. Turn on the Display's **Mobile hotspot**.
2. Put the RealWear on that hotspot with a Wi-Fi QR code: **RealWear Companion app** → *Set Up Wireless Network* → generate the code → on the RealWear say **"SCAN QR CODE"**
   (or create the code at `realwear.setupmyhmt.com/configure/index` and say "NAVIGATE HOME" → "MY PROGRAMS" → "CONFIGURATION").
3. Open the app on both devices. The **bottom-left of the RealWear screen** shows its address, e.g. `Waiting for display - IP 192.168.43.25:8765`.
4. Display → **Connect** → tap the RealWear in the list, or type **only the IP numbers** (e.g. `192.168.43.25`) → **Connect**.
   The dot turns **green**. Next time the display reconnects by itself.

If it fails, the Link panel says why — see [Troubleshooting](#12-troubleshooting).

## 6. Train and load the models (Board A and Board B)

Each board type has its **own model**. On the training platform:

1. Make **one dataset per board** (Board A images, Board B images). Use the **same class names in the same order** in both: `PCB Damage`, `Missing component`, `Surface Damage`.
2. Train each — recommended **Nano** size at image size **416** (see [Speed and accuracy](#11-speed-and-accuracy)).
3. **Models** page → export each to NCNN **at the same size you trained** → download the **Android package** zip (contains `model/detection.param`, `.bin`, `.txt`). The single-export `<name>_ncnn.zip` also works.
4. Rename the downloads straight away, e.g. `boardA_v1.zip`, `boardB_v1.zip` — the app uses the file name as the model name in the history.

On the display:

1. Copy both zips to the display.
2. Set the **Board** toggle to **Board A** → **Import** → pick `boardA_v1.zip`. Check the dialog:
   - **Class names** — one per line, in training order.
   - **Input size** — the size you exported at (e.g. `416`).
   - **Use GPU** — leave on (the app falls back by itself if the GPU misbehaves).
3. **Save**. If connected, the model goes to the RealWear straight away ("Model loaded").
4. Switch the toggle to **Board B** and import `boardB_v1.zip` the same way.

### Sub-categories (classifiers)

A board's model can come with **sub-category classifiers**, one per defect class, e.g. PCB Damage → diode / integrated circuit (pin) / resistor. Export the **Android package** from the Models page after training the classifiers: it holds `detection.*`, a `classify_<defect>.*` set per classifier and `models.json`. Import it exactly like a detection-only zip. The import dialog then lists the classifiers it found ("Also found sub-category classifiers: …"), and the main screen shows a **SUB-TYPE ▸** line.

During detection, every box of a class that has a classifier is cropped (expanded 5% per side) and classified on the RealWear. Boxes, the banner and the history show e.g. **PCB DAMAGE · RESISTOR 87%** (the % is the detection's confidence). Below 70% classifier confidence the sub-category shows as **unknown**. Classes without a classifier (e.g. Surface Damage) show just the class. Each classifier adds a little time per box.

The RealWear keeps both models, also after a restart. Switching the toggle later swaps the model in a second or two; a model is only re-sent when you import a new one. After retraining, select that board and import the new zip.

## 7. Using the app

**Display screen, top to bottom**

| Area | What it shows / does |
|---|---|
| Header | Logo, **History**, **⋮** (Settings, Change mode) |
| Link | Status dot (green connected, amber connecting, grey offline), RealWear name and address, or why a connection failed. **Connect / Disconnect** |
| Board + model | **Board A / Board B** toggle; readout of the model on the display and the one the RealWear runs; **Import**, **Send** |
| Live view | RealWear camera with HUD: corner brackets, scan line while detecting, `DETECTING · fps`, board + model, defect counter. Tap or ⤢ for full screen; Back to return |
| Telemetry | `● REC` with images saved and defect totals, or `○ STANDBY` |
| Controls | **START**, **STOP**, **Focus** (target icon), **Capture** (camera icon) |

**An inspection**

1. Pick the board → **START** (or say "Start detection" on the RealWear). An inspection record starts.
2. Frames with defects are saved automatically with their boxes drawn on — the same defect type at most once every 5 s (Settings). **Capture** saves the current frame on demand.
3. **STOP** ends the inspection. The board cannot be changed while one is running.
4. **History** → an inspection (board, model, time, totals) → grid of images → tap for full screen (pinch / double-tap to zoom, ‹ › to move, ✕ or Back to close). Long-press to delete.
5. **Clean pictures for re-labelling or reports**: every saved image is stored twice — **Detected** (boxes and labels drawn on) and **Original** (untouched). The full-screen viewer shows both side by side (stacked on a portrait screen). **Save original** copies the clean picture to the gallery; **Save all originals to gallery** on the inspection screen does the whole inspection at once. They go to **`DCIM/EBoard Defect/`** on the device (shown as the "EBoard Defect" album in the Photos / Gallery app, reachable from a PC over USB), named like `BoardA_boardA_v1_insp12_20261116-110402_PCB-Damage_original.jpg`. Images saved before this version have no original.

**On the RealWear**

- Voice / buttons: **Start detection**, **Stop detection**, **Focus**, **Change mode**.
- Top banner: `DEFECT: …` in red, `Scanning… no defects`, or the state.
- Bottom-left: display connection or IP, board, model, engine (GPU / GPU-SAFE / CPU), fps and **ms per detection**.
- Box colours: **PCB Damage = red**, **Missing component = amber**, **Surface Damage = cyan**.

**Where data is kept**: models on both devices (one per board); inspection history and photos only on the display, in the app's private storage — uninstalling the app deletes them.

## 8. Settings

Display **⋮ → Settings**. Changes are sent to the RealWear straight away.

| Setting | Meaning |
|---|---|
| Confidence threshold | Higher = fewer, surer detections. Lower = catches more, more false alarms. |
| Auto-save interval | Minimum seconds between two saved images of the same defect type. |
| Camera focus — Fixed distance | Off = autofocus. On = the lens is locked at the set distance (10–100 cm) and never hunts — best when boards are always held at about the same distance. Say **"Focus"** or tap the focus button to refocus on the centre in autofocus mode. |
| RealWear: show the analysed frame instead of the live camera | **Off (default, recommended)**: smooth live camera at full frame rate; between detections the boxes **follow your head movement**, and snap to the exact position with each new detection. On: the RealWear shows only the analysed frames with their boxes (the picture moves at detection speed). |
| Faster: detect only in the centre of the view | Off by default. On: the RealWear checks only the middle of the picture (60% of width and height, marked with a dashed frame with red corners) at a proportionally smaller input size (384 for a 640 model), so defects look the same size to the model — about 2× faster. Look straight at the area you inspect. |
| Use GPU on RealWear | On (recommended). When a model arrives (or the first time after an update), the RealWear runs a **speed test** of GPU, GPU-SAFE and CPU (a few seconds, once per model), rejects any engine that gives broken output and uses the fastest. The timings appear on the display as `SPEED ▸ …`. Off = CPU only. |

## 9. Testing at your desk (emulator + USB)

You can use an Android Studio **tablet emulator** as the display and the RealWear plugged in by **USB** — no Wi-Fi needed.

1. Open the app on the RealWear in **RealWear mode** (camera screen).
2. Android Studio → **Terminal**:
   ```
   cd $env:LOCALAPPDATA\Android\Sdk\platform-tools
   .\adb devices
   ```
   The RealWear is the line that does **not** start with `emulator` (e.g. `b36e438`).
3. Link the RealWear's port to the PC over USB:
   ```
   .\adb -s b36e438 forward tcp:8765 tcp:8765
   Test-NetConnection 127.0.0.1 -Port 8765      # should say TcpTestSucceeded : True
   ```
4. In the emulator: app → **Display Mode** → **Connect** → type **`10.0.2.2`** → **Connect**.
   (`10.0.2.2` always means "this PC" inside an emulator.)

Repeat step 3 after unplugging the cable or restarting.
Alternative over Wi-Fi: type the RealWear's own IP from its screen — the PC must be on the same Wi-Fi and the network must allow device-to-device traffic. Automatic discovery does not work from an emulator.

## 10. Applying an update pack

Updates come as a zip with only the changed files.

1. Extract it **into your existing `EBoxDefectDetect` folder** and choose **Replace** for all files. Your `ncnn` folder and anything else is left as it is.
2. In Android Studio press **Run ▶** once with the RealWear selected and once with the Display (phone / tablet) selected, so both run the same version.

Imported models and inspection history are kept when you reinstall over the old app.

## 11. Speed and accuracy

Detection speed is decided mostly by the **model size** and **input size**. Measured with ncnn (desktop CPU; the RealWear is slower, the ratios are the same):

| Model size | Input size | Time per detection | Speed |
|---|---|---|---|
| Small | 640 | 218 ms | 1× |
| Nano | 640 | 105 ms | 2× |
| Nano | 480 | 63 ms | 3.5× |
| **Nano** | **416** | **50 ms** | **4.3×** — recommended |
| Nano | 320 | 37 ms | 6× — only if defects are large in the picture |

- Train, export and import at the **same** input size.
- The RealWear automatically uses a **rectangular input** that matches the 4:3 camera picture (e.g. 640×480 instead of 640×640): about 25% less work, same detail. Models that only accept a square input fall back to square automatically.
- On the CPU, turn on **centre-area mode** (Settings) for about 2× more speed without retraining.
- Keep **Use GPU** on: the RealWear tests GPU / GPU-SAFE / CPU per model and uses the fastest (see `SPEED ▸` on the display). Check the `ms` figure at the bottom-left of the RealWear screen.
- **Importing a zip does not change its speed** — speed is fixed when the model is trained and exported. To make it faster, retrain smaller (table above).
- For accuracy: train on photos taken **with the RealWear camera**, at the real distance and lighting; include defect-free boards; label consistently. Retrain with images where it was wrong.

## 12. Troubleshooting

**Building**

| Problem | Fix |
|---|---|
| "requires a newer version of Android Studio" | Help → Check for Updates. |
| **ncnn not found** | The unzipped `ncnn-…-android-vulkan` folder must be directly inside `app\src\main\cpp\` (Part 1). |
| **NDK not installed / not configured** | SDK Manager → SDK Tools → tick *Show Package Details* → install the NDK version the error names. |
| **undefined symbol / undefined reference** when linking | ncnn was built with a newer NDK: install the newest NDK and add `ndkVersion = "<version>"` inside `android { }` in `app/build.gradle.kts`. |

**Connecting** — the Link panel says what went wrong

| Link panel says | Meaning | Fix |
|---|---|---|
| Bad address "…" | Not a valid address | Type only numbers and dots, e.g. `192.168.43.25` (or `10.0.2.2` from an emulator) |
| nothing is listening there | Reached the device, nothing answered | RealWear app open on its camera screen in RealWear mode? When testing by USB: redo `adb forward` |
| no answer | The address leads nowhere | Wrong IP, or the Wi-Fi blocks device-to-device traffic → use the Display hotspot |
| network unreachable | Not on the same network | Put both devices on the same Wi-Fi / hotspot |
| RealWear not in the Connect list | Discovery blocked (or emulator) | Type the IP from the bottom-left of the RealWear screen |

**Detecting**

| Problem | Fix |
|---|---|
| Boxes everywhere, all 100% | GPU giving broken output — the app now falls back by itself (GPU-SAFE, then CPU). If it persists with the CPU, the export is the problem: check the `.param` / `.bin` come from the same export. |
| "output … does not match input size" | Wrong input size in the import dialog — re-import with the size you exported at. |
| Boxes trail behind or linger after looking away | Boxes follow head movement and are hidden during fast turns, when tracking is lost and after 0.4–1.2 s. If they still lag, detection is too slow: check the `ms` figure on the RealWear, keep **Use GPU** on, retrain with **Nano at 416** (Part 11). |
| RealWear picture moves slowly / jerky | Settings → *RealWear: show the analysed frame* must be **off**. |
| Slow detection | Nano at 416, GPU on. Watch the `ms` figure. |
| Picture blurry / focus hunting | Say **"Focus"**, or Settings → Camera focus → **Fixed distance** at your working distance. |
| No camera image on the RealWear | Settings → Apps → E Board Defect Inspection → Permissions → Camera. |
| Wrong mode on first launch | **Change mode** (RealWear button / display ⋮ menu). |

Detailed logs: Android Studio → **Logcat**, filter `EBoardNative`, `RealWearActivity` or `DisplaySession`.

## 13. How it works / project map

- **Real-time display** on the RealWear: while detecting, the RealWear shows the analysis camera frames themselves at full frame rate (copied into reusable screen buffers), not the separate preview stream — so the picture, the boxes and the movement tracking all come from the same pixels and the boxes sit exactly on the defect. When detection is stopped, the normal camera preview is shown. Every frame (~30 fps) the RealWear measures how far the picture moved (row/column brightness profiles, about 1 ms) and shifts the latest boxes by that amount; each new detection then snaps them to the exact position. Detection runs on its own thread, so it never holds up the camera. Boxes stay until the next detection result replaces them (no time limit). A box that the next result misses **once** is kept for one more round (moved with the head), so defects near the confidence threshold don't blink; two misses in a row remove it. Boxes are hidden instead of left behind when tracking is lost (motion blur, blank view) or the head turns fast (over ~5% of the picture per frame); the next detection brings them back.
- **Detection** runs on the RealWear: each frame given to the detector (960×720) is letterboxed to the model size (pad 114, RGB / 255), run through the YOLO11 NCNN model, decoded (DFL, strides 8/16/32) and filtered with per-class NMS. Output that is clearly broken (most positions flagged, or invalid numbers) is rejected and triggers the GPU → GPU-SAFE → CPU fallback.
- **Link**: the RealWear runs a WebSocket server on port **8765** and announces itself on the network (`_eboxdetect._tcp`). The display sends commands, settings and models; the RealWear sends status, JPEG frames and boxes. Frames are only sent when the display has received the previous one, so slow Wi-Fi never piles up.
- **Fixed-size models**: some exports (the platform's Android package) bake the picture size into the model (Reshape layers with fixed numbers, e.g. `0=169` = 13×13 at 416). The app detects this when loading and runs such a model only at exactly its export size, square. Other sizes would make ncnn read past its buffers. Rectangular input and the smaller centre-area size are only used for models that accept them; centre-area mode still works with a fixed-size model but is then not faster.
- **Sub-categories**: after detection, each box whose class has a classifier is cropped (box + 5% per side, clipped to the picture), its centred square is resized to the classifier size (256), RGB / 255, and run on the CPU. The top class is used if its probability is at least 0.70, otherwise "unknown". Classifiers are stored next to the detection model as `cls_<class number>.param / .bin` on both devices and sent together with it.
- **History**: an SQLite database on the display (inspections + findings) and JPEG images with the boxes drawn on.

| File (under `app/src/main/`) | What it is |
|---|---|
| `cpp/yolo_core.h` | YOLO11 pre-processing, decoding, NMS, broken-output check |
| `cpp/cls_core.h` | Sub-category classifier: crop, resize, run, probabilities |
| `cpp/native-lib.cpp` | Java ↔ C++ bridge, GPU / GPU-SAFE / CPU set-up, classifier slots |
| `cpp/CMakeLists.txt` | Finds the ncnn folder and builds the native library |
| `java/.../LauncherActivity.java` | First screen: RealWear mode / Display Mode |
| `java/.../common/Protocol.java` | Messages between display and RealWear |
| `java/.../common/Boards.java` | Board A / Board B (add a board here) |
| `java/.../common/BoxPainter.java` | HUD box style and colours per class |
| `java/.../common/Prefs.java` | Saved settings |
| `java/.../realwear/RealWearActivity.java` | RealWear camera, detection thread, live / synced view, focus, voice buttons, fallback |
| `java/.../realwear/MotionTracker.java` | Measures head movement between frames so boxes follow it |
| `java/.../realwear/OverlayView.java` | Draws the boxes on the RealWear, shifted with the head movement |
| `java/.../realwear/RealWearServer.java` | WebSocket server on the RealWear |
| `java/.../realwear/RealWearModelStore.java` | Board A / B models stored on the RealWear |
| `java/.../display/DisplayActivity.java` | Main display screen |
| `java/.../display/DisplaySession.java` | Connection to the RealWear, board / model syncing |
| `java/.../display/LiveView.java` | Live view with HUD |
| `java/.../display/DisplayModelStore.java` | Reads the model zip |
| `java/.../display/InspectionRecorder.java` | Decides when images are saved |
| `java/.../display/InspectionDb.java` | History database |
| `java/.../display/HistoryActivity.java`, `InspectionActivity.java`, `ImageViewerActivity.java` | History screens and full-screen viewer |
| `res/values/colors.xml` | All colours (red accent, dark theme) |
| `res/values/strings.xml` | All on-screen text |
| `res/drawable/ic_launcher_*.xml`, `ic_logo.xml` | Red logo / app icon |
| `res/font/` | Orbitron and JetBrains Mono (SIL Open Font License — see `FONTS_LICENSE_OFL.txt`) |
