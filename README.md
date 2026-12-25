# ZUXOS Multitask Fix

LSPosed module (libxposed API 102) for Lenovo ZUXOS tablets (`com.zui.launcher`).

## Features

1. **Fix single-row Recents overlap on 3rd-party launchers**:
   - Fixes `RecentsState.displayOverviewTasksAsGrid()` ignoring `DeviceProfile.overviewShowHorizontal` in Fallback Recents, which caused single-row mode to run with 2-row grid layout (`showAsGrid() == true` + `mTopBottomRowHeightDiff == 0`).
   - Syncs `FallbackRecentsStateController` mode toggle visibility/gesture translation and `RecentsActivity` persisted layout state.
2. **HyperOS / iOS-style Stacked Recents mode**:
   - Extends the top-right Recents layout toggle button to cycle through **2-Row Grid → 1-Row Horizontal → Stacked**.
   - Built on top of `RecentsView`'s native `PagedView` scrolling with reversed child drawing order, depth-based scaling/dimming, rounded card shadows, and exact header clipping.
   - Persists the selected layout in ZUXOS's native `Settings.System` key `user_overview_show_as_grid` (`0` = single-row, `1` = 2-row grid, `2` = stacked).

## Usage

1. Build signed release APK:
   - Place signing config at `%USERPROFILE%\OneDrive\keys\zuxos-multitask-fix\signing.properties` (or pass `SIGNING_CONFIG_PATH`).
   - Run `.\gradlew.bat assembleRelease`.
2. Install `app/build/outputs/apk/release/app-release.apk`.
3. Enable **ZUXOS Multitask Fix** in LSPosed Manager (scope: `com.zui.launcher`, pre-declared via `staticScope=true`).
4. Force-stop `com.zui.launcher` (no reboot required).
