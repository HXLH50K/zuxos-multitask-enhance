package com.hxlh50k.zuxosmultitaskenhance

import android.util.Log
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.Method

internal object HookUtils {
    const val TAG = "ZuxosMultitaskEnhance"

    fun XposedInterface.intercept(
        executable: Executable,
        callback: (XposedInterface.Chain) -> Any?
    ): XposedInterface.HookHandle =
        hook(executable).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(callback)

    inline fun install(feature: String, block: () -> Unit) {
        try {
            block()
            Log.i(TAG, "Installed hook: $feature")
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to install hook: $feature", t)
        }
    }

    fun findClass(name: String, classLoader: ClassLoader): Class<*> =
        Class.forName(name, false, classLoader)

    fun findMethod(clazz: Class<*>, name: String, vararg paramTypes: Class<*>): Method {
        var cur: Class<*>? = clazz
        while (cur != null) {
            try {
                return cur.getDeclaredMethod(name, *paramTypes).apply { isAccessible = true }
            } catch (_: NoSuchMethodException) {
                cur = cur.superclass
            }
        }
        throw NoSuchMethodException("${clazz.name}#$name(${paramTypes.joinToString { it.simpleName }})")
    }

    fun findField(clazz: Class<*>, name: String): Field {
        var cur: Class<*>? = clazz
        while (cur != null) {
            try {
                return cur.getDeclaredField(name).apply { isAccessible = true }
            } catch (_: NoSuchFieldException) {
                cur = cur.superclass
            }
        }
        throw NoSuchFieldException("${clazz.name}#$name")
    }
}
