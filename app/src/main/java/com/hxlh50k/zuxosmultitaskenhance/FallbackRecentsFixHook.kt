package com.hxlh50k.zuxosmultitaskenhance

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.util.FloatProperty
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import com.hxlh50k.zuxosmultitaskenhance.HookUtils.findClass
import com.hxlh50k.zuxosmultitaskenhance.HookUtils.findField
import com.hxlh50k.zuxosmultitaskenhance.HookUtils.findMethod
import com.hxlh50k.zuxosmultitaskenhance.HookUtils.intercept
import io.github.libxposed.api.XposedInterface

/**
 * Fixes ZUXOS 2.5 Fallback Recents bugs when a 3rd-party launcher is set as default:
 * 1. RecentsState.displayOverviewTasksAsGrid() forgot `!deviceProfile.overviewShowHorizontal`,
 *    making showAsGrid() and showAsHorizontal() both true at once (0 row gap + 2-row column layout -> overlapping apps).
 * 2. FallbackRecentsStateController.setProperties() omitted modeOptionsView visibility alpha and
 *    GESTURE_END_TRANSLATE_PROGRESS reset for horizontal mode.
 * 3. RecentsActivity never refreshed overview mode on resume / creation when toggled elsewhere.
 */
internal object FallbackRecentsFixHook {
    fun install(framework: XposedInterface, classLoader: ClassLoader) {
        val deviceProfileClass = findClass("com.android.launcher3.DeviceProfile", classLoader)
        val recentsStateClass = findClass("com.android.quickstep.fallback.RecentsState", classLoader)
        val fallbackRecentsViewClass = findClass("com.android.quickstep.fallback.FallbackRecentsView", classLoader)
        val fallbackControllerClass = findClass("com.android.quickstep.fallback.FallbackRecentsStateController", classLoader)
        val recentsActivityClass = findClass("com.android.quickstep.RecentsActivity", classLoader)
        val recentsViewClass = findClass("com.android.quickstep.views.RecentsView", classLoader)
        val clearAllButtonClass = findClass("com.android.quickstep.views.ClearAllButton", classLoader)
        val stateAnimConfigClass = findClass("com.android.launcher3.states.StateAnimationConfig", classLoader)
        val propertySetterClass = findClass("com.android.launcher3.anim.PropertySetter", classLoader)

        val overviewShowHorizontalField = findField(deviceProfileClass, "overviewShowHorizontal")
        val updateOverviewModeMethod = findMethod(deviceProfileClass, "updateOverviewMode", Context::class.java)

        // 1. Core overlap fix: mirror OverviewState.displayOverviewTasksAsGrid() by respecting overviewShowHorizontal.
        HookUtils.install("RecentsState.displayOverviewTasksAsGrid") {
            val method = findMethod(recentsStateClass, "displayOverviewTasksAsGrid", deviceProfileClass)
            framework.intercept(method) { chain ->
                val result = chain.proceed() as? Boolean ?: false
                if (!result) return@intercept false
                val dp = chain.getArg(0) ?: return@intercept true
                val horizontal = overviewShowHorizontalField.getBoolean(dp)
                !horizontal
            }
        }

        // 2. Ensure FallbackRecentsView never retains a stale mOverviewGridEnabled=true flag in horizontal/stacked mode.
        HookUtils.install("FallbackRecentsView.onStateTransitionStart") {
            val onStart = findMethod(fallbackRecentsViewClass, "onStateTransitionStart", recentsStateClass)
            val setGridEnabled = findMethod(recentsViewClass, "setOverviewGridEnabled", Boolean::class.javaPrimitiveType!!)
            val mContainerField = findField(recentsViewClass, "mContainer")
            val getDeviceProfileMethod = findMethod(
                findClass("com.android.launcher3.views.ActivityContext", classLoader),
                "getDeviceProfile"
            )
            framework.intercept(onStart) { chain ->
                val recentsView = chain.thisObject
                val result = chain.proceed()
                if (recentsView != null) {
                    val container = mContainerField.get(recentsView)
                    val dp = container?.let { getDeviceProfileMethod.invoke(it) }
                    if (dp != null && overviewShowHorizontalField.getBoolean(dp)) {
                        setGridEnabled.invoke(recentsView, false)
                    }
                }
                result
            }
        }

        // 3. Mirror RecentsViewStateController: drive mModeOptionsView alpha and GESTURE_END_TRANSLATE_PROGRESS.
        HookUtils.install("FallbackRecentsStateController.setProperties") {
            val setProperties = findMethod(
                fallbackControllerClass,
                "setProperties",
                recentsStateClass,
                stateAnimConfigClass,
                propertySetterClass
            )
            val mRecentsViewField = findField(fallbackControllerClass, "mRecentsView")
            val mContainerField = findField(fallbackControllerClass, "mRecentsViewContainer")
            val getDeviceProfileMethod = findMethod(
                findClass("com.android.launcher3.views.ActivityContext", classLoader),
                "getDeviceProfile"
            )
            val getModeOptionsView = findMethod(recentsViewClass, "getModeOptionsView")
            val hasClearAllButton = findMethod(recentsStateClass, "hasClearAllButton")
            val defaultState = findField(recentsStateClass, "DEFAULT").get(null)
            val clearAllVisAlpha = findField(clearAllButtonClass, "VISIBILITY_ALPHA").get(null) as FloatProperty<*>
            val gestureEndProp = findField(recentsViewClass, "GESTURE_END_TRANSLATE_PROGRESS").get(null) as FloatProperty<*>
            val setFloatMethod = findMethod(
                propertySetterClass,
                "setFloat",
                Any::class.java,
                FloatProperty::class.java,
                Float::class.javaPrimitiveType!!,
                android.animation.TimeInterpolator::class.java
            )
            val linear = LinearInterpolator()

            framework.intercept(setProperties) { chain ->
                val result = chain.proceed()
                val controller = chain.thisObject ?: return@intercept result
                val state = chain.getArg(0) ?: return@intercept result
                val setter = chain.getArg(2) ?: return@intercept result
                val recentsView = mRecentsViewField.get(controller) ?: return@intercept result

                val modeOptionsView = getModeOptionsView.invoke(recentsView)
                if (modeOptionsView != null) {
                    val alpha = if (hasClearAllButton.invoke(state) as Boolean) 1f else 0f
                    setFloatMethod.invoke(setter, modeOptionsView, clearAllVisAlpha, alpha, linear)
                }

                val container = mContainerField.get(controller)
                val dp = container?.let { getDeviceProfileMethod.invoke(it) }
                if (dp != null && overviewShowHorizontalField.getBoolean(dp) && state === defaultState) {
                    setFloatMethod.invoke(setter, recentsView, gestureEndProp, 0f, linear)
                }
                result
            }
        }

        // 4. Keep RecentsActivity synced with persisted mode across restarts & launcher switches.
        HookUtils.install("RecentsActivity mode sync") {
            val mFallbackRecentsViewField = findField(recentsActivityClass, "mFallbackRecentsView")
            val getDeviceProfileMethod = findMethod(
                findClass("com.android.launcher3.BaseActivity", classLoader),
                "getDeviceProfile"
            )
            val resetOverviewMode = findMethod(recentsViewClass, "resetOverviewMode", Boolean::class.javaPrimitiveType!!)

            fun syncActivity(activity: Activity) {
                val mode = OverviewModeStore.read(activity)
                val dp = getDeviceProfileMethod.invoke(activity) ?: return
                val changed = updateOverviewModeMethod.invoke(dp, activity) as? Boolean ?: false
                val recentsView = mFallbackRecentsViewField.get(activity) as? ViewGroup ?: return
                if (changed) {
                    resetOverviewMode.invoke(recentsView, OverviewModeStore.isHorizontal(mode))
                }
                StackedRecentsHook.syncModeFromStore(recentsView, mode)
            }

            val onCreate = findMethod(recentsActivityClass, "onCreate", Bundle::class.java)
            framework.intercept(onCreate) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? Activity)?.let { syncActivity(it) }
                result
            }

            val onResume = findMethod(recentsActivityClass, "onResume")
            framework.intercept(onResume) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? Activity)?.let { syncActivity(it) }
                result
            }
        }
    }
}
