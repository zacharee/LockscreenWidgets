package tk.zwander.common.util

import android.app.IServiceConnection
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.view.inputmethod.InputMethodManager
import android.widget.RemoteViews
import com.android.internal.widget.IRemoteViewsFactory
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

private fun findMethod(clazz: Class<*>, name: String, vararg params: Class<*>): Method? {
    return try {
        clazz.getMethod(name, *params)
    } catch (_: NoSuchMethodException) {
        null
    }
}

// Unwrap the reflection exception so the real one is thrown.
private fun Method.invokeUnwrapped(target: Any?, vararg args: Any?): Any? {
    try {
        return invoke(target, *args)
    } catch (e: InvocationTargetException) {
        throw e.cause ?: e
    }
}

/**
 * The old RemoteViewsService API was removed in API 37.2 so it can't be used directly
 * anymore. For old Android versions, everything is called reflectively. For 37.2 and later,
 * all old services are adapted to remote collections by the framework, which the widget
 * stack can proxy on its own.
 */
object LegacyRemoteViewsFactoryCompat {
    private val onDataSetChanged by lazy { findMethod(IRemoteViewsFactory::class.java, "onDataSetChanged") }
    private val onDataSetChangedAsync by lazy { findMethod(IRemoteViewsFactory::class.java, "onDataSetChangedAsync") }
    private val getCount by lazy { findMethod(IRemoteViewsFactory::class.java, "getCount") }
    private val getViewAt by lazy { findMethod(IRemoteViewsFactory::class.java, "getViewAt", Int::class.java) }
    private val getLoadingView by lazy { findMethod(IRemoteViewsFactory::class.java, "getLoadingView") }
    private val getViewTypeCount by lazy { findMethod(IRemoteViewsFactory::class.java, "getViewTypeCount") }
    private val getItemId by lazy { findMethod(IRemoteViewsFactory::class.java, "getItemId", Int::class.java) }
    private val hasStableIds by lazy { findMethod(IRemoteViewsFactory::class.java, "hasStableIds") }

    fun onDataSetChanged(factory: IRemoteViewsFactory): Boolean {
        val method = onDataSetChanged ?: return false
        method.invokeUnwrapped(factory)
        return true
    }

    fun onDataSetChangedAsync(factory: IRemoteViewsFactory): Boolean {
        val method = onDataSetChangedAsync ?: return false
        method.invokeUnwrapped(factory)
        return true
    }

    fun getCount(factory: IRemoteViewsFactory): Int =
        getCount?.invokeUnwrapped(factory) as? Int ?: 0

    fun getViewAt(factory: IRemoteViewsFactory, position: Int): RemoteViews? =
        getViewAt?.invokeUnwrapped(factory, position) as? RemoteViews

    fun getLoadingView(factory: IRemoteViewsFactory): RemoteViews? =
        getLoadingView?.invokeUnwrapped(factory) as? RemoteViews

    fun getViewTypeCount(factory: IRemoteViewsFactory): Int =
        getViewTypeCount?.invokeUnwrapped(factory) as? Int ?: 1

    fun getItemId(factory: IRemoteViewsFactory, position: Int): Long =
        getItemId?.invokeUnwrapped(factory, position) as? Long ?: 0L

    fun hasStableIds(factory: IRemoteViewsFactory): Boolean =
        hasStableIds?.invokeUnwrapped(factory) as? Boolean == true
}

private val bindRemoteViewsServiceMethod by lazy {
    findMethod(
        AppWidgetManager::class.java,
        "bindRemoteViewsService",
        Context::class.java,
        Int::class.java,
        Intent::class.java,
        IServiceConnection::class.java,
        Int::class.java,
    )
}

fun AppWidgetManager.bindRemoteViewsServiceCompat(
    context: Context,
    appWidgetId: Int,
    intent: Intent,
    connection: IServiceConnection,
    flags: Int,
): Boolean {
    val method = bindRemoteViewsServiceMethod
        ?: throw NoSuchMethodException("AppWidgetManager.bindRemoteViewsService() isn't available on this Android version")

    return method.invokeUnwrapped(this, context, appWidgetId, intent, connection, flags) as Boolean
}

private val getInputMethodWindowVisibleHeightMethod by lazy {
    findMethod(InputMethodManager::class.java, "getInputMethodWindowVisibleHeight")
}

// This was finally removed in 37.2, but it's only actually called below 30.
fun InputMethodManager.getInputMethodWindowVisibleHeightCompat(): Int {
    val method = getInputMethodWindowVisibleHeightMethod ?: return 0

    return method.invokeUnwrapped(this) as Int
}
