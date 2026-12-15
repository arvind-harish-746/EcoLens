# EcoLens AR Android App

Native Kotlin + Jetpack Compose + CameraX Android application that streams compressed camera frames over a local Wi-Fi hotspot to the EcoLens Rust backend (`backend-rs`) and renders non-disruptive floating AR disposal popups over detected objects.

## Build APK

```bash
cd android
./gradlew testDebugUnitTest assembleDebug
```

The debug APK is generated at:
`android/app/build/outputs/apk/debug/app-debug.apk`

## Install on Phone

With USB debugging enabled:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or copy `app-debug.apk` directly to your phone and install it.

## Hotspot Usage

1. Turn on your phone's Wi-Fi hotspot and connect your laptop to it.
2. Start the Rust backend on your laptop:
   ```bash
   cd backend-rs
   cargo run --release
   ```
3. Find your laptop's hotspot IP (`hostname -I`) and ensure TCP port `5001` is allowed by your firewall (`sudo ufw allow 5001/tcp` if using `ufw`).
4. Open **EcoLens AR** on your phone, tap the top status bar, enter `<laptop-ip>:5001`, tap **Test /health**, and **Save**.
