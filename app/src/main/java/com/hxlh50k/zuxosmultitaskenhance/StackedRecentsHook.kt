package com.hxlh50k.zuxosmultitaskenhance

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.PointF
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.PathInterpolator
import android.widget.TextView
import com.hxlh50k.zuxosmultitaskenhance.HookUtils.findClass
import com.hxlh50k.zuxosmultitaskenhance.HookUtils.findField
import com.hxlh50k.zuxosmultitaskenhance.HookUtils.findMethod
import com.hxlh50k.zuxosmultitaskenhance.HookUtils.intercept
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Consumer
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
        var lastLayout: MiuiStackLayout? = null
        var lastPrimaryScroll: Float = 0f
        var lastEffectiveBlend: Float = 0f
        var lastTaskCount: Int = 0
        var pendingDismissedView: View? = null
        var pendingReflowOldDepths: MutableMap<View, Float>? = null
        var awaitingReflowPreDraw: Boolean = false
        var reflowPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
        var reflowAnimator: ValueAnimator? = null
        var launchAnimating: Boolean = false
        var reloadDeferredDuringLaunch: Boolean = false
        var launchResetRunnable: Runnable? = null
    }

    private class CardStackTransform {
        var offsetX: Float = 0f
        var scale: Float = 1f
        var translationZ: Float = 0f
        var dimTint: Float = 0f
        var alphaMultiplier: Float = 1f
        var baseAlpha: Float = 1f
        var baseAlphaInitialized: Boolean = false
        var headerClipPx: Int = Int.MAX_VALUE
        var appliedHeaderClipPx: Int = Int.MIN_VALUE
        var appliedHeaderBlend: Float = -1f
        var appliedTitleWidth: Int = -1
        var rightMetaAlpha: Float = 1f
        var shadowElevation: Float = 0f
        var baseElevation: Float = -1f
        var hasNewer: Boolean = false
        var childIdx: Int = -1
        var lastEffectiveDepth: Float = 0f
        var reflowDepthOffset: Float = 0f
        var reflowInitialDelta: Float = 0f
        var applied: Boolean = false
    }

    private val viewControllers = WeakHashMap<ViewGroup, ViewStackController>()
    private val cardTransforms = WeakHashMap<View, CardStackTransform>()
    private val launchSimPivots = WeakHashMap<Any, PointF>()
    private val applyingStackAlpha = ThreadLocal.withInitial { false }
    private val applyingStackDim = ThreadLocal.withInitial { false }
    private val inStackApplyTx = ThreadLocal.withInitial { false }
    private val deferringGestureEndView = ThreadLocal<ViewGroup?>()
    private val deferredFinishRequested = ThreadLocal.withInitial { false }
    private val deferredRemoteAction = ThreadLocal<Any?>()
    private val stackEase = PathInterpolator(0.22f, 1.0f, 0.36f, 1.0f)
    private val clipRect = Rect()
    private var cachedIconResId: Int = -1

    // Resolved reflection handles
    private lateinit var taskViewClass: Class<*>
    private lateinit var desktopTaskViewClass: Class<*>
    private lateinit var taskThumbnailViewClass: Class<*>
    private lateinit var iconViewClass: Class<*>
    private lateinit var iconAppChipViewClass: Class<*>
    private lateinit var animatedFloatClass: Class<*>
    private lateinit var recentsViewClass: Class<*>
    private lateinit var fallbackRecentsViewClass: Class<*>
    private lateinit var pagedViewClass: Class<*>
    private lateinit var mContainerField: Field
    private lateinit var mModeOptionsViewField: Field
    private lateinit var mOverviewStateEnabledField: Field
    private lateinit var mOverviewModeSwitchAnimatingField: Field
    private lateinit var mAnimateOverviewModeFromToggleField: Field
    private lateinit var mTaskModalnessField: Field
    private lateinit var mIsRtlField: Field
    private lateinit var mPageSpacingField: Field
    private lateinit var mLastComputedTaskSizeField: Field
    private lateinit var mMovingTaskViewField: Field
    private lateinit var mUtilsField: Field
    private lateinit var mCurrentGestureEndTargetField: Field
    private lateinit var mRecentsAnimationControllerField: Field
    private lateinit var overviewShowHorizontalField: Field
    private lateinit var mDevicePropertiesField: Field
    private lateinit var isLandscapeField: Field
    private lateinit var overviewProfileField: Field
    private lateinit var topMarginPxField: Field
    private lateinit var dismissTranslationXField: Field
    private lateinit var taskResistanceTranslationXField: Field
    private lateinit var splitSelectTranslationXField: Field
    private lateinit var taskTitleField: Field
    private lateinit var taskLockViewField: Field
    private lateinit var taskDismissButtonField: Field
    private lateinit var simFullTaskSizeField: Field
    private lateinit var simRecentsViewScaleField: Field
    private lateinit var simRecentsViewScrollField: Field
    private lateinit var simTaskSecondaryTranslationField: Field
    private lateinit var simTaskGridTranslationXField: Field
    private lateinit var simTaskGridTranslationYField: Field
    private lateinit var animatedFloatValueField: Field
    private lateinit var gestureEndTargetRecents: Any

    private lateinit var getDeviceProfileMethod: Method
    private lateinit var showAsGridMethod: Method
    private lateinit var showAsHorizontalMethod: Method
    private lateinit var isSplitSelectionActiveMethod: Method
    private lateinit var isPageScrollsInitializedMethod: Method
    private lateinit var getScrollForPageMethod: Method
    private lateinit var getCurrentPageMethod: Method
    private lateinit var getNextPageMethod: Method
    private lateinit var setCurrentPageMethod: Method
    private lateinit var getRunningTaskViewMethod: Method
    private lateinit var getRunningTaskExpectedIndexMethod: Method
    private lateinit var setCurrentTaskMethod: Method
    private lateinit var cleanupRemoteTargetsMethod: Method
    private lateinit var finishRecentsAnimationMethod: Method
    private lateinit var switchToScreenshotMethod: Method
    private lateinit var runActionOnRemoteHandlesMethod: Method
    private lateinit var reloadIfNeededMethod: Method
    private lateinit var updateTaskSizeMethod: Method
    private lateinit var pendingAnimAddListenerMethod: Method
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
    private lateinit var taskGetThumbnailBoundsMethod: Method
    private lateinit var thumbnailUpdateTintAmountMethod: Method
    private lateinit var thumbnailGetScrimViewMethod: Method
    private lateinit var iconSetColorTintMethod: Method
    private lateinit var handleGetTaskViewSimulatorMethod: Method
    private lateinit var simGetFullScreenScaleMethod: Method

    @Volatile
    private var hooksInitialized = false

    fun install(framework: XposedInterface, classLoader: ClassLoader) {
        recentsViewClass = findClass("com.android.quickstep.views.RecentsView", classLoader)
        fallbackRecentsViewClass = findClass("com.android.quickstep.fallback.FallbackRecentsView", classLoader)
        pagedViewClass = findClass("com.android.launcher3.PagedView", classLoader)
        taskViewClass = findClass("com.android.quickstep.views.TaskView", classLoader)
        desktopTaskViewClass = findClass("com.android.quickstep.views.DesktopTaskView", classLoader)
        taskThumbnailViewClass = findClass("com.android.quickstep.task.thumbnail.TaskThumbnailView", classLoader)
        val taskThumbnailUiStateClass = findClass("com.android.quickstep.task.thumbnail.TaskThumbnailUiState", classLoader)
        iconViewClass = findClass("com.android.quickstep.views.IconView", classLoader)
        iconAppChipViewClass = findClass("com.android.quickstep.views.IconAppChipView", classLoader)
        animatedFloatClass = findClass("com.android.launcher3.anim.AnimatedFloat", classLoader)
        val taskViewUtilsClass = findClass("com.android.quickstep.TaskViewUtils", classLoader)
        val taskViewSimulatorClass = findClass("com.android.quickstep.util.TaskViewSimulator", classLoader)
        val remoteTargetHandleClass = findClass("com.android.quickstep.RemoteTargetGluer\$RemoteTargetHandle", classLoader)
        val pendingAnimationClass = findClass("com.android.launcher3.anim.PendingAnimation", classLoader)
        val groupedTaskInfoClass = findClass("com.android.wm.shell.shared.GroupedTaskInfo", classLoader)
        val recentsViewUtilsClass = findClass("com.android.quickstep.views.RecentsViewUtils", classLoader)
        val gestureEndTargetClass = findClass("com.android.quickstep.GestureState\$GestureEndTarget", classLoader)
        val modeOptionsClass = findClass("com.zui.quickstep.views.OverviewModeOptionsView", classLoader)
        val dismissUtilsClass = findClass("com.android.quickstep.views.RecentsDismissUtils", classLoader)
        val deviceProfileClass = findClass("com.android.launcher3.DeviceProfile", classLoader)
        val devicePropertiesClass = findClass("com.android.launcher3.deviceprofile.DeviceProperties", classLoader)
        val overviewProfileClass = findClass("com.android.launcher3.deviceprofile.OverviewProfile", classLoader)
        val activityContextClass = findClass("com.android.launcher3.views.ActivityContext", classLoader)
        val orientationHandlerClass = findClass("com.android.launcher3.touch.PagedOrientationHandler", classLoader)

        mContainerField = findField(recentsViewClass, "mContainer")
        mModeOptionsViewField = findField(recentsViewClass, "mModeOptionsView")
        mOverviewStateEnabledField = findField(recentsViewClass, "mOverviewStateEnabled")
        mOverviewModeSwitchAnimatingField = findField(recentsViewClass, "mOverviewModeSwitchAnimating")
        mAnimateOverviewModeFromToggleField = findField(recentsViewClass, "mAnimateOverviewModeFromToggle")
        mTaskModalnessField = findField(recentsViewClass, "mTaskModalness")
        mIsRtlField = findField(recentsViewClass, "mIsRtl")
        mPageSpacingField = findField(recentsViewClass, "mPageSpacing")
        mLastComputedTaskSizeField = findField(recentsViewClass, "mLastComputedTaskSize")
        mMovingTaskViewField = findField(recentsViewClass, "mMovingTaskView")
        mUtilsField = findField(recentsViewClass, "mUtils")
        mCurrentGestureEndTargetField = findField(recentsViewClass, "mCurrentGestureEndTarget")
        mRecentsAnimationControllerField = findField(recentsViewClass, "mRecentsAnimationController")
        overviewShowHorizontalField = findField(deviceProfileClass, "overviewShowHorizontal")
        mDevicePropertiesField = findField(deviceProfileClass, "mDeviceProperties")
        isLandscapeField = findField(devicePropertiesClass, "isLandscape")
        overviewProfileField = findField(deviceProfileClass, "overviewProfile")
        topMarginPxField = findField(overviewProfileClass, "overviewTaskThumbnailTopMarginPx")
        dismissTranslationXField = findField(taskViewClass, "dismissTranslationX")
        taskResistanceTranslationXField = findField(taskViewClass, "taskResistanceTranslationX")
        splitSelectTranslationXField = findField(taskViewClass, "splitSelectTranslationX")
        taskTitleField = findField(taskViewClass, "taskTitle")
        taskLockViewField = findField(taskViewClass, "taskLockView")
        taskDismissButtonField = findField(taskViewClass, "taskDismissButton")
        simFullTaskSizeField = findField(taskViewSimulatorClass, "mFullTaskSize")
        simRecentsViewScaleField = findField(taskViewSimulatorClass, "recentsViewScale")
        simRecentsViewScrollField = findField(taskViewSimulatorClass, "recentsViewScroll")
        simTaskSecondaryTranslationField = findField(taskViewSimulatorClass, "taskSecondaryTranslation")
        simTaskGridTranslationXField = findField(taskViewSimulatorClass, "taskGridTranslationX")
        simTaskGridTranslationYField = findField(taskViewSimulatorClass, "taskGridTranslationY")
        animatedFloatValueField = findField(animatedFloatClass, "value")
        gestureEndTargetRecents = findField(gestureEndTargetClass, "RECENTS").get(null)!!

        getDeviceProfileMethod = findMethod(activityContextClass, "getDeviceProfile")
        showAsGridMethod = findMethod(recentsViewClass, "showAsGrid")
        showAsHorizontalMethod = findMethod(recentsViewClass, "showAsHorizontal")
        isSplitSelectionActiveMethod = findMethod(recentsViewClass, "isSplitSelectionActive")
        isPageScrollsInitializedMethod = findMethod(recentsViewClass, "isPageScrollsInitialized")
        getScrollForPageMethod = findMethod(pagedViewClass, "getScrollForPage", Int::class.javaPrimitiveType!!)
        getCurrentPageMethod = findMethod(pagedViewClass, "getCurrentPage")
        getNextPageMethod = findMethod(pagedViewClass, "getNextPage")
        setCurrentPageMethod = findMethod(pagedViewClass, "setCurrentPage", Int::class.javaPrimitiveType!!)
        getRunningTaskViewMethod = findMethod(recentsViewClass, "getRunningTaskView")
        getRunningTaskExpectedIndexMethod = findMethod(recentsViewUtilsClass, "getRunningTaskExpectedIndex", taskViewClass)
        setCurrentTaskMethod = findMethod(recentsViewClass, "setCurrentTask", Int::class.javaPrimitiveType!!)
        cleanupRemoteTargetsMethod = findMethod(recentsViewClass, "cleanupRemoteTargets")
        finishRecentsAnimationMethod = findMethod(
            recentsViewClass,
            "finishRecentsAnimation",
            Boolean::class.javaPrimitiveType!!,
            Boolean::class.javaPrimitiveType!!,
            Runnable::class.java
        )
        switchToScreenshotMethod = findMethod(recentsViewClass, "switchToScreenshot", Runnable::class.java)
        runActionOnRemoteHandlesMethod = findMethod(recentsViewClass, "runActionOnRemoteHandles", Consumer::class.java)
        reloadIfNeededMethod = findMethod(recentsViewClass, "reloadIfNeeded")
        updateTaskSizeMethod = findMethod(recentsViewClass, "updateTaskSize")
        pendingAnimAddListenerMethod = findMethod(pendingAnimationClass, "addListener", Animator.AnimatorListener::class.java)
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
        taskGetThumbnailBoundsMethod = findMethod(
            taskViewClass,
            "getThumbnailBounds",
            Rect::class.java,
            Boolean::class.javaPrimitiveType!!
        )
        thumbnailUpdateTintAmountMethod = findMethod(
            taskThumbnailViewClass,
            "updateTintAmount",
            Float::class.javaPrimitiveType!!
        )
        thumbnailGetScrimViewMethod = findMethod(taskThumbnailViewClass, "getScrimView")
        iconSetColorTintMethod = findMethod(
            iconViewClass,
            "setIconColorTint",
            Int::class.javaPrimitiveType!!,
            Float::class.javaPrimitiveType!!
        )
        handleGetTaskViewSimulatorMethod = findMethod(remoteTargetHandleClass, "getTaskViewSimulator")
        simGetFullScreenScaleMethod = findMethod(taskViewSimulatorClass, "getFullScreenScale")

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

        // 2. On stock ZUX LauncherRecentsView only, disable Live Tile below Recents in stacked mode so
        //    older cards never paint over the running app. FallbackRecentsView already skips Live Tile natively.
        HookUtils.install("RecentsView.shouldSkipLiveTileForExternalDesktop") {
            val skipLiveTile = findMethod(recentsViewClass, "shouldSkipLiveTileForExternalDesktop", taskViewClass)
            framework.intercept(skipLiveTile) { chain ->
                val rv = chain.thisObject as? ViewGroup
                if (rv != null && !fallbackRecentsViewClass.isInstance(rv) && isStackedModeSelected(rv)) {
                    return@intercept true
                }
                chain.proceed()
            }
        }

        // 3. Smooth dismiss reflow in stacked mode:
        //    - Include ALL visible deck cards in the first dismiss reflow spring chain (so cards 2 & 3 glide together).
        //    - Skip ZUXOS's secondary grid-reflow pixel spring (captureGridReflowPositions) which fights nonlinear deck
        //      coordinates and caused a visible post-dismiss jolt.
        HookUtils.install("RecentsDismissUtils smooth stack reflow") {
            val dismissRecentsField = findField(dismissUtilsClass, "recentsView")

            val willBeVisible = findMethod(
                dismissUtilsClass,
                "willTaskBeVisibleAfterDismiss",
                taskViewClass,
                Int::class.javaPrimitiveType!!
            )
            framework.intercept(willBeVisible) { chain ->
                val utils = chain.thisObject
                val tv = chain.getArg(0) as? View
                val rv = utils?.let { dismissRecentsField.get(it) as? ViewGroup }
                if (rv != null && tv != null && isStackedModeSelected(rv) && !(showAsGridMethod.invoke(rv) as Boolean)) {
                    val idx = rv.indexOfChild(tv)
                    if (idx >= 0) {
                        val nextPage = getNextPageMethod.invoke(rv) as Int
                        val diff = idx - nextPage
                        if (diff >= -MiuiStackLayout.VISIBLE_NEWER && diff <= MiuiStackLayout.VISIBLE_BEHIND + 1) {
                            return@intercept true
                        }
                    }
                }
                chain.proceed()
            }

            val captureGridReflow = findMethod(dismissUtilsClass, "captureGridReflowPositions", taskViewClass)
            framework.intercept(captureGridReflow) { chain ->
                val utils = chain.thisObject
                val dismissedTv = chain.getArg(0) as? View
                val rv = utils?.let { dismissRecentsField.get(it) as? ViewGroup }
                if (rv != null && isStackedModeSelected(rv) && !(showAsGridMethod.invoke(rv) as Boolean)) {
                    captureDepthSnapshotForReflow(rv, dismissedTv)
                    return@intercept emptyMap<View, Any>()
                }
                chain.proceed()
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
                (chain.thisObject as? ViewGroup)?.let { rv ->
                    val c = viewControllers[rv]
                    if (c != null && c.awaitingReflowPreDraw) {
                        clearReflowPreDrawListener(rv, c)
                        c.awaitingReflowPreDraw = false
                    }
                    applyStackLayout(rv)
                }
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

        // 11. TaskView hooks: recompute card deck pose synchronously inside applyTranslationX so
        //     dismiss reflow springs never show a 1-frame stale-offset jolt.
        HookUtils.install("TaskView transform hooks") {
            framework.intercept(taskApplyTranslationXMethod) { chain ->
                val result = chain.proceed()
                val view = chain.thisObject as? View ?: return@intercept result
                val state = cardTransforms[view]
                if (state != null && state.applied) {
                    if (inStackApplyTx.get() != true) {
                        val parent = taskGetRecentsViewMethod.invoke(view) as? ViewGroup
                        val ctrl = parent?.let { viewControllers[it] }
                        val layout = ctrl?.lastLayout
                        if (parent != null && ctrl != null && layout != null && ctrl.lastEffectiveBlend > 0.001f) {
                            syncSingleCardFromCurrentTranslation(parent, ctrl, layout, view, state)
                        }
                    }
                    if (state.offsetX != 0f) {
                        view.translationX = view.translationX + state.offsetX
                    }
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
                if (state != null && state.applied && view.parent is ViewGroup) {
                    view.translationZ = state.translationZ
                    invokeApplyTranslationXInternal(view)
                    taskApplyScaleMethod.invoke(view)
                    applyColorTintInternal(view, state.dimTint)
                }
                result
            }

            val onRecycle = findMethod(taskViewClass, "onRecycle")
            framework.intercept(onRecycle) { chain ->
                val view = chain.thisObject as? View
                if (view != null) {
                    resetCardStateForRecycle(view)
                }
                chain.proceed()
            }

            framework.intercept(taskSetColorTintMethod) { chain ->
                val view = chain.thisObject as? View ?: return@intercept chain.proceed()
                if (applyingStackDim.get() == true) {
                    return@intercept chain.proceed()
                }
                val state = cardTransforms[view]
                if (state != null && state.applied && state.dimTint > 0.001f) {
                    val incoming = chain.getArg(0) as? Float ?: 0f
                    if (incoming < state.dimTint) {
                        return@intercept chain.proceed(arrayOf<Any>(state.dimTint, Color.BLACK))
                    }
                }
                chain.proceed()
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
                state.baseAlphaInitialized = true
                if (!state.applied && state.alphaMultiplier == 1f) {
                    return@intercept chain.proceed()
                }
                chain.proceed(arrayOf(incoming * state.alphaMultiplier))
            }
        }

        // 12. Align non-focused card launch animation with stacked visual bounds & remove raw parallax.
        HookUtils.install("Stacked non-focused card launch animation") {
            val initSims = findMethod(
                taskViewUtilsClass,
                "initTaskViewSimulatorsForRemoteTargetHandles",
                List::class.java,
                deviceProfileClass,
                recentsViewClass,
                taskViewClass,
                pendingAnimationClass
            )
            framework.intercept(initSims) { chain ->
                val result = chain.proceed()
                val handles = chain.getArg(0) as? List<*> ?: return@intercept result
                val rv = chain.getArg(2) as? ViewGroup ?: return@intercept result
                val tv = chain.getArg(3) as? View ?: return@intercept result
                val pendingAnim = chain.getArg(4)
                if (
                    isStackedModeSelected(rv) &&
                    !(showAsGridMethod.invoke(rv) as Boolean) &&
                    !desktopTaskViewClass.isInstance(tv)
                ) {
                    alignLaunchSimulatorsToStackedCard(handles, tv)
                    if (pendingAnim != null) {
                        beginLaunchReloadFreeze(rv, pendingAnim)
                    }
                }
                result
            }

            val setPivotOverride = findMethod(taskViewSimulatorClass, "setPivotOverride", PointF::class.java)
            framework.intercept(setPivotOverride) { chain ->
                val sim = chain.thisObject
                val incoming = chain.getArg(0) as? PointF
                if (sim != null) {
                    if (incoming == null) {
                        launchSimPivots.remove(sim)
                    } else {
                        val exact = launchSimPivots.remove(sim)
                        if (exact != null) {
                            return@intercept chain.proceed(arrayOf(exact))
                        }
                    }
                }
                chain.proceed()
            }

            val createAdjacentLaunchAnim = findMethod(
                recentsViewClass,
                "createAdjacentPageAnimForTaskLaunch",
                taskViewClass
            )
            framework.intercept(createAdjacentLaunchAnim) { chain ->
                val orig = chain.proceed() as? AnimatorSet ?: return@intercept null
                val rv = chain.thisObject as? ViewGroup ?: return@intercept orig
                val tv = chain.getArg(0) as? View ?: return@intercept orig
                if (!isStackedModeSelected(rv) || (showAsGridMethod.invoke(rv) as Boolean)) {
                    return@intercept orig
                }
                val idx = rv.indexOfChild(tv)
                val curPage = getCurrentPageMethod.invoke(rv) as Int
                if (idx < 0 || idx == curPage) {
                    return@intercept orig
                }
                // Strip AOSP raw TRANSLATION_X / SCALE parallax on TaskViews & running task handle
                // so the front card never flies across the stacked deck during non-focused launch.
                val clean = AnimatorSet()
                for (childAnim in orig.childAnimations) {
                    val target = (childAnim as? ObjectAnimator)?.target
                    if (target != null && (taskViewClass.isInstance(target) || animatedFloatClass.isInstance(target))) {
                        continue
                    }
                    clean.play(childAnim)
                }
                orig.listeners?.forEach { clean.addListener(it) }
                clean
            }
        }

        // 13. Eliminate entry-reorder flicker: place running task at front immediately in showCurrentTask
        //     before async applyLoadPlan arrives (~70ms later).
        HookUtils.install("RecentsView.showCurrentTask immediate front placement") {
            val showCurrentTask = findMethod(
                recentsViewClass,
                "showCurrentTask",
                groupedTaskInfoClass,
                String::class.java
            )
            framework.intercept(showCurrentTask) { chain ->
                val result = chain.proceed()
                val rv = chain.thisObject as? ViewGroup ?: return@intercept result
                if (isStackedModeSelected(rv) && !(showAsGridMethod.invoke(rv) as Boolean)) {
                    ensureRunningTaskAtExpectedPosition(rv)
                }
                result
            }
        }

        // 14. Eliminate LiveTile -> Snapshot transparent/black flicker at gesture end:
        //     Wait for switchToScreenshot + postFrameDrawn before finishing recents animation.
        HookUtils.install("RecentsView.onGestureAnimationEnd synchronized screenshot handoff") {
            val onGestureEnd = findMethod(recentsViewClass, "onGestureAnimationEnd")
            framework.intercept(onGestureEnd) { chain ->
                val rv = chain.thisObject as? ViewGroup
                val capturedController = rv?.let { mRecentsAnimationControllerField.get(it) }
                val runningTv = rv?.let { getRunningTaskViewMethod.invoke(it) as? View }
                val endTarget = rv?.let { mCurrentGestureEndTargetField.get(it) }
                val shouldSyncHandoff = rv != null &&
                    capturedController != null &&
                    runningTv != null &&
                    endTarget === gestureEndTargetRecents &&
                    isStackedModeSelected(rv) &&
                    !(showAsGridMethod.invoke(rv) as Boolean)

                if (!shouldSyncHandoff) {
                    return@intercept chain.proceed()
                }

                val prevView = deferringGestureEndView.get()
                val prevFinish = deferredFinishRequested.get()
                val prevAction = deferredRemoteAction.get()
                deferringGestureEndView.set(rv)
                deferredFinishRequested.set(false)
                deferredRemoteAction.set(null)
                val result = try {
                    chain.proceed()
                } finally {
                    deferringGestureEndView.set(prevView)
                }
                val needFinish = deferredFinishRequested.get() == true
                val remoteAction = deferredRemoteAction.get()
                deferredFinishRequested.set(prevFinish)
                deferredRemoteAction.set(prevAction)

                val finished = AtomicBoolean(false)
                val finishNow = Runnable {
                    if (!finished.compareAndSet(false, true)) return@Runnable
                    if (mRecentsAnimationControllerField.get(rv) === capturedController) {
                        if (needFinish) {
                            finishRecentsAnimationMethod.invoke(rv, false, false, null)
                        } else {
                            if (remoteAction != null) {
                                runCatching { runActionOnRemoteHandlesMethod.invoke(rv, remoteAction) }
                            }
                            setCurrentTaskMethod.invoke(rv, -1)
                            cleanupRemoteTargetsMethod.invoke(rv)
                        }
                    } else {
                        setCurrentTaskMethod.invoke(rv, -1)
                    }
                }
                runCatching {
                    switchToScreenshotMethod.invoke(rv, finishNow)
                    rv.postDelayed(finishNow, 250L)
                }.onFailure {
                    finishNow.run()
                }
                result
            }

            framework.intercept(setCurrentTaskMethod) { chain ->
                val rv = chain.thisObject as? ViewGroup
                val taskViewId = chain.getArg(0) as? Int
                if (rv != null && taskViewId == -1 && deferringGestureEndView.get() === rv) {
                    return@intercept null
                }
                chain.proceed()
            }

            framework.intercept(cleanupRemoteTargetsMethod) { chain ->
                val rv = chain.thisObject as? ViewGroup
                if (rv != null && deferringGestureEndView.get() === rv) {
                    return@intercept null
                }
                chain.proceed()
            }

            framework.intercept(finishRecentsAnimationMethod) { chain ->
                val rv = chain.thisObject as? ViewGroup
                if (rv != null && deferringGestureEndView.get() === rv) {
                    deferredFinishRequested.set(true)
                    return@intercept null
                }
                chain.proceed()
            }

            framework.intercept(runActionOnRemoteHandlesMethod) { chain ->
                val rv = chain.thisObject as? ViewGroup
                if (rv != null && deferringGestureEndView.get() === rv) {
                    deferredRemoteAction.set(chain.getArg(0))
                    return@intercept null
                }
                chain.proceed()
            }

            framework.intercept(switchToScreenshotMethod) { chain ->
                val rv = chain.thisObject as? ViewGroup
                if (rv != null && deferringGestureEndView.get() === rv) {
                    return@intercept null
                }
                chain.proceed()
            }
        }

        // 15. Freeze background task-list reload during the 336ms card launch animation so
        //     onTaskMovedToFront never reorders the stacked deck behind the expanding app.
        HookUtils.install("RecentsView launch reload freeze") {
            val noteLaunched = findMethod(recentsViewClass, "noteCardLaunchedTaskIds", IntArray::class.java)
            framework.intercept(noteLaunched) { chain ->
                val result = chain.proceed()
                val rv = chain.thisObject as? ViewGroup
                if (rv != null && isStackedModeSelected(rv) && !(showAsGridMethod.invoke(rv) as Boolean)) {
                    beginLaunchReloadFreeze(rv, null)
                }
                result
            }

            framework.intercept(reloadIfNeededMethod) { chain ->
                val rv = chain.thisObject as? ViewGroup
                val c = rv?.let { viewControllers[it] }
                if (c != null && c.launchAnimating) {
                    c.reloadDeferredDuringLaunch = true
                    return@intercept null
                }
                chain.proceed()
            }

            val doReload = findMethod(recentsViewClass, "doReloadIfNeeded")
            framework.intercept(doReload) { chain ->
                val rv = chain.thisObject as? ViewGroup
                val c = rv?.let { viewControllers[it] }
                if (c != null && c.launchAnimating) {
                    c.reloadDeferredDuringLaunch = true
                    return@intercept null
                }
                chain.proceed()
            }

            val resetMethod = findMethod(recentsViewClass, "reset")
            framework.intercept(resetMethod) { chain ->
                (chain.thisObject as? ViewGroup)?.let { endLaunchReloadFreeze(it, triggerDeferred = false) }
                chain.proceed()
            }

            val onGestureStart = findMethod(recentsViewClass, "onGestureAnimationStart", groupedTaskInfoClass)
            framework.intercept(onGestureStart) { chain ->
                (chain.thisObject as? ViewGroup)?.let { endLaunchReloadFreeze(it, triggerDeferred = false) }
                chain.proceed()
            }
        }

        // 16. Preserve stacked depth dim & alpha when TaskThumbnailView.setState() calls resetViews()
        //     (which resets scrimView.alpha=0 and snapshot.alpha=1) or IconView.setDrawable() replaces
        //     the icon drawable during Recents entry — eliminating the bright->dark jump at gesture end.
        HookUtils.install("TaskThumbnailView/IconView stack tint preservation") {
            val thumbnailSetState = findMethod(
                taskThumbnailViewClass,
                "setState",
                taskThumbnailUiStateClass,
                Integer::class.javaObjectType
            )
            framework.intercept(thumbnailSetState) { chain ->
                val result = chain.proceed()
                val thumbnailView = chain.thisObject as? View ?: return@intercept result
                val taskView = findOwningTaskView(thumbnailView) ?: return@intercept result
                val state = cardTransforms[taskView]
                if (state != null && state.applied) {
                    if (state.dimTint > 0.001f) {
                        thumbnailUpdateTintAmountMethod.invoke(thumbnailView, state.dimTint)
                    }
                    val targetAlpha = taskView.alpha
                    if (abs(thumbnailView.alpha - targetAlpha) > 0.005f) {
                        thumbnailView.alpha = targetAlpha
                    }
                }
                result
            }

            val iconSetDrawable = findMethod(iconViewClass, "setDrawable", Drawable::class.java)
            framework.intercept(iconSetDrawable) { chain ->
                val result = chain.proceed()
                if (chain.getArg(0) == null) return@intercept result
                val iconView = chain.thisObject as? View ?: return@intercept result
                if (iconAppChipViewClass.isInstance(iconView.parent)) return@intercept result
                val taskView = findOwningTaskView(iconView) ?: return@intercept result
                val state = cardTransforms[taskView]
                if (state != null && state.applied && state.dimTint > 0.001f) {
                    iconSetColorTintMethod.invoke(iconView, Color.BLACK, state.dimTint)
                }
                result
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
        val targetBlend = if (stacked) 1f else 0f
        controller.stackBlend = targetBlend
        if (targetBlend == 0f && controller.wasActive) {
            clearStackOnAllTasks(recentsView, restorePivots = !stacked)
            setStackDrawingOrder(recentsView, controller, false)
            controller.wasActive = false
        } else if (targetBlend > 0f) {
            setStackDrawingOrder(recentsView, controller, true)
            updateAllTaskPivots(recentsView)
        } else {
            setStackDrawingOrder(recentsView, controller, false)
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
                if (showAsGridMethod.invoke(recentsView) as Boolean) {
                    resetOverviewModeMethod.invoke(recentsView, true)
                }
                setStackDrawingOrder(recentsView, controller, true)
                updateAllTaskPivots(recentsView)
                if (overviewEnabled) {
                    animateStackBlend(recentsView, controller, 1f, durationMs = 300L)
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
        val stackedSelected = OverviewModeStore.isStacked(OverviewModeStore.current(recentsView.context))

        val animRunning = controller.blendAnimator?.isRunning == true
        if (!animRunning) {
            val desired = if (stackedSelected) 1f else 0f
            if (controller.stackBlend != desired) {
                controller.stackBlend = desired
            }
        }

        val modalness = mTaskModalnessField.getFloat(recentsView).coerceIn(0f, 1f)

        // Because focusEdge == naturalFocusEdge (identity transform at depth=0), we keep stackBlend
        // active from frame 1 of swipe-up entry (no single-row -> stack stutter!).
        val effectiveBlend = if (
            showAsGrid || !showAsHorizontal || splitActive || modeSwitchAnimating
        ) {
            0f
        } else {
            controller.stackBlend * (1f - modalness)
        }

        if (effectiveBlend <= 0.001f) {
            controller.lastLayout = null
            controller.lastEffectiveBlend = 0f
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

        controller.lastLayout = layout
        controller.lastPrimaryScroll = primaryScroll
        controller.lastEffectiveBlend = effectiveBlend
        controller.lastTaskCount = taskCount

        setStackDrawingOrder(recentsView, controller, true)
        if (recentsView.clipChildren) recentsView.clipChildren = false
        if (recentsView.clipToPadding) recentsView.clipToPadding = false

        val wasActiveBefore = controller.wasActive
        controller.wasActive = true

        // Consume pending reflow snapshot ONLY after updateTaskSize + updateScrollSynchronously +
        // setCurrentPage + onLayout have all completed (triggered on pre-draw / dispatchDraw).
        val pendingDepths = controller.pendingReflowOldDepths
        val dismissedView = controller.pendingDismissedView
        if (
            pendingDepths != null &&
            !controller.awaitingReflowPreDraw &&
            (dismissedView == null || recentsView.indexOfChild(dismissedView) < 0)
        ) {
            controller.pendingReflowOldDepths = null
            controller.pendingDismissedView = null
            startDepthReflowAnimation(recentsView, controller, layout, primaryScroll, pendingDepths)
        }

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
            val resistanceTx = taskResistanceTranslationXField.getFloat(child)
            val splitTx = splitSelectTranslationXField.getFloat(child)
            val persistentTx = (taskGetPersistentTranslationXMethod.invoke(child) as Float)

            val state = transformFor(child)
            if (!state.baseAlphaInitialized) {
                state.baseAlpha = child.alpha
                state.baseAlphaInitialized = true
            }

            // Exclude taskOffsetTranslationX from depth so ADJACENT_PAGE_HORIZONTAL_OFFSET smoothly
            // slides the entire deck in/out from offscreen during swipe-up entry instead of clamping at edge2.
            val stripOffset = (pageScroll - primaryScroll) +
                dismissTx + resistanceTx + splitTx + persistentTx
            val baseDepth = layout.depth(stripOffset)
            val depth = baseDepth + state.reflowDepthOffset
            state.lastEffectiveDepth = depth

            val newOffsetX = layout.translationX(baseDepth, depth) * effectiveBlend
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

            val offsetChanged = abs(newOffsetX - state.offsetX) > 0.05f || !state.applied
            val scaleChanged = abs(newScale - state.scale) > 0.0005f || !state.applied
            val dimChanged = abs(newDim - state.dimTint) > 0.005f || !state.applied || hasScrimAlphaDrift(child, newDim)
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
            state.hasNewer = hasNewer
            state.childIdx = childIdx
            state.applied = true

            // Strictly enforce each card's immutable Z layer every frame against any external overwrite.
            if (abs(child.translationZ - newZ) > 0.01f) child.translationZ = newZ
            if (offsetChanged) invokeApplyTranslationXInternal(child)
            if (scaleChanged) taskApplyScaleMethod.invoke(child)
            if (dimChanged) applyColorTintInternal(child, newDim)
            if (alphaChanged) applyAlphaMultiplier(child, state)
            applyHeaderClipIfChanged(child, state, newHeaderClipPx, effectiveBlend, density)
            if (shadowChanged) applySnapshotShadow(child, state, newShadow)

            val beingDismissed = taskIsBeingDismissedMethod.invoke(child) as Boolean
            if (!beingDismissed) {
                hasNewer = true
            }
            taskIdx++
        }
    }

    private fun captureDepthSnapshotForReflow(recentsView: ViewGroup, dismissedTaskView: View?) {
        val controller = controllerFor(recentsView)
        val snapshot = HashMap<View, Float>(recentsView.childCount)
        for (i in 0 until recentsView.childCount) {
            val child = recentsView.getChildAt(i) ?: continue
            if (!taskViewClass.isInstance(child) || child === dismissedTaskView) continue
            val st = cardTransforms[child] ?: continue
            if (st.applied) {
                snapshot[child] = st.lastEffectiveDepth
            }
        }
        controller.reflowAnimator?.cancel()
        controller.reflowAnimator = null
        clearReflowPreDrawListener(recentsView, controller)
        if (snapshot.isEmpty()) {
            controller.pendingDismissedView = null
            controller.pendingReflowOldDepths = null
            controller.awaitingReflowPreDraw = false
            return
        }
        controller.pendingDismissedView = dismissedTaskView
        controller.pendingReflowOldDepths = snapshot
        controller.awaitingReflowPreDraw = true

        val vto = recentsView.viewTreeObserver
        if (vto.isAlive) {
            val listener = object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    clearReflowPreDrawListener(recentsView, controller)
                    controller.awaitingReflowPreDraw = false
                    applyStackLayout(recentsView)
                    return true
                }
            }
            controller.reflowPreDrawListener = listener
            vto.addOnPreDrawListener(listener)
        }
    }

    private fun clearReflowPreDrawListener(recentsView: ViewGroup, controller: ViewStackController) {
        val existing = controller.reflowPreDrawListener ?: return
        controller.reflowPreDrawListener = null
        val vto = recentsView.viewTreeObserver
        if (vto.isAlive) {
            vto.removeOnPreDrawListener(existing)
        }
    }

    private fun startDepthReflowAnimation(
        recentsView: ViewGroup,
        controller: ViewStackController,
        layout: MiuiStackLayout,
        primaryScroll: Float,
        oldDepths: Map<View, Float>
    ) {
        controller.reflowAnimator?.cancel()
        controller.reflowAnimator = null

        val animatedCards = ArrayList<Pair<View, CardStackTransform>>()
        for (childIdx in 0 until recentsView.childCount) {
            val child = recentsView.getChildAt(childIdx) ?: continue
            if (!taskViewClass.isInstance(child)) continue
            val state = transformFor(child)
            val oldDepth = oldDepths[child]
            if (oldDepth == null) {
                state.reflowDepthOffset = 0f
                state.reflowInitialDelta = 0f
                continue
            }
            val pageScroll = (getScrollForPageMethod.invoke(recentsView, childIdx) as Int).toFloat()
            val dismissTx = dismissTranslationXField.getFloat(child)
            val resistanceTx = taskResistanceTranslationXField.getFloat(child)
            val splitTx = splitSelectTranslationXField.getFloat(child)
            val persistentTx = (taskGetPersistentTranslationXMethod.invoke(child) as Float)
            val stripOffset = (pageScroll - primaryScroll) + dismissTx + resistanceTx + splitTx + persistentTx
            val newBaseDepth = layout.depth(stripOffset)
            val delta = (oldDepth - newBaseDepth).coerceIn(-1.5f, 1.5f)
            if (abs(delta) > 0.005f) {
                state.reflowInitialDelta = delta
                state.reflowDepthOffset = delta
                animatedCards.add(child to state)
            } else {
                state.reflowInitialDelta = 0f
                state.reflowDepthOffset = 0f
            }
        }

        if (animatedCards.isEmpty()) return

        val animator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = 320L
            interpolator = stackEase
            var cancelled = false
            addUpdateListener { anim ->
                val remaining = anim.animatedValue as Float
                for ((_, st) in animatedCards) {
                    st.reflowDepthOffset = st.reflowInitialDelta * remaining
                }
                applyStackLayout(recentsView)
                recentsView.invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (controller.reflowAnimator === animation) {
                        controller.reflowAnimator = null
                    }
                    if (!cancelled) {
                        for ((_, st) in animatedCards) {
                            st.reflowDepthOffset = 0f
                            st.reflowInitialDelta = 0f
                        }
                        applyStackLayout(recentsView)
                        recentsView.invalidate()
                    }
                }
            })
        }
        controller.reflowAnimator = animator
        animator.start()
    }

    /**
     * Synchronously updates a single card's deck offset/scale/dim/header whenever a dismiss spring
     * mutates dismissTranslationX between layout frames, preventing 1-frame stale-offset jolt.
     */
    private fun syncSingleCardFromCurrentTranslation(
        recentsView: ViewGroup,
        controller: ViewStackController,
        layout: MiuiStackLayout,
        child: View,
        state: CardStackTransform
    ) {
        if (!(isPageScrollsInitializedMethod.invoke(recentsView) as Boolean)) return
        val childIdx = recentsView.indexOfChild(child)
        if (childIdx < 0) return

        val blend = controller.lastEffectiveBlend
        val orientationHandler = getPagedOrientationHandlerMethod.invoke(recentsView) ?: return
        val primaryScroll = (getPrimaryScrollMethod.invoke(orientationHandler, recentsView) as Int).toFloat()
        val pageScroll = (getScrollForPageMethod.invoke(recentsView, childIdx) as Int).toFloat()
        val dismissTx = dismissTranslationXField.getFloat(child)
        val resistanceTx = taskResistanceTranslationXField.getFloat(child)
        val splitTx = splitSelectTranslationXField.getFloat(child)
        val persistentTx = (taskGetPersistentTranslationXMethod.invoke(child) as Float)

        val stripOffset = (pageScroll - primaryScroll) +
            dismissTx + resistanceTx + splitTx + persistentTx
        val baseDepth = layout.depth(stripOffset)
        val depth = baseDepth + state.reflowDepthOffset
        state.lastEffectiveDepth = depth

        val newOffsetX = layout.translationX(baseDepth, depth) * blend
        val newScale = 1f + (layout.scale(depth) - 1f) * blend
        val newDim = layout.dim(depth) * blend
        val newAlphaMult = 1f + (layout.cardAlpha(depth) - 1f) * blend
        val newHeaderClipPx = if (state.hasNewer && blend > 0.25f) {
            layout.headerStripPx(depth).toInt()
        } else {
            Int.MAX_VALUE
        }

        val scaleChanged = abs(newScale - state.scale) > 0.0005f
        val dimChanged = abs(newDim - state.dimTint) > 0.005f || hasScrimAlphaDrift(child, newDim)
        val alphaChanged = abs(newAlphaMult - state.alphaMultiplier) > 0.005f

        state.offsetX = newOffsetX
        state.scale = newScale
        state.dimTint = newDim
        state.alphaMultiplier = newAlphaMult
        state.headerClipPx = newHeaderClipPx

        if (scaleChanged) taskApplyScaleMethod.invoke(child)
        if (dimChanged) applyColorTintInternal(child, newDim)
        if (alphaChanged) applyAlphaMultiplier(child, state)
        applyHeaderClipIfChanged(child, state, newHeaderClipPx, blend, recentsView.resources.displayMetrics.density)
    }

    private fun findOwningTaskView(view: View): View? {
        var cur = view.parent
        while (cur is View) {
            if (taskViewClass.isInstance(cur)) return cur
            cur = cur.parent
        }
        return null
    }

    private fun hasScrimAlphaDrift(taskView: View, targetDim: Float): Boolean {
        if (targetDim <= 0.005f) return false
        val snapshots = runCatching { taskGetSnapshotViewsMethod.invoke(taskView) as? Array<*> }.getOrNull() ?: return false
        for (item in snapshots) {
            val v = item as? View ?: continue
            if (!taskThumbnailViewClass.isInstance(v)) continue
            val scrim = runCatching { thumbnailGetScrimViewMethod.invoke(v) as? View }.getOrNull() ?: continue
            if (scrim.alpha + 0.005f < targetDim) return true
        }
        return false
    }

    private fun invokeApplyTranslationXInternal(child: View) {
        val prev = inStackApplyTx.get() == true
        inStackApplyTx.set(true)
        try {
            taskApplyTranslationXMethod.invoke(child)
        } finally {
            inStackApplyTx.set(prev)
        }
    }

    private fun applyColorTintInternal(child: View, dimTint: Float) {
        val prev = applyingStackDim.get() == true
        applyingStackDim.set(true)
        try {
            taskSetColorTintMethod.invoke(child, dimTint, Color.BLACK)
        } finally {
            applyingStackDim.set(prev)
        }
    }

    /**
     * Maps each launch TaskViewSimulator directly from the tapped card's actual visual bounds
     * in the stacked deck (including stacked offsetX and depth scale) to exact fullscreen [0, 0, W, H],
     * eliminating the left-half-screen expansion and final fullscreen snap.
     */
    private fun alignLaunchSimulatorsToStackedCard(handles: List<*>, taskView: View) {
        val thumbBounds = Rect()
        taskGetThumbnailBoundsMethod.invoke(taskView, thumbBounds, true)
        val wVis = thumbBounds.width().toFloat()
        val hVis = thumbBounds.height().toFloat()
        if (wVis <= 0f || hVis <= 0f) return

        for (handle in handles) {
            if (handle == null) continue
            val sim = handleGetTaskViewSimulatorMethod.invoke(handle) ?: continue
            val fullTaskSize = simFullTaskSizeField.get(sim) as? Rect ?: continue
            val w0 = fullTaskSize.width().toFloat()
            val h0 = fullTaskSize.height().toFloat()
            if (w0 <= 0f || h0 <= 0f) continue

            val fullScale = simGetFullScreenScaleMethod.invoke(sim) as Float
            val s0 = (wVis / w0).coerceIn(0.3f, 1.5f)
            if (fullScale <= s0 + 0.01f) continue

            val px = thumbBounds.left * fullScale / (fullScale - s0)
            val py = thumbBounds.top * fullScale / (fullScale - s0)
            val dx = px * (1f - 1f / fullScale) - fullTaskSize.left
            val dy = py * (1f - 1f / fullScale) - fullTaskSize.top

            animatedFloatValueField.setFloat(simRecentsViewScrollField.get(sim), 0f)
            animatedFloatValueField.setFloat(simTaskSecondaryTranslationField.get(sim), 0f)
            animatedFloatValueField.setFloat(simTaskGridTranslationXField.get(sim), dx)
            animatedFloatValueField.setFloat(simTaskGridTranslationYField.get(sim), dy)
            animatedFloatValueField.setFloat(simRecentsViewScaleField.get(sim), s0)
            launchSimPivots[sim] = PointF(px, py)
        }
    }

    private fun beginLaunchReloadFreeze(recentsView: ViewGroup, pendingAnimation: Any?) {
        val controller = controllerFor(recentsView)
        controller.launchAnimating = true
        controller.launchResetRunnable?.let { recentsView.removeCallbacks(it) }
        val timeout = Runnable { endLaunchReloadFreeze(recentsView, triggerDeferred = true) }
        controller.launchResetRunnable = timeout
        recentsView.postDelayed(timeout, 600L)

        if (pendingAnimation != null) {
            runCatching {
                pendingAnimAddListenerMethod.invoke(
                    pendingAnimation,
                    object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            endLaunchReloadFreeze(recentsView, triggerDeferred = false)
                        }

                        override fun onAnimationCancel(animation: Animator) {
                            endLaunchReloadFreeze(recentsView, triggerDeferred = true)
                        }
                    }
                )
            }
        }
    }

    private fun endLaunchReloadFreeze(recentsView: ViewGroup, triggerDeferred: Boolean) {
        val controller = viewControllers[recentsView] ?: return
        controller.launchResetRunnable?.let { recentsView.removeCallbacks(it) }
        controller.launchResetRunnable = null
        val hadDeferred = controller.reloadDeferredDuringLaunch
        controller.launchAnimating = false
        controller.reloadDeferredDuringLaunch = false
        if (triggerDeferred && hadDeferred && mOverviewStateEnabledField.getBoolean(recentsView)) {
            runCatching { reloadIfNeededMethod.invoke(recentsView) }
        }
    }

    private fun ensureRunningTaskAtExpectedPosition(recentsView: ViewGroup) {
        val runningTv = getRunningTaskViewMethod.invoke(recentsView) as? View ?: return
        val curIdx = recentsView.indexOfChild(runningTv)
        if (curIdx < 0) return
        val utils = mUtilsField.get(recentsView) ?: return
        val expectedIdx = getRunningTaskExpectedIndexMethod.invoke(utils, runningTv) as Int
        if (expectedIdx < 0 || expectedIdx >= recentsView.childCount || expectedIdx == curIdx) return

        mMovingTaskViewField.set(recentsView, runningTv)
        try {
            recentsView.removeView(runningTv)
        } finally {
            mMovingTaskViewField.set(recentsView, null)
        }
        recentsView.addView(runningTv, expectedIdx)
        setCurrentPageMethod.invoke(recentsView, expectedIdx)
        val mw = recentsView.measuredWidth
        val mh = recentsView.measuredHeight
        if (mw > 0 && mh > 0) {
            recentsView.measure(
                View.MeasureSpec.makeMeasureSpec(mw, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(mh, View.MeasureSpec.EXACTLY)
            )
            recentsView.layout(recentsView.left, recentsView.top, recentsView.right, recentsView.bottom)
        }
        updateTaskSizeMethod.invoke(recentsView)
        if (isPageScrollsInitializedMethod.invoke(recentsView) as Boolean) {
            updateCurrentPageScrollMethod.invoke(recentsView)
        }
        applyStackLayout(recentsView)
    }

    private fun resetCardStateForRecycle(taskView: View) {
        val state = cardTransforms.remove(taskView) ?: return
        val density = taskView.resources.displayMetrics.density
        state.applied = false
        state.offsetX = 0f
        state.scale = 1f
        state.translationZ = 0f
        state.dimTint = 0f
        state.alphaMultiplier = 1f
        state.reflowDepthOffset = 0f
        state.reflowInitialDelta = 0f
        taskView.translationZ = 0f
        applyHeaderClip(taskView, Int.MAX_VALUE, 0f, density)
        restoreSnapshotShadow(taskView, state)
    }

    private fun clearStackOnAllTasks(recentsView: ViewGroup, restorePivots: Boolean) {
        val controller = viewControllers[recentsView]
        controller?.let {
            it.reflowAnimator?.cancel()
            it.reflowAnimator = null
            clearReflowPreDrawListener(recentsView, it)
            it.pendingReflowOldDepths = null
            it.pendingDismissedView = null
            it.awaitingReflowPreDraw = false
        }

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
            state.appliedHeaderClipPx = Int.MIN_VALUE
            state.appliedHeaderBlend = -1f
            state.appliedTitleWidth = -1
            state.rightMetaAlpha = 1f
            state.shadowElevation = 0f
            state.reflowDepthOffset = 0f
            state.reflowInitialDelta = 0f
            state.applied = false

            child.translationZ = 0f
            invokeApplyTranslationXInternal(child)
            taskApplyScaleMethod.invoke(child)
            applyColorTintInternal(child, 0f)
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

    private fun applyHeaderClipIfChanged(
        taskView: View,
        state: CardStackTransform,
        stripPx: Int,
        blend: Float,
        density: Float
    ) {
        val titleWidth = (taskTitleField.get(taskView) as? View)?.width ?: -1
        if (
            state.appliedHeaderClipPx == stripPx &&
            abs(state.appliedHeaderBlend - blend) <= 0.005f &&
            state.appliedTitleWidth == titleWidth
        ) {
            return
        }
        state.appliedHeaderClipPx = stripPx
        state.appliedHeaderBlend = blend
        state.appliedTitleWidth = titleWidth
        applyHeaderClip(taskView, stripPx, blend, density)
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
                if (title.getClipBounds(clipRect)) title.clipBounds = null
            } else {
                val clipRight = (stripPx - title.left - margin).coerceAtLeast(0)
                clipRect.set(0, -margin, clipRight, title.height + margin)
                title.clipBounds = clipRect
            }
        }

        if (cachedIconResId < 0) {
            cachedIconResId = taskView.resources.getIdentifier("icon", "id", taskView.context.packageName)
        }
        val iconId = cachedIconResId
        if (iconId != 0) {
            val icon = taskView.findViewById<View>(iconId)
            if (icon != null) {
                if (stripPx == Int.MAX_VALUE || stripPx >= icon.right + margin) {
                    if (icon.getClipBounds(clipRect)) icon.clipBounds = null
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
