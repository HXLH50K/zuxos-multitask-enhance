package com.zuxos.multitaskfix

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.TextView
import com.zuxos.multitaskfix.HookUtils.findClass
import com.zuxos.multitaskfix.HookUtils.findField
import com.zuxos.multitaskfix.HookUtils.findMethod
import com.zuxos.multitaskfix.HookUtils.intercept
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap
import kotlin.math.abs

/**
 * Adds a 3rd HyperOS-style stacked recents layout powered by [MiuiStackLayout] on top of
 * RecentsView's native PagedView scroll engine, and upgrades ZUXOS's top-right overview
 * toggle button to cycle: 2-Row Grid -> 1-Row Horizontal -> Stacked.
 */
internal object StackedRecentsHook {

    private class ViewStackController {
        var stackBlend: Float = 0f
        var blendAnimator: ValueAnimator? = null
        var wasActive: Boolean = false
        var drawingOrderActive: Boolean = false
        var suppressStackDuringGridTransition: Boolean = false
        var gestureInProgress: Boolean = false
    }

    private class CardStackTransform {
        var offsetX: Float = 0f
        var scale: Float = 1f
        var translationZ: Float = 0f
        var dimTint: Float = 0f
        var alphaMultiplier: Float = 1f
        var baseAlpha: Float = 1f
        var headerClipPx: Int = Int.MAX_VALUE
        var rightMetaAlpha: Float = 1f
        var shadowElevation: Float = 0f
        var baseElevation: Float = -1f
        var applied: Boolean = false
    }

    private val viewControllers = WeakHashMap<ViewGroup, ViewStackController>()
    private val cardTransforms = WeakHashMap<View, CardStackTransform>()
    private val applyingStackAlpha = ThreadLocal.withInitial { false }
    private val stackEase = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
    private val clipRect = Rect()

    // Resolved reflection handles
    private lateinit var taskViewClass: Class<*>
    private lateinit var recentsViewClass: Class<*>
    private lateinit var pagedViewClass: Class<*>
    private lateinit var mContainerField: Field
    private lateinit var mModeOptionsViewField: Field
    private lateinit var mOverviewStateEnabledField: Field
    private lateinit var mOverviewModeSwitchAnimatingField: Field
    private lateinit var mAnimateOverviewModeFromToggleField: Field
    private lateinit var mFullscreenProgressField: Field
    private lateinit var mTaskModalnessField: Field
    private lateinit var mIsRtlField: Field
    private lateinit var mPageSpacingField: Field
    private lateinit var mLastComputedTaskSizeField: Field
    private lateinit var mRunningTaskTileHiddenField: Field
    private lateinit var mCurrentGestureEndTargetField: Field
    private lateinit var overviewShowHorizontalField: Field
    private lateinit var mDevicePropertiesField: Field
    private lateinit var isLandscapeField: Field
    private lateinit var overviewProfileField: Field
    private lateinit var topMarginPxField: Field
    private lateinit var dismissTranslationXField: Field
    private lateinit var taskOffsetTranslationXField: Field
    private lateinit var taskResistanceTranslationXField: Field
    private lateinit var splitSelectTranslationXField: Field
    private lateinit var taskTitleField: Field
    private lateinit var taskLockViewField: Field
    private lateinit var taskDismissButtonField: Field

    private lateinit var getDeviceProfileMethod: Method
    private lateinit var showAsGridMethod: Method
    private lateinit var showAsHorizontalMethod: Method
    private lateinit var isSplitSelectionActiveMethod: Method
    private lateinit var isGestureActiveMethod: Method
    private lateinit var isPageScrollsInitializedMethod: Method
    private lateinit var getScrollForPageMethod: Method
    private lateinit var getNextPageMethod: Method
    private lateinit var getPagedOrientationHandlerMethod: Method
    private lateinit var getPrimaryScrollMethod: Method
    private lateinit var resetOverviewModeMethod: Method
    private lateinit var updateCurrentPageScrollMethod: Method
    private lateinit var modeOptionsSetModeMethod: Method
    private lateinit var setChildrenDrawingOrderEnabledMethod: Method
    private lateinit var taskApplyTranslationXMethod: Method
    private lateinit var taskApplyScaleMethod: Method
    private lateinit var taskUpdatePivotsMethod: Method
    private lateinit var taskSetColorTintMethod: Method
    private lateinit var taskGetRecentsViewMethod: Method
    private lateinit var taskGetContainerMethod: Method
    private lateinit var taskGetPersistentTranslationXMethod: Method
    private lateinit var taskIsBeingDismissedMethod: Method
    private lateinit var taskGetSnapshotViewsMethod: Method

    private var gestureEndTargetRecents: Any? = null

    @Volatile
    private var hooksInitialized = false

