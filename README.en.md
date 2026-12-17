# Smart Wheel XP

[简体中文](README.md) · **English**　｜　[Download signed APK 1.2.1](https://github.com/duanmuyueci-source/SmartWheel-XP/releases/download/v1.2.1/SmartWheel-XP-1.2.1.apk) · [Releases](https://github.com/duanmuyueci-source/SmartWheel-XP/releases)

Swipe up-right from the bottom-left corner or up-left from the bottom-right. Both gestures work in portrait and landscape. The two sides share favorites and preferences, and only one wheel can appear at a time. Keep your finger down, drag to an icon, then release to open the app. From the home screen, apps launch normally. Inside another app or game, the wheel requests an HONOR floating window so you can keep your current screen in view.

![Gesture guide showing a corner swipe, dragging to an icon and opening a floating window](docs/gesture.svg)

> **This release targets one HONOR WIN firmware build.** Version 1.2.1 checks the device model, Android version, incremental build and SystemUI version. The APK may install on other builds, but the global gesture will stay off.

| Component | Requirement |
| --- | --- |
| Device | HONOR WIN · `AAP-AN00` |
| System | Android 17 (API 37) · `11DLDLD110SP5C00E110` |
| SystemUI | `com.android.systemui` · version code `1700000001` |
| Framework | LSPosed with modern Xposed API 102 support |

## Getting started

1. Install the APK above. It includes both the settings app and the module. In LSPosed, enable **智能轮盘 XP**, select **System UI only** (系统用户界面), then manually restart SystemUI once to load the module.
2. Open the app and select **常用应用** (Favorites). Add apps and long-press a favorite to reorder it. You can raise the limit to 20 in preferences.
3. Tap **首次启用 · 校准拖选** (First-time calibration). Tap the center of the blue button three times and long-press once. From the same point, swipe left, up, then diagonally up-left, about 3 cm each. Lift your finger after each swipe. Confirm when prompted. The wheel stays hidden during calibration.
4. Look for **系统界面已连接 · 1.2.1 斜滑已开启** (SystemUI connected, gesture enabled). Open **轮盘偏好** (Preferences) to adjust portrait and landscape radii, opacity, gesture settings and haptics.

## Where to lift your finger

| Position | Result |
| --- | --- |
| On an icon | Open the selected app |
| In an empty part of the sector | Keep the wheel open. Tap an icon or swipe along the arc to browse |
| Outside the sector | Dismiss the wheel |

The hidden wheel leaves no persistent touch overlay. Once it recognizes a swipe, the module asks the system to cancel the foreground touch. It cannot undo actions that already fired on finger-down. Exclude apps with conflicting gestures under **按应用禁用** (Disable per app).

**No floating window?** Check **系统接入 → 最近一次小窗** (System integration → Last floating window). Version 1.2.1 uses the target app’s launcher entry for both cold starts and existing background tasks. If the request fails, the module never retries in full screen. The system controls the final window mode.

## Restart SystemUI only

On the home page, go to **系统接入 → 重启系统界面** (System integration → Restart SystemUI) and confirm. The status bar, notification shade and navigation bar may disappear briefly. The app reports success only after a new process instance responds.

- **First install or upgrade from 1.2.0 or earlier**　Restart SystemUI manually once. Older versions lack the receiver that handles the button. Once loaded, the module needs no separate root grant for the settings app.
- **Scope**　After signature permission and identity checks, only the main `com.android.systemui` process can exit itself. Android handles relaunch. The module does not reboot the device, force-stop packages or terminate groups of processes.
- **Safeguards**　The module rejects requests while locked, during the first 30 seconds of process uptime, and for stale or duplicate requests. The app waits up to 20 seconds for reconnection and never retries the restart automatically.

## Updates, removal and privacy

- **Update**　Install a release signed with the same key over the existing app and reload SystemUI. Favorites and valid calibration data carry over. Recheck compatibility after a firmware update.
- **Disable**　Tap **立即停用全局斜滑** (Disable global swipe). If settings are unavailable, disable the module in LSPosed and reload SystemUI before uninstalling.
- **Data**　Favorites, exclusions, preferences and calibration results stay on the device. The module processes gestures and foreground task information in SystemUI. Only the latest window result is kept in that process’s memory. The APK declares no internet permission.

## Build and verify

Use JDK 17 or 21, Android SDK 35 and the included Gradle Wrapper. Point `ANDROID_HOME` to the SDK or set `sdk.dir` in a local `local.properties` file.

```sh
./gradlew assembleRelease testReleaseUnitTest lintRelease
```

On Windows, run `.\tools\build.ps1` in PowerShell. The public source excludes signing keys and produces `app/build/outputs/apk/release/app-release-unsigned.apk` by default. A package signed with a different key cannot update the installed release in place.

All 28 unit tests passed for 1.2.1. Emulator tests covered both corners in portrait and landscape, drag selection, floating windows with Calendar, cancellation and the missing-module guard. SystemUI restart and reconnection have yet to be tested on HONOR hardware. The app UI is in Simplified Chinese.

**Signed APK SHA-256**

```text
1fd8b256f7baa451ebbb413cc9c7ba3b35cba794d7ef54d3ef1c2ae684249edd
```
