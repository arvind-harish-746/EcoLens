# EcoLens AR iOS App

Native Swift + SwiftUI + AVFoundation iOS application that streams compressed camera frames over Personal Hotspot / Wi-Fi to the EcoLens Rust backend (`backend-rs`) and renders non-disruptive floating AR disposal popups over detected items.

> **Note:** Compiling and signing an iOS `.ipa` requires **macOS + Xcode** (it cannot be compiled directly on Linux). The GitHub Actions workflow [ios-ipa.yml](file:///home/ashoka/Documents/arvr-project/EcoLens/.github/workflows/ios-ipa.yml) builds `EcoLens-unsigned.ipa` automatically on a `macos-latest` runner.

## Option A: Download `.ipa` from GitHub Actions

1. Open your repository on GitHub → **Actions** → **Build iOS Unsigned IPA**.
2. Open the latest successful workflow run and download the **`EcoLens-unsigned-ipa`** artifact.
3. Unzip it to get `EcoLens-unsigned.ipa`, then sideload onto your iPhone using **Sideloadly** or **AltStore** (or resign with your Apple ID in Xcode).

## Option B: Build Locally on a Mac with Xcode

```bash
brew install xcodegen
cd ios
xcodegen generate
open EcoLens.xcodeproj
```

Select your Apple Developer team under **Signing & Capabilities** and run on your iPhone.

## Hotspot Usage (iPhone)

1. Turn on **Personal Hotspot** on your iPhone and connect your laptop to it.
2. Start the Rust backend on your laptop:
   ```bash
   cd backend-rs
   cargo run --release
   ```
3. Find your laptop's hotspot IP (`hostname -I`, typically `172.20.10.x` on an iPhone hotspot) and allow port `5001` through your firewall (`sudo ufw allow 5001/tcp`).
4. Open **EcoLens AR** on your iPhone, grant **Camera** and **Local Network** permissions, tap the top status bar, enter `<laptop-ip>:5001`, tap **Test /health**, and **Save**.