    fun install(framework: XposedInterface, classLoader: ClassLoader) {
        recentsViewClass = findClass("com.android.quickstep.views.RecentsView", classLoader)
        pagedViewClass = findClass("com.android.launcher3.PagedView", classLoader)
        taskViewClass = findClass("com.android.quickstep.views.TaskView", classLoader)
        val modeOptionsClass = findClass("com.zui.quickstep.views.OverviewModeOptionsView", classLoader)
        val deviceProfileClass = findClass("com.android.launcher3.DeviceProfile", classLoader)
        val devicePropertiesClass = findClass("com.android.launcher3.deviceprofile.DeviceProperties", classLoader)
        val overviewProfileClass = findClass("com.android.launcher3.deviceprofile.OverviewProfile", classLoader)
        val activityContextClass = findClass("com.android.launcher3.views.ActivityContext", classLoader)
        val orientationHandlerClass = findClass("com.android.launcher3.touch.PagedOrientationHandler", classLoader)
        val gestureEndTargetClass = findClass("com.android.quickstep.GestureState\$GestureEndTarget", classLoader)
        gestureEndTargetRecents = runCatching { findField(gestureEndTargetClass, "RECENTS").get(null) }.getOrNull()

        mContainerField = findField(recentsViewClass, "mContainer")
        mModeOptionsViewField = findField(recentsViewClass, "mModeOptionsView")
        mOverviewStateEnabledField = findField(recentsViewClass, "mOverviewStateEnabled")
        mOverviewModeSwitchAnimatingField = findField(recentsViewClass, "mOverviewModeSwitchAnimating")
        mAnimateOverviewModeFromToggleField = findField(recentsViewClass, "mAnimateOverviewModeFromToggle")
        mFullscreenProgressField = findField(recentsViewClass, "mFullscreenProgress")
        mTaskModalnessField = findField(recentsViewClass, "mTaskModalness")
        mIsRtlField = findField(recentsViewClass, "mIsRtl")
        mPageSpacingField = findField(recentsViewClass, "mPageSpacing")
        mLastComputedTaskSizeField = findField(recentsViewClass, "mLastComputedTaskSize")
        mRunningTaskTileHiddenField = findField(recentsViewClass, "mRunningTaskTileHidden")
        mCurrentGestureEndTargetField = findField(recentsViewClass, "mCurrentGestureEndTarget")
        overviewShowHorizontalField = findField(deviceProfileClass, "overviewShowHorizontal")
        mDevicePropertiesField = findField(deviceProfileClass, "mDeviceProperties")
        isLandscapeField = findField(devicePropertiesClass, "isLandscape")
        overviewProfileField = findField(deviceProfileClass, "overviewProfile")
        topMarginPxField = findField(overviewProfileClass, "overviewTaskThumbnailTopMarginPx")
        dismissTranslationXField = findField(taskViewClass, "dismissTranslationX")
        taskOffsetTranslationXField = findField(taskViewClass, "taskOffsetTranslationX")
        taskResistanceTranslationXField = findField(taskViewClass, "taskResistanceTranslationX")
        splitSelectTranslationXField = findField(taskViewClass, "splitSelectTranslationX")
        taskTitleField = findField(taskViewClass, "taskTitle")
        taskLockViewField = findField(taskViewClass, "taskLockView")
        taskDismissButtonField = findField(taskViewClass, "taskDismissButton")

        getDeviceProfileMethod = findMethod(activityContextClass, "getDeviceProfile")
        showAsGridMethod = findMethod(recentsViewClass, "showAsGrid")
        showAsHorizontalMethod = findMethod(recentsViewClass, "showAsHorizontal")
        isSplitSelectionActiveMethod = findMethod(recentsViewClass, "isSplitSelectionActive")
        isGestureActiveMethod = findMethod(recentsViewClass, "isGestureActive")
        isPageScrollsInitializedMethod = findMethod(recentsViewClass, "isPageScrollsInitialized")
        getScrollForPageMethod = findMethod(pagedViewClass, "getScrollForPage", Int::class.javaPrimitiveType!!)
        getNextPageMethod = findMethod(pagedViewClass, "getNextPage")
        getPagedOrientationHandlerMethod = findMethod(recentsViewClass, "getPagedOrientationHandler")
        getPrimaryScrollMethod = findMethod(orientationHandlerClass, "getPrimaryScroll", View::class.java)
        resetOverviewModeMethod = findMethod(recentsViewClass, "resetOverviewMode", Boolean::class.javaPrimitiveType!!)
        updateCurrentPageScrollMethod = findMethod(recentsViewClass, "updateCurrentPageScroll")
        modeOptionsSetModeMethod = findMethod(modeOptionsClass, "setMode", Boolean::class.javaPrimitiveType!!)
        setChildrenDrawingOrderEnabledMethod = findMethod(
            ViewGroup::class.java,
            "setChildrenDrawingOrderEnabled",
            Boolean::class.javaPrimitiveType!!
        )
        taskApplyTranslationXMethod = findMethod(taskViewClass, "applyTranslationX")
        taskApplyScaleMethod = findMethod(taskViewClass, "applyScale")
        taskUpdatePivotsMethod = findMethod(taskViewClass, "updatePivots")
        taskSetColorTintMethod = findMethod(
            taskViewClass,
            "setColorTint",
            Float::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!
        )
        taskGetRecentsViewMethod = findMethod(taskViewClass, "getRecentsView")
        taskGetContainerMethod = findMethod(taskViewClass, "getContainer")
        taskGetPersistentTranslationXMethod = findMethod(taskViewClass, "getPersistentTranslationX")
        taskIsBeingDismissedMethod = findMethod(taskViewClass, "isBeingDismissed")
        taskGetSnapshotViewsMethod = findMethod(taskViewClass, "getSnapshotViews")

        hooksInitialized = true

        // 1. Reverse child drawing & touch order in stacked mode so newest card (index 0) is ALWAYS on top.
        HookUtils.install("ViewGroup.getChildDrawingOrder") {
            val getDrawingOrder = findMethod(
                ViewGroup::class.java,
                "getChildDrawingOrder",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!
            )
            framework.intercept(getDrawingOrder) { chain ->
                val vg = chain.thisObject as? ViewGroup
                if (vg != null && recentsViewClass.isInstance(vg)) {
                    val c = viewControllers[vg]
                    if (c != null && c.drawingOrderActive) {
                        val childCount = chain.getArg(0) as Int
                        val drawingPos = chain.getArg(1) as Int
                        return@intercept childCount - 1 - drawingPos
                    }
                }
                chain.proceed()
            }
        }

        // 2. Disable Live Tile below Recents in stacked mode so older cards can never paint over the running app.
        HookUtils.install("RecentsView.shouldSkipLiveTileForExternalDesktop") {
            val skipLiveTile = findMethod(recentsViewClass, "shouldSkipLiveTileForExternalDesktop", taskViewClass)
            framework.intercept(skipLiveTile) { chain ->
                val rv = chain.thisObject as? ViewGroup
                if (rv != null && isStackedModeSelected(rv)) {
                    return@intercept true
                }
                chain.proceed()
            }
        }

        // 3. Keep cards un-overlapped during upward swipe gesture (while running app is a below-window surface leash),
        //    then glide them neatly behind the front card once onGestureAnimationEnd switches to screenshot.
        HookUtils.install("RecentsView gesture start/end hooks") {
            val groupedTaskInfoClass = findClass("com.android.wm.shell.shared.GroupedTaskInfo", classLoader)
            val onGestureStart = findMethod(recentsViewClass, "onGestureAnimationStart", groupedTaskInfoClass)
            framework.intercept(onGestureStart) { chain ->
                val rv = chain.thisObject as? ViewGroup
                if (rv != null && isStackedModeSelected(rv)) {
                    val c = controllerFor(rv)
                    c.gestureInProgress = true
                    c.blendAnimator?.cancel()
                    c.blendAnimator = null
                    c.stackBlend = 0f
                    if (c.wasActive) {
                        clearStackOnAllTasks(rv, restorePivots = false)
                        c.wasActive = false
                    }
                }
                chain.proceed()
            }

            val onGestureEnd = findMethod(recentsViewClass, "onGestureAnimationEnd")
            framework.intercept(onGestureEnd) { chain ->
                val rv = chain.thisObject as? ViewGroup
                val endTarget = rv?.let { mCurrentGestureEndTargetField.get(it) }
                val result = chain.proceed()
                if (rv != null) {
                    val c = controllerFor(rv)
                    c.gestureInProgress = false
                    if (isStackedModeSelected(rv) && endTarget == gestureEndTargetRecents) {
                        updateAllTaskPivots(rv)
                        animateStackBlend(rv, c, 1f, durationMs = 260L)
                    }
                }
                result
            }
        }

        // 4. Expand visible-task range in stacked mode so 3 peeking cards behind always load thumbnails.
        HookUtils.install("RecentsView.isTaskViewVisible") {
            val isVisible = findMethod(recentsViewClass, "isTaskViewVisible", taskViewClass)
            framework.intercept(isVisible) { chain ->
                val rv = chain.thisObject as? ViewGroup
                val tv = chain.getArg(0) as? View
                if (rv != null && tv != null && isStackedModeSelected(rv) && !(showAsGridMethod.invoke(rv) as Boolean)) {
                    val idx = rv.indexOfChild(tv)
                    if (idx >= 0) {
                        val nextPage = getNextPageMethod.invoke(rv) as Int
                        val diff = idx - nextPage
                        return@intercept (diff >= -MiuiStackLayout.VISIBLE_NEWER && diff <= MiuiStackLayout.VISIBLE_BEHIND)
                    }
                }
                chain.proceed()
            }
        }

        // 5. Toggle button icon reflects the NEXT layout in the 3-mode cycle.
        HookUtils.install("OverviewModeOptionsView.setMode") {
            framework.intercept(modeOptionsSetModeMethod) { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? TextView ?: return@intercept result
                updateModeOptionsVisual(view, OverviewModeStore.read(view.context))
                result
            }
        }

        // 6. Top-right toggle button cycles: Grid (1) -> Single-Row (0) -> Stacked (2) -> Grid (1).
        HookUtils.install("RecentsView.toggleModeOptionsView") {
            val toggleMethod = findMethod(recentsViewClass, "toggleModeOptionsView", View::class.java)
            framework.intercept(toggleMethod) { chain ->
                val recentsView = chain.thisObject as? ViewGroup ?: return@intercept chain.proceed()
                handleToggleMode(recentsView)
                null
            }
        }

        // 7. Clear stack right after lambda$resetOverviewMode$92 snapshots visual bounds for Grid morph.
        HookUtils.install("RecentsView.setOverviewGridEnabled") {
            val setGrid = findMethod(recentsViewClass, "setOverviewGridEnabled", Boolean::class.javaPrimitiveType!!)
            framework.intercept(setGrid) { chain ->
                val recentsView = chain.thisObject as? ViewGroup
                val enabled = chain.getArg(0) as? Boolean ?: false
                if (recentsView != null && enabled) {
                    val controller = controllerFor(recentsView)
                    controller.blendAnimator?.cancel()
                    controller.blendAnimator = null
                    controller.stackBlend = 0f
                    controller.suppressStackDuringGridTransition = false
                    clearStackOnAllTasks(recentsView, restorePivots = true)
                    setStackDrawingOrder(recentsView, controller, false)
                    controller.wasActive = false
                }
                chain.proceed()
            }
        }

        // 8. Sync mode when overview becomes visible.
        HookUtils.install("RecentsView.setOverviewStateEnabled") {
            val setStateEnabled = findMethod(recentsViewClass, "setOverviewStateEnabled", Boolean::class.javaPrimitiveType!!)
            framework.intercept(setStateEnabled) { chain ->
                val result = chain.proceed()
                val recentsView = chain.thisObject as? ViewGroup ?: return@intercept result
                val enabled = chain.getArg(0) as? Boolean ?: false
                if (enabled) {
                    syncModeFromStore(recentsView, OverviewModeStore.read(recentsView.context))
                }
                result
            }
        }

        // 9. Recompute deck transforms BEFORE dispatchDraw and on scroll/layout/fullscreen/modal changes.
        HookUtils.install("RecentsView.dispatchDraw") {
            val dispatchDraw = findMethod(recentsViewClass, "dispatchDraw", Canvas::class.java)
            framework.intercept(dispatchDraw) { chain ->
                (chain.thisObject as? ViewGroup)?.let { applyStackLayout(it) }
                chain.proceed()
            }
        }

        HookUtils.install("RecentsView layout/scroll hooks") {
            val updateCurve = findMethod(recentsViewClass, "updateCurveProperties")
            framework.intercept(updateCurve) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { applyStackLayout(it) }
                result
            }

            val onScrollChanged = findMethod(
                recentsViewClass,
                "onScrollChanged",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!
            )
            framework.intercept(onScrollChanged) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { applyStackLayout(it) }
                result
            }

