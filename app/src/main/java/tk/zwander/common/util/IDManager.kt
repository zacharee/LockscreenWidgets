package tk.zwander.common.util

import android.annotation.SuppressLint
import android.content.Context
import dev.zwander.lswinterconnect.safeApplicationContext
import tk.zwander.common.host.widgetHostCompat
import tk.zwander.lockscreenwidgets.util.FramePrefs

val Context.idManager: IDManager
    get() = IDManager.getInstance(this)

class IDManager private constructor(private val context: Context) {
    companion object {
        @SuppressLint("StaticFieldLeak")
        private var instance: IDManager? = null

        @Synchronized
        fun getInstance(context: Context): IDManager {
            return instance ?: IDManager(context.safeApplicationContext).apply {
                instance = this
            }
        }
    }

    private val host by lazy { context.widgetHostCompat }

    @SuppressLint("NewApi")
    fun allocateAndSaveShortcutId(): Int {
        val currentShortcutIds = context.prefManager.shortcutIds

        val id = allocateId()

        context.prefManager.shortcutIds = currentShortcutIds.apply { add(id.toString()) }

        return id
    }

    /**
     * Make sure IDs of widgets being configured before save aren't included in the
     * cleanup sweep.
     */
    private val pendingIds = mutableSetOf<Int>()

    @Synchronized
    fun allocateId(): Int {
        val current = collectAllIds()

        var id = host.allocateAppWidgetId()

        while (current.contains(id)) {
            id = host.allocateAppWidgetId()
        }

        pendingIds.add(id)

        return id
    }

    @Synchronized
    @SuppressLint("NewApi")
    fun findUnreferencedIds(): List<Int> {
        val hostIds = host.appWidgetIds
        val currentIds = collectAllIds().toSet()

        // Widgets that were saved will now show up in `currentIds`, so remove from pending.
        pendingIds.removeAll(currentIds)

        return hostIds.filterNot { it in currentIds || it in pendingIds }
    }

    @Synchronized
    fun removeId(id: Int) {
        pendingIds.remove(id)
        context.prefManager.shortcutIds = context.prefManager.shortcutIds.apply { remove(id.toString()) }
        context.prefManager.shortcutOverrideIcons = context.prefManager.shortcutOverrideIcons.apply { remove(id) }
        host.deleteAppWidgetId(id)
    }

    fun collectAllIds(): List<Int> {
        return buildList {
            this@IDManager.context.prefManager.shortcutIds.mapTo(this) { it.toInt() }
            this@IDManager.context.prefManager.currentWidgets.mapTo(this) { it.id }
            this@IDManager.context.prefManager.drawerWidgets.mapTo(this) { it.id }
            this@IDManager.context.prefManager.widgetStackWidgets.flatMapTo(this) { entry -> [entry.key] + entry.value.map { it.id } }
            this@IDManager.context.prefManager.currentSecondaryFramesWithStringDisplay.flatMapTo(this) { [frameId] ->
                FramePrefs.getWidgetsForFrame(this@IDManager.context, frameId).map { it.id }
            }
            this@IDManager.context.prefManager.customTiles.values.mapTo(this) { it.widgetId }
        }
    }
}
