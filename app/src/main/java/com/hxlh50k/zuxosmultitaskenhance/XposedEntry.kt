package com.hxlh50k.zuxosmultitaskenhance

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

class XposedEntry : XposedModule() {
    private val hookedPackages = HashSet<String>()

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        Log.i(HookUtils.TAG, "Module loaded in process: ${param.processName}")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage) return
        if (param.packageName != TARGET_PACKAGE) return
        if (!hookedPackages.add(param.packageName)) return

        Log.i(HookUtils.TAG, "Hooking $TARGET_PACKAGE")
        FallbackRecentsFixHook.install(this, param.classLoader)
        StackedRecentsHook.install(this, param.classLoader)
    }

    companion object {
        private const val TARGET_PACKAGE = "com.zui.launcher"
    }
}