            val onLayout = findMethod(
                recentsViewClass,
                "onLayout",
                Boolean::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!
            )
            framework.intercept(onLayout) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { applyStackLayout(it) }
                result
            }

            val setFullscreen = findMethod(recentsViewClass, "setFullscreenProgress", Float::class.javaPrimitiveType!!)
            framework.intercept(setFullscreen) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { applyStackLayout(it) }
                result
            }

            val setModalness = findMethod(recentsViewClass, "setTaskModalness", Float::class.javaPrimitiveType!!)
            framework.intercept(setModalness) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { applyStackLayout(it) }
                result
            }

            val updateTaskSize = findMethod(recentsViewClass, "updateTaskSize")
            framework.intercept(updateTaskSize) { chain ->
                val result = chain.proceed()
                (chain.thisObject as? ViewGroup)?.let { applyStackLayout(it) }
                result
            }
        }

        // 10. Lock TaskView Z-order in stacked mode: prevent TaskViewDismissTouchController.onDragStart
        //     from overwriting translationZ with 0.1f so cards never change Z layer when pressed/dragged.
        HookUtils.install("TaskViewDismissTouchController.onDragStart") {
            val dismissControllerClass = findClass(
                "com.android.launcher3.uioverrides.touchcontrollers.TaskViewDismissTouchController",
                classLoader
            )
            val onDragStart = findMethod(
                dismissControllerClass,
                "onDragStart",
                Boolean::class.javaPrimitiveType!!,
                Float::class.javaPrimitiveType!!
            )
            val recentsViewField = findField(dismissControllerClass, "recentsView")
            val taskBeingDraggedField = findField(dismissControllerClass, "taskBeingDragged")
            framework.intercept(onDragStart) { chain ->
                val result = chain.proceed()
                val ctrl = chain.thisObject ?: return@intercept result
                val rv = recentsViewField.get(ctrl) as? ViewGroup ?: return@intercept result
                val c = viewControllers[rv]
                if (c != null && c.drawingOrderActive) {
                    val tv = taskBeingDraggedField.get(ctrl) as? View
                    val lockedZ = tv?.let { cardTransforms[it]?.takeIf { st -> st.applied }?.translationZ } ?: 0f
                    if (tv != null && abs(tv.translationZ - lockedZ) > 0.01f) {
                        tv.translationZ = lockedZ
                    }
                }
                result
            }
        }

        // 11. TaskView hooks: compose stack translationX, scale, centered pivot, alpha, and reset preservation.
        HookUtils.install("TaskView transform hooks") {
            framework.intercept(taskApplyTranslationXMethod) { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? View ?: return@intercept result
                val state = cardTransforms[view]
                if (state != null && state.offsetX != 0f) {
                    view.translationX = view.translationX + state.offsetX
                }
                result
            }

            framework.intercept(taskApplyScaleMethod) { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? View ?: return@intercept result
                val state = cardTransforms[view]
                if (state != null && state.scale != 1f) {
                    view.scaleX = view.scaleX * state.scale
                    view.scaleY = view.scaleY * state.scale
                }
                result
            }

            framework.intercept(taskUpdatePivotsMethod) { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? View ?: return@intercept result
                val parent = taskGetRecentsViewMethod.invoke(view) as? ViewGroup ?: return@intercept result
                val controller = viewControllers[parent]
                if (controller != null && controller.stackBlend > 0.001f && !(showAsGridMethod.invoke(parent) as Boolean)) {
                    applyCenteredPivot(view)
                }
                result
            }

            val resetTransforms = findMethod(taskViewClass, "resetViewTransforms")
            framework.intercept(resetTransforms) { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? View ?: return@intercept result
                val state = cardTransforms[view]
                if (state != null && state.applied) {
                    view.translationZ = state.translationZ
                    taskApplyTranslationXMethod.invoke(view)
                    taskApplyScaleMethod.invoke(view)
                    taskSetColorTintMethod.invoke(view, state.dimTint, Color.BLACK)
                }
                result
            }

            val setAlphaMethod = findMethod(taskViewClass, "setAlpha", Float::class.javaPrimitiveType!!)
            framework.intercept(setAlphaMethod) { chain ->
                val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                val incoming = chain.getArg(0) as? Float ?: return@intercept chain.proceed()
                if (applyingStackAlpha.get() == true) {
                    return@intercept chain.proceed()
                }
                val state = transformFor(view)
                state.baseAlpha = incoming
                if (!state.applied && state.alphaMultiplier == 1f) {
                    return@intercept chain.proceed()
                }
                chain.proceed(arrayOf(incoming * state.alphaMultiplier))
            }
        }
    }

    fun syncModeFromStore(recentsView: ViewGroup, mode: Int) {
        if (!hooksInitialized) return
        val controller = controllerFor(recentsView)
        controller.blendAnimator?.cancel()
        controller.blendAnimator = null
        controller.suppressStackDuringGridTransition = false
        val stacked = OverviewModeStore.isStacked(mode)
        val gestureNow = controller.gestureInProgress ||
            (isGestureActiveMethod.invoke(recentsView) as Boolean) ||
            mRunningTaskTileHiddenField.getBoolean(recentsView)
        val targetBlend = if (stacked && !gestureNow) 1f else 0f
        controller.stackBlend = targetBlend
        if (targetBlend == 0f && controller.wasActive) {
            clearStackOnAllTasks(recentsView, restorePivots = !stacked)
            setStackDrawingOrder(recentsView, controller, stacked)
            controller.wasActive = false
        } else if (targetBlend > 0f) {
            setStackDrawingOrder(recentsView, controller, true)
            updateAllTaskPivots(recentsView)
        } else {
            setStackDrawingOrder(recentsView, controller, stacked)
        }
        val modeOptionsView = mModeOptionsViewField.get(recentsView) as? TextView
        if (modeOptionsView != null) {
            updateModeOptionsVisual(modeOptionsView, mode)
        }
        applyStackLayout(recentsView)
    }

    // ---- 3-Mode Toggle Button --------------------------------------------------

    private fun handleToggleMode(recentsView: ViewGroup) {
        if (mOverviewModeSwitchAnimatingField.getBoolean(recentsView)) return

        val context = recentsView.context
        val oldMode = OverviewModeStore.read(context)
        val newMode = OverviewModeStore.nextMode(oldMode)
        OverviewModeStore.write(context, newMode)

        val container = mContainerField.get(recentsView)
        val dp = container?.let { getDeviceProfileMethod.invoke(it) }
        val newHorizontal = OverviewModeStore.isHorizontal(newMode)
        if (dp != null) {
            overviewShowHorizontalField.setBoolean(dp, newHorizontal)
        }

        val controller = controllerFor(recentsView)
        val overviewEnabled = mOverviewStateEnabledField.getBoolean(recentsView)
        val modeOptionsView = mModeOptionsViewField.get(recentsView) as? TextView

        when {
            // Grid (1) -> Single-Row (0)
            oldMode == OverviewModeStore.MODE_GRID && newMode == OverviewModeStore.MODE_SINGLE_ROW -> {
                controller.blendAnimator?.cancel()
                controller.blendAnimator = null
                controller.stackBlend = 0f
                controller.suppressStackDuringGridTransition = false
                if (controller.wasActive) {
                    clearStackOnAllTasks(recentsView, restorePivots = true)
                    controller.wasActive = false
                }
                setStackDrawingOrder(recentsView, controller, false)
                if (overviewEnabled) {
                    mAnimateOverviewModeFromToggleField.setBoolean(recentsView, true)
                }
                resetOverviewModeMethod.invoke(recentsView, true)
                mAnimateOverviewModeFromToggleField.setBoolean(recentsView, false)
                updateCurrentPageScrollMethod.invoke(recentsView)
            }

            // Single-Row (0) -> Stacked (2)
            newMode == OverviewModeStore.MODE_STACKED -> {
                controller.suppressStackDuringGridTransition = false
                controller.gestureInProgress = false
                if (showAsGridMethod.invoke(recentsView) as Boolean) {
                    resetOverviewModeMethod.invoke(recentsView, true)
                }
                setStackDrawingOrder(recentsView, controller, true)
                updateAllTaskPivots(recentsView)
                if (overviewEnabled) {
                    animateStackBlend(recentsView, controller, 1f, durationMs = 320L)
                } else {
                    controller.stackBlend = 1f
                    applyStackLayout(recentsView)
                }
            }

            // Stacked (2) -> Grid (1)
            else -> {
                controller.blendAnimator?.cancel()
                controller.blendAnimator = null
                controller.suppressStackDuringGridTransition = true
                if (overviewEnabled) {
                    mAnimateOverviewModeFromToggleField.setBoolean(recentsView, true)
                }
                resetOverviewModeMethod.invoke(recentsView, false)
                mAnimateOverviewModeFromToggleField.setBoolean(recentsView, false)
                updateCurrentPageScrollMethod.invoke(recentsView)
            }
        }

        if (modeOptionsView != null) {
            updateModeOptionsVisual(modeOptionsView, newMode)
        }
        @Suppress("DEPRECATION")
        recentsView.announceForAccessibility("已切换到${OverviewModeStore.modeLabel(newMode)}")
    }

    private fun animateStackBlend(
        recentsView: ViewGroup,
        controller: ViewStackController,
        target: Float,
        durationMs: Long
    ) {
        controller.blendAnimator?.cancel()
        val start = controller.stackBlend
        val animator = ValueAnimator.ofFloat(start, target).apply {
            duration = durationMs
            interpolator = stackEase
            addUpdateListener { anim ->
                controller.stackBlend = anim.animatedValue as Float
                applyStackLayout(recentsView)
                recentsView.invalidate()
            }
        }
        controller.blendAnimator = animator
        animator.start()
    }

    private fun updateModeOptionsVisual(view: TextView, currentMode: Int) {
        val nextMode = OverviewModeStore.nextMode(currentMode)
        val res = view.resources
        val pkg = view.context.packageName
        when (nextMode) {
            OverviewModeStore.MODE_STACKED -> {
                val existing = view.compoundDrawables[1]
                val sizePx = existing?.intrinsicWidth?.takeIf { it > 0 }
                    ?: run {
                        val dimenId = res.getIdentifier("task_toggle_button_size", "dimen", pkg)
                        if (dimenId != 0) res.getDimensionPixelSize(dimenId)
                        else (40f * res.displayMetrics.density).toInt()
                    }
                val drawable = StackedIconDrawable(sizePx)
                drawable.setBounds(0, 0, sizePx, sizePx)
                view.setCompoundDrawables(null, drawable, null, null)
                view.contentDescription = "切换到堆叠样式"
            }

            OverviewModeStore.MODE_SINGLE_ROW -> {
                val id = res.getIdentifier("bg_toggle_overview_mode_1", "drawable", pkg)
                if (id != 0) {
                    val d = res.getDrawable(id, null)
                    if (d != null) {
                        d.setBounds(0, 0, d.intrinsicWidth, d.intrinsicHeight)
                        view.setCompoundDrawables(null, d, null, null)
                    }
                }
                view.contentDescription = "切换到单行平铺"
            }

            else -> {
                val id = res.getIdentifier("bg_toggle_overview_mode_2", "drawable", pkg)
                if (id != 0) {
                    val d = res.getDrawable(id, null)
                    if (d != null) {
                        d.setBounds(0, 0, d.intrinsicWidth, d.intrinsicHeight)
                        view.setCompoundDrawables(null, d, null, null)
                    }
                }
                view.contentDescription = "切换到双行平铺"
            }
        }
    }

    // ---- Core HyperOS Deck Layout Pass ----------------------------------------

    private fun applyStackLayout(recentsView: ViewGroup) {
        val controller = controllerFor(recentsView)
        if (controller.suppressStackDuringGridTransition) return

        val showAsGrid = showAsGridMethod.invoke(recentsView) as Boolean
        val showAsHorizontal = showAsHorizontalMethod.invoke(recentsView) as Boolean
        val splitActive = isSplitSelectionActiveMethod.invoke(recentsView) as Boolean
        val modeSwitchAnimating = mOverviewModeSwitchAnimatingField.getBoolean(recentsView)
        val gestureNow = controller.gestureInProgress ||
            (isGestureActiveMethod.invoke(recentsView) as Boolean) ||
            mRunningTaskTileHiddenField.getBoolean(recentsView)
        val stackedSelected = OverviewModeStore.isStacked(OverviewModeStore.current(recentsView.context))

        val animRunning = controller.blendAnimator?.isRunning == true
        if (!animRunning) {
            val desired = if (stackedSelected && !gestureNow) 1f else 0f
            if (controller.stackBlend != desired) {
                controller.stackBlend = desired
            }
        }

        val fullscreenProgress = mFullscreenProgressField.getFloat(recentsView).coerceIn(0f, 1f)
        val modalness = mTaskModalnessField.getFloat(recentsView).coerceIn(0f, 1f)

        val effectiveBlend = if (
            showAsGrid || !showAsHorizontal || splitActive || modeSwitchAnimating || gestureNow
        ) {
            0f
        } else {
            controller.stackBlend * (1f - fullscreenProgress) * (1f - modalness)
        }

        if (effectiveBlend <= 0.001f) {
            if (controller.wasActive) {
                clearStackOnAllTasks(recentsView, restorePivots = !stackedSelected || showAsGrid)
                controller.wasActive = false
            }
            setStackDrawingOrder(recentsView, controller, stackedSelected && !showAsGrid)
            return
        }

        if (!(isPageScrollsInitializedMethod.invoke(recentsView) as Boolean)) return

        val windowWidth = recentsView.measuredWidth.toFloat()
        if (windowWidth <= 0f) return

        val taskSize = mLastComputedTaskSizeField.get(recentsView) as? Rect ?: return
        val cardWidth = taskSize.width().toFloat()
        if (cardWidth <= 0f) return

        // Count TaskViews and preserve their parent child indices so getScrollForPage(childIdx) matches.
        var taskCount = 0
        for (i in 0 until recentsView.childCount) {
            val c = recentsView.getChildAt(i)
            if (c != null && taskViewClass.isInstance(c)) taskCount++
        }
        if (taskCount == 0) return

        val pageSpacing = mPageSpacingField.getInt(recentsView).toFloat()
        val pageSize = cardWidth + pageSpacing
        val isRtl = mIsRtlField.getBoolean(recentsView)

        val container = mContainerField.get(recentsView)
        val dp = container?.let { getDeviceProfileMethod.invoke(it) }
        val isLandscape = dp?.let {
            isLandscapeField.getBoolean(mDevicePropertiesField.get(it))
        } ?: (recentsView.measuredWidth > recentsView.measuredHeight)

        val layout = MiuiStackLayout(
            pageSize = pageSize,
            windowWidth = windowWidth,
            cardLeft = taskSize.left.toFloat(),
            cardWidth = cardWidth,
            olderToLeft = isRtl,
            taskCount = taskCount,
            isLandscape = isLandscape
        )

        val orientationHandler = getPagedOrientationHandlerMethod.invoke(recentsView) ?: return
        val primaryScroll = (getPrimaryScrollMethod.invoke(orientationHandler, recentsView) as Int).toFloat()
        val density = recentsView.resources.displayMetrics.density
        // Layer step (5dp) > snapshot shadow elevation (4dp), so an upper card's icon/title
        // always sits strictly above a lower card's elevated snapshot — zero cross-layer bleed.
        val layerStepZ = 5f * density
        val targetShadowPx = 4f * density

        setStackDrawingOrder(recentsView, controller, true)
        if (recentsView.clipChildren) recentsView.clipChildren = false
        if (recentsView.clipToPadding) recentsView.clipToPadding = false

        val wasActiveBefore = controller.wasActive
        controller.wasActive = true

        var taskIdx = 0
        var hasNewer = false
        for (childIdx in 0 until recentsView.childCount) {
            val child = recentsView.getChildAt(childIdx) ?: continue
            if (!taskViewClass.isInstance(child)) continue

            if (!wasActiveBefore) {
                applyCenteredPivot(child)
            }

            val pageScroll = (getScrollForPageMethod.invoke(recentsView, childIdx) as Int).toFloat()
            val dismissTx = dismissTranslationXField.getFloat(child)
            val taskOffsetTx = taskOffsetTranslationXField.getFloat(child)
            val resistanceTx = taskResistanceTranslationXField.getFloat(child)
            val splitTx = splitSelectTranslationXField.getFloat(child)
            val persistentTx = (taskGetPersistentTranslationXMethod.invoke(child) as Float)

            // Exact MiuiHome / HgStackLayout natural strip offset: includes dismiss reflow & gesture offsets.
            val stripOffset = (pageScroll - primaryScroll) +
                dismissTx + taskOffsetTx + resistanceTx + splitTx + persistentTx
            val depth = layout.depth(stripOffset)

            val newOffsetX = layout.translationX(depth) * effectiveBlend
            val newScale = 1f + (layout.scale(depth) - 1f) * effectiveBlend
            val newZ = (taskCount - 1 - taskIdx).coerceAtLeast(0) * layerStepZ * effectiveBlend
            val newDim = layout.dim(depth) * effectiveBlend
            val newAlphaMult = 1f + (layout.cardAlpha(depth) - 1f) * effectiveBlend
            val newShadow = targetShadowPx * effectiveBlend

            // Clip older card's title cleanly at the newer card's edge (zero text collision).
            val newHeaderClipPx = if (hasNewer && effectiveBlend > 0.25f) {
                layout.headerStripPx(depth).toInt()
            } else {
                Int.MAX_VALUE
            }

            val state = transformFor(child)
            if (!state.applied) {
                state.baseAlpha = child.alpha
            }

            val offsetChanged = abs(newOffsetX - state.offsetX) > 0.05f || !state.applied
            val scaleChanged = abs(newScale - state.scale) > 0.0005f || !state.applied
            val dimChanged = abs(newDim - state.dimTint) > 0.005f || !state.applied
            val alphaChanged = abs(newAlphaMult - state.alphaMultiplier) > 0.005f || !state.applied
            val shadowChanged = abs(newShadow - state.shadowElevation) > 0.1f || !state.applied

            state.offsetX = newOffsetX
            state.scale = newScale
            state.translationZ = newZ
            state.dimTint = newDim
            state.alphaMultiplier = newAlphaMult
            state.headerClipPx = newHeaderClipPx
            state.rightMetaAlpha = effectiveBlend
            state.shadowElevation = newShadow
            state.applied = true

            // Strictly enforce each card's immutable Z layer every frame against any external overwrite.
            if (abs(child.translationZ - newZ) > 0.01f) child.translationZ = newZ
            if (offsetChanged) taskApplyTranslationXMethod.invoke(child)
            if (scaleChanged) taskApplyScaleMethod.invoke(child)
            if (dimChanged) taskSetColorTintMethod.invoke(child, newDim, Color.BLACK)
            if (alphaChanged) applyAlphaMultiplier(child, state)
            applyHeaderClip(child, newHeaderClipPx, effectiveBlend, density)
            if (shadowChanged) applySnapshotShadow(child, state, newShadow)

            val beingDismissed = taskIsBeingDismissedMethod.invoke(child) as Boolean
            if (!beingDismissed) {
                hasNewer = true
            }
            taskIdx++
        }
    }

    private fun clearStackOnAllTasks(recentsView: ViewGroup, restorePivots: Boolean) {
        val density = recentsView.resources.displayMetrics.density
        for (i in 0 until recentsView.childCount) {
            val child = recentsView.getChildAt(i) ?: continue
            if (!taskViewClass.isInstance(child)) continue
            val state = cardTransforms[child] ?: continue
            if (!state.applied) continue

            state.offsetX = 0f
            state.scale = 1f
            state.translationZ = 0f
            state.dimTint = 0f
            state.alphaMultiplier = 1f
            state.headerClipPx = Int.MAX_VALUE
            state.rightMetaAlpha = 1f
            state.shadowElevation = 0f
            state.applied = false

            child.translationZ = 0f
            taskApplyTranslationXMethod.invoke(child)
            taskApplyScaleMethod.invoke(child)
            taskSetColorTintMethod.invoke(child, 0f, Color.BLACK)
            applyAlphaMultiplier(child, state)
            applyHeaderClip(child, Int.MAX_VALUE, 0f, density)
            restoreSnapshotShadow(child, state)
            if (restorePivots) {
                taskUpdatePivotsMethod.invoke(child)
            }
        }
    }

    private fun applySnapshotShadow(taskView: View, state: CardStackTransform, extraElevation: Float) {
        val snapshots = runCatching { taskGetSnapshotViewsMethod.invoke(taskView) as? Array<*> }.getOrNull() ?: return
        for (item in snapshots) {
            val v = item as? View ?: continue
            (v.parent as? ViewGroup)?.let { p ->
                if (p.clipChildren) p.clipChildren = false
                if (p.clipToPadding) p.clipToPadding = false
            }
            if (state.baseElevation < 0f) {
                state.baseElevation = v.elevation
            }
            v.elevation = state.baseElevation + extraElevation
            v.outlineSpotShadowColor = Color.argb(150, 0, 0, 0)
            v.outlineAmbientShadowColor = Color.argb(70, 0, 0, 0)
        }
    }

    private fun restoreSnapshotShadow(taskView: View, state: CardStackTransform) {
        if (state.baseElevation < 0f) return
        val snapshots = runCatching { taskGetSnapshotViewsMethod.invoke(taskView) as? Array<*> }.getOrNull() ?: return
        for (item in snapshots) {
            val v = item as? View ?: continue
            v.elevation = state.baseElevation
        }
    }

    // ---- Visual & Utility Helpers ---------------------------------------------

    private fun isStackedModeSelected(recentsView: ViewGroup): Boolean =
        OverviewModeStore.isStacked(OverviewModeStore.current(recentsView.context))

    private fun setStackDrawingOrder(recentsView: ViewGroup, controller: ViewStackController, enabled: Boolean) {
        if (controller.drawingOrderActive == enabled) return
        controller.drawingOrderActive = enabled
        runCatching { setChildrenDrawingOrderEnabledMethod.invoke(recentsView, enabled) }
    }

    /**
     * Clips older card's header views cleanly at the edge of the newer card drawn on top of it,
     * and smoothly fades right-edge lock/close icons whenever the newer card's edge reaches them.
     */
    private fun applyHeaderClip(taskView: View, stripPx: Int, blend: Float, density: Float) {
        val margin = (4f * density).toInt()
        val title = taskTitleField.get(taskView) as? View
        if (title != null) {
            if (stripPx == Int.MAX_VALUE) {
                if (title.clipBounds != null) title.clipBounds = null
            } else {
                val clipRight = (stripPx - title.left - margin).coerceAtLeast(0)
                clipRect.set(0, -margin, clipRight, title.height + margin)
                title.clipBounds = clipRect
            }
        }

        val iconId = taskView.resources.getIdentifier("icon", "id", taskView.context.packageName)
        if (iconId != 0) {
            val icon = taskView.findViewById<View>(iconId)
            if (icon != null) {
                if (stripPx == Int.MAX_VALUE || stripPx >= icon.right + margin) {
                    if (icon.clipBounds != null) icon.clipBounds = null
                } else {
                    val clipRight = (stripPx - icon.left).coerceAtLeast(0)
                    clipRect.set(0, -margin, clipRight, icon.height + margin)
                    icon.clipBounds = clipRect
                }
            }
        }

        val lockView = taskLockViewField.get(taskView) as? View
        if (lockView != null && lockView.visibility == View.VISIBLE) {
            lockView.alpha = computeRightBadgeAlpha(lockView, stripPx, blend, margin)
        }
        val dismissBtn = taskDismissButtonField.get(taskView) as? View
        if (dismissBtn != null && dismissBtn.visibility == View.VISIBLE) {
            dismissBtn.alpha = computeRightBadgeAlpha(dismissBtn, stripPx, blend, margin)
        }
    }

    private fun computeRightBadgeAlpha(badge: View, stripPx: Int, blend: Float, margin: Int): Float {
        if (stripPx == Int.MAX_VALUE) return 1f
        val fadeWidth = badge.width.coerceAtLeast(1).toFloat()
        val visibleFraction = ((stripPx - badge.left - margin) / fadeWidth).coerceIn(0f, 1f)
        return 1f + (visibleFraction - 1f) * blend
    }

    private fun updateAllTaskPivots(recentsView: ViewGroup) {
        for (i in 0 until recentsView.childCount) {
            val child = recentsView.getChildAt(i) ?: continue
            if (taskViewClass.isInstance(child)) {
                applyCenteredPivot(child)
            }
        }
    }

    private fun applyCenteredPivot(taskView: View) {
        val w = taskView.right - taskView.left
        val h = taskView.height
        if (w <= 0 || h <= 0) return
        val topMargin = try {
            val container = taskGetContainerMethod.invoke(taskView)
            val dp = container?.let { getDeviceProfileMethod.invoke(it) }
            val profile = dp?.let { overviewProfileField.get(it) }
            profile?.let { topMarginPxField.getInt(it) } ?: 0
        } catch (_: Throwable) {
            0
        }
        taskView.pivotX = w * 0.5f
        taskView.pivotY = (h + topMargin) * 0.5f
    }

    private fun applyAlphaMultiplier(taskView: View, state: CardStackTransform) {
        val prev = applyingStackAlpha.get() == true
        applyingStackAlpha.set(true)
        try {
            taskView.alpha = (state.baseAlpha * state.alphaMultiplier).coerceIn(0f, 1f)
        } finally {
            applyingStackAlpha.set(prev)
        }
    }

    private fun controllerFor(recentsView: ViewGroup): ViewStackController =
        viewControllers.getOrPut(recentsView) { ViewStackController() }

    private fun transformFor(taskView: View): CardStackTransform =
        cardTransforms.getOrPut(taskView) { CardStackTransform() }
}
