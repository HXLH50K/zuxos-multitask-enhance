# ZUXOS Multitask Enhance

[English](#english) | [中文](#中文)

---

## English

An LSPosed module (`libxposed` API 102) targeting `com.zui.launcher` on Lenovo ZUXOS tablets.

### Verified Version

- Tested and verified on **ZUXOS `2.5.10.038_ST`** (Android 17 / API 37, Lenovo TB322FC).
- Compatibility with other ZUXOS builds or devices is not guaranteed and may vary if `com.zui.launcher` internals change.

### Features

1. **Fix single-row Recents overlap on 3rd-party launchers**:
   - In ZUXOS Fallback Recents (`RecentsActivity` / `FallbackRecentsView`), `RecentsState.displayOverviewTasksAsGrid()` omitted the `!deviceProfile.overviewShowHorizontal` check, causing `showAsGrid()` and `showAsHorizontal()` to be `true` simultaneously (zero vertical row gap with 2-row column coordinates, overlapping pairs of app cards).
   - Fixes `RecentsState.displayOverviewTasksAsGrid()`, `FallbackRecentsView`, `FallbackRecentsStateController`, and `RecentsActivity` mode synchronization.
2. **HyperOS / iOS-style Stacked Recents mode**:
   - Extends the top-right Recents layout button to cycle through **2-Row Grid → 1-Row Horizontal → Stacked**.
   - Preserves native `PagedView` scrolling/fling/snap physics with reversed child drawing order, locked per-card Z-order, depth-based scaling/dimming, rounded card shadows, header strip clipping, and smooth depth-space dismiss reflow.
   - Persists layout selection in ZUXOS's native `Settings.System` key `user_overview_show_as_grid` (`0` = single-row, `1` = 2-row grid, `2` = stacked).

### Install & Build

1. Build: configure signing via `SIGNING_CONFIG_PATH` (or `%USERPROFILE%\OneDrive\keys\zuxos-multitask-enhance\signing.properties`) and run `.\gradlew.bat assembleRelease`.
2. Install `app/build/outputs/apk/release/app-release.apk`.
3. Enable **ZUXOS Multitask Enhance** in LSPosed Manager (scope `com.zui.launcher` is declared via `staticScope=true`).
4. Force-stop `com.zui.launcher` (no reboot required).

### Credits & References

- [mexusbg/HyperGestures](https://github.com/mexusbg/HyperGestures) — referenced `HgStackLayout` (MiuiHome `TaskStackViewsAlgorithmStack` deck layout curves, ease-out dim curve, reversed child drawing order, and header clip concept).
- [SoxiaLiSA/StackSwipe](https://github.com/SoxiaLiSA/StackSwipe) — iOS App Switcher stacking geometry and visual hierarchy reference.
- [C70246247/AOSPStackingRecent](https://github.com/C70246247/AOSPStackingRecent) & [evolutec/launcher3RecentsMod](https://github.com/evolutec/launcher3RecentsMod) — AOSP Launcher3 / Android 17 `RecentsView` Xposed hook patterns.

---

## 中文

面向联想 ZUXOS 平板系统桌面（`com.zui.launcher`）的 LSPosed 模块（`libxposed` API 102）。

### 已验证版本

- 仅在当前版本 **ZUXOS `2.5.10.038_ST`**（Android 17 / API 37，Lenovo TB322FC）上实机测试并确认有效。
- 其他 ZUXOS 版本或机型未测试，若后续系统更改 `com.zui.launcher` 内部实现可能需要适配。

### 功能说明

1. **修复第三方启动器下单行平铺卡片重叠 Bug**：
   - 使用第三方启动器时，系统多任务走 `RecentsActivity` / `FallbackRecentsView`。ZUXOS 在 `RecentsState.displayOverviewTasksAsGrid()` 中漏掉了 `!deviceProfile.overviewShowHorizontal` 判断，导致选择“单行平铺”时 `showAsGrid()` 与 `showAsHorizontal()` 同时为 `true`（行距归零但仍按双行排布，两个应用直接重叠）。
   - 修复 `RecentsState.displayOverviewTasksAsGrid()` 及 `FallbackRecentsView`、`FallbackRecentsStateController`、`RecentsActivity` 的模式与状态同步。
2. **新增类 HyperOS / iOS 多任务堆叠样式**：
   - 将多任务界面右上角切换按钮扩展为三态循环：**双行平铺 → 单行平铺 → 堆叠样式**。
   - 保留原生 `PagedView` 滚动与惯性吸附手感，结合倒序绘制、全程锁定卡片 Z 轴层级、基于深度的缩放/压暗/投影、标题栏防重叠裁切，以及基于深度空间的平滑删卡补位动画。
   - 直接复用系统原生 `Settings.System` 键值 `user_overview_show_as_grid` 持久化（`0` = 单行平铺，`1` = 双行平铺，`2` = 堆叠样式）。

### 构建与安装

1. 构建：配置 `SIGNING_CONFIG_PATH`（或 `%USERPROFILE%\OneDrive\keys\zuxos-multitask-enhance\signing.properties`），执行 `.\gradlew.bat assembleRelease`。
2. 安装 `app/build/outputs/apk/release/app-release.apk`。
3. 在 LSPosed 管理器中启用 **ZUXOS Multitask Enhance**（已通过 `staticScope=true` 声明作用域 `com.zui.launcher`）。
4. 强行停止 `com.zui.launcher` 即可生效（无需重启设备）。

### 参考代码来源

- [mexusbg/HyperGestures](https://github.com/mexusbg/HyperGestures)：参考其 `HgStackLayout` 对小米桌面 `TaskStackViewsAlgorithmStack` 的堆叠曲线、压暗曲线、倒序绘制与标题条带裁剪设计思路。
- [SoxiaLiSA/StackSwipe](https://github.com/SoxiaLiSA/StackSwipe)：参考其 iOS 多任务堆叠视觉与非对称层级排布思路。
- [C70246247/AOSPStackingRecent](https://github.com/C70246247/AOSPStackingRecent) 与 [evolutec/launcher3RecentsMod](https://github.com/evolutec/launcher3RecentsMod)：参考其 Android 16/17 AOSP Launcher3 `RecentsView` Xposed Hook 实现方式。

