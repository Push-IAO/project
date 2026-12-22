# Tomato Dispatch Mobile (Expo + NativeWind)

A 1-to-1 native mobile replica of the [Tomato Dispatch web console](https://push-iao.github.io/project/) built with **Expo SDK 58**, **React Native**, **TypeScript**, and **NativeWind v4** (Tailwind CSS for React Native).

Connected directly to the live Render backend (`https://tomato-backend-latest.onrender.com`).

## Features

- **Dispatch Tab**: Roasted basalt hero, nocturnal architectural Bangalore map (`react-native-svg`), order selector chips, pulsing active riders, live **Order Inspector** with streaming `fetch` SSE (+ automatic `3s` polling fallback), legal status transitions, inline **AI Order Support**, 6-step guide, cardamom forest proof band (`0/0/0`, `227 MB`, `20.95 MiB`), and parchment API contract table.
- **Orders Tab**: Dynamic item builder, dropoff coordinates, explicit `Idempotency-Key` generator & **Replay Key**, orders list, and copy-ready external webhook `curl` snippet (`expo-clipboard`).
- **Rider Tab**: Rider switcher, `5s` auto-ping loop, speed stepper, tactile **North / West / Ping / East / South** nudge pad, and **Dispatch Offers** inbox with live `30s` countdown bars and atomic **Accept / Decline**.
- **Ops Tab**: Admin surge cell probe (`GET /api/ops/surge`) and filterable delay classifications (`GET /api/support/delays`).
- **Docs Tab**: Searchable offline library bundling all 9 repository markdown docs (`sync-docs.mjs`) with horizontal tables, code copy buttons, and in-app relative doc links.
- **Android In-App Self-Update Flow** (modeled on [`GATE-PAPERS`](https://github.com/PUSHPAK-JAISWAL/GATE-PAPERS)):
  - Checks `https://api.github.com/repos/Push-IAO/project/releases/latest` on app launch, every 15 minutes, or via **Check Updates**.
  - Fires an Android local push notification (`expo-notifications`, channel `app-updates`) when a newer semantic version ships.
  - Displays an in-app **Update Available** modal with version comparison (`Current → New`) and release notes.
  - Streams the APK via custom native Kotlin module (`TomatoUpdaterModule.kt`, injected by `plugins/withInAppUpdater.js`) with live progress bar, overwriting the previous file in `updates/TomatoDispatch-android.apk`.
  - Verifies package name and signing certificates before launching Android's Package Installer via `FileProvider` (`REQUEST_INSTALL_PACKAGES`), with a `Save to Downloads` fallback if a signature mismatch is detected.

## Download & Install

Latest packages are published automatically by [`.github/workflows/release-mobile.yml`](../.github/workflows/release-mobile.yml) to **[GitHub Releases](https://github.com/Push-IAO/project/releases/latest)** (and linked directly from the website's **Download Mobile App** section):

| Platform | File | Notes |
| --- | --- | --- |
| Android | `TomatoDispatch-android.apk` | Ready to sideload. Future updates install in-app automatically. |
| iOS (Device) | `TomatoDispatch-ios-unsigned.ipa` | Unsigned archive — sideload with AltStore / Sideloadly or re-sign with an Apple Developer profile. |
| iOS (Simulator) | `TomatoDispatch-ios-simulator.app.zip` | Unzip and drag onto Xcode Simulator on macOS. |

### Optional Production Android Signing Secrets

By default CI uses the deterministic debug keystore so every build shares the same signing certificate and supports in-place updates out of the box. To sign with your own production keystore, add these GitHub repository secrets:

- `ANDROID_KEYSTORE_BASE64` — base64-encoded `.jks` / `.keystore`
- `ANDROID_KEYSTORE_PASSWORD`
- `ANDROID_KEY_ALIAS`
- `ANDROID_KEY_PASSWORD`

## Local Development

```powershell
cd mobile
npm install
npm run sync-docs
npm run typecheck
npm start
```

> Note: Native APK self-update installation requires a prebuilt/installed Android APK (not Expo Go). On Expo Go and iOS, tapping **Update Now / View Release** opens GitHub Releases cleanly.

### Verify Bundles

```powershell
npm run sync-docs
npm run typecheck
npm run export
```
