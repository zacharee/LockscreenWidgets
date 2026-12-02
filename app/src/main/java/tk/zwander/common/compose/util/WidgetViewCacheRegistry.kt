package tk.zwander.common.compose.util

import android.annotation.SuppressLint
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.content.Context.CONTEXT_INCLUDE_CODE
import android.os.Looper
import dev.zwander.lswinterconnect.safeApplicationContext
import kotlinx.atomicfu.atomic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import tk.zwander.common.host.widgetHostCompat
import tk.zwander.common.util.*
import tk.zwander.lockscreenwidgets.App
import java.util.concurrent.ConcurrentHashMap

val Context.widgetViewCacheRegistry: WidgetViewCacheRegistry
    get() = WidgetViewCacheRegistry.getInstance(this)

class WidgetViewCacheRegistry private constructor(@Suppress("unused") private val context: Context) : CoroutineScope by App.scope {
    companion object {
        @SuppressLint("StaticFieldLeak")
        private var instance: WidgetViewCacheRegistry? = null

        @Synchronized
        fun getInstance(context: Context): WidgetViewCacheRegistry {
            return instance ?: WidgetViewCacheRegistry(context.safeApplicationContext).also {
                instance = it
            }
        }
    }

    private val cachedViews = ConcurrentHashMap<Int, AppWidgetHostView>()
    private val isListening = atomic(false)

    fun getOrCreateView(context: Context, appWidgetId: Int, appWidget: AppWidgetProviderInfo): AppWidgetHostView {
        startListeningIfNeeded()
        context.appWidgetInfoCache[appWidgetId] = appWidget

        return cachedViews.getOrPut(appWidgetId) {
            val widgetContext = try {
                RemoteViewsLayoutInflaterContext(
                    context.safeApplicationContext.createContextAsUser(
                        appWidget.profile,
                        CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY,
                    ).themedContext.createApplicationContext(
                        appWidget.providerInfo.applicationInfo,
                        CONTEXT_INCLUDE_CODE or Context.CONTEXT_IGNORE_SECURITY,
                    ),
                    appWidgetId,
                )
            } catch (e: Throwable) {
                context.logUtils.debugLog(
                    "Unable to create application context for " +
                            "${appWidget.providerInfo.applicationInfo.packageName}",
                    e,
                )
                null
            }

            context.widgetHostCompat.createView(
                widgetContext ?: context, appWidgetId, appWidget,
            )
        }.andRemoveFromParent()
    }

    fun removeView(appWidgetId: Int) {
        val view = cachedViews.remove(appWidgetId) ?: return

        // Detaching a view runs its animators (e.g. StateListAnimator.jumpToCurrentState()),
        // which throw on non-Looper threads. This can be called from background threads, such
        // as the dead widget cleanup, so make sure the actual detach happens on the main thread.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            view.andRemoveFromParent()
        } else {
            mainHandler.post { view.andRemoveFromParent() }
        }
    }

    private fun startListeningIfNeeded() {
        if (isListening.compareAndSet(expect = false, update = true)) {
            context.widgetHostCompat.startListening(this)

            launch(Dispatchers.IO) {
                App.instance.cleanUpDeadWidgets()
            }
        }
    }
}
