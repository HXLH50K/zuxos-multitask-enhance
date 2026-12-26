# AGENTS.md

Project conventions for **ZUXOS Multitask Enhance** (`com.hxlh50k.zuxosmultitaskenhance`), an LSPosed (`libxposed` API 102) module targeting `com.zui.launcher` on Lenovo ZUXOS tablets.

## Versioning

- **Always bump version after completing changes**: Increment `versionCode` and `versionName` in `app/build.gradle.kts` before building/installing the final release APK and committing.

## Build & Device Testing

- Build signed Release APK:
  ```powershell
  .\gradlew.bat assembleRelease
  ```
  Signing config is read from `SIGNING_CONFIG_PATH` or `%USERPROFILE%\OneDrive\keys\zuxos-multitask-enhance\signing.properties`.
- Install signed Release APK directly over existing install and reload hooks without reboot:
  ```powershell
  adb install -r app\build\outputs\apk\release\app-release.apk
  adb shell am force-stop com.zui.launcher
  ```
- Check hook logs:
  ```powershell
  adb logcat -d -s ZuxosMultitaskEnhance:*
  ```

## Key Source Files

- `app/src/main/java/com/hxlh50k/zuxosmultitaskenhance/FallbackRecentsFixHook.kt` — Fixes 3rd-party launcher Fallback Recents single-row overlap & mode sync.
- `app/src/main/java/com/hxlh50k/zuxosmultitaskenhance/StackedRecentsHook.kt` — HyperOS-style stacked recents hooks, launch animation alignment, dismiss reflow, and flicker guards.
- `app/src/main/java/com/hxlh50k/zuxosmultitaskenhance/MiuiStackLayout.kt` — Deck curve, depth scaling, dimming, and alpha math.
- `app/src/main/java/com/hxlh50k/zuxosmultitaskenhance/OverviewModeStore.kt` — `Settings.System` (`user_overview_show_as_grid`) 3-mode persistence (`0` = single-row, `1` = 2-row grid, `2` = stacked).
