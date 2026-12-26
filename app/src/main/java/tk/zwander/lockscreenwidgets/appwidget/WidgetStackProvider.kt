package tk.zwander.lockscreenwidgets.appwidget

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.BlendMode
import android.os.*
import android.util.SizeF
import android.util.SparseArray
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.ColorInt
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.app.PendingIntentCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.os.BundleCompat
import androidx.core.util.forEach
import androidx.core.util.plus
import androidx.core.widget.RemoteViewsCompat.setImageViewColorFilter
import androidx.core.widget.RemoteViewsCompat.setImageViewImageTintList
import androidx.core.widget.RemoteViewsCompat.setProgressBarIndeterminateTintBlendMode
import androidx.core.widget.RemoteViewsCompat.setViewBackgroundColor
import androidx.core.widget.RemoteViewsCompat.setViewBackgroundResource
import com.android.internal.appwidget.IAppWidgetService
import com.android.internal.widget.RecyclerView
import dev.zwander.lswinterconnect.peekLogUtils
import dev.zwander.lswinterconnect.safeApplicationContext
import tk.zwander.common.appwidget.RemoteViewsProxyService
import tk.zwander.common.appwidget.WidgetStackMonitorService
import tk.zwander.common.data.WidgetStackStyle
import tk.zwander.common.host.widgetHostCompat
import tk.zwander.common.util.*
import tk.zwander.lockscreenwidgets.App
import tk.zwander.lockscreenwidgets.BuildConfig
import tk.zwander.lockscreenwidgets.R
import tk.zwander.lockscreenwidgets.activities.WidgetStackConfigure
import tk.zwander.lockscreenwidgets.util.WidgetFrameDelegate
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

class WidgetStackProvider : AppWidgetProvider() {
    private val appWidgetService by lazy {
        IAppWidgetService.Stub.asInterface(
            ServiceManager.getService(Context.APPWIDGET_SERVICE),
        )
    }

    private var fromChild = false
    private var isSwap = false
    private var isBottomBarToggle = false
    private var refresh = false
    private var previousIndex = RecyclerView.NO_POSITION

    override fun onReceive(context: Context, intent: Intent) {
        fromChild = intent.getBooleanExtra(FROM_CHILD, false)
        refresh = intent.getBooleanExtra(EXTRA_REFRESH, false)
        previousIndex = intent.getIntExtra(EXTRA_PREVIOUS_INDEX, RecyclerView.NO_POSITION)
        isSwap = intent.action == ACTION_SWAP_INDEX
        isBottomBarToggle = intent.action == ACTION_TOGGLE_BOTTOM_BAR
        val widgetIds = intent.getIntArrayExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS)

        context.logUtils.debugLog(
            message = "onReceive widget stack",
            throwable = null,
            extras = mapOf(
                "fromChild" to fromChild,
                "refresh" to refresh,
                "ids" to widgetIds?.contentToString(),
                "action" to intent.action,
            ),
        )

        when (intent.action) {
            ACTION_SWAP_INDEX -> {
                val autoSwap = intent.getBooleanExtra(EXTRA_AUTO_SWAP, false)
                val targetIndex = intent.getIntExtra(EXTRA_SWAP_INDEX, RecyclerView.NO_POSITION)
                val backward = intent.getBooleanExtra(EXTRA_BACKWARD, false)

                context.logUtils.debugLog(
                    message = "ACTION_SWAP_INDEX",
                    throwable = null,
                    extras = mapOf(
                        "autoSwap" to autoSwap,
                        "targetIndex" to targetIndex,
                        "backward" to backward,
                        "ids" to widgetIds?.contentToString(),
                    ),
                )

                widgetIds?.forEach { widgetId ->
                    if (autoSwap && context.prefManager.widgetStackAutoChange[widgetId]?.first != true) {
                        context.logUtils.debugLog(
                            message = "Received autoswap for stack that doesn't auto-swap",
                            throwable = null,
                            extras = mapOf(
                                "widgetId" to widgetId,
                            ),
                        )
                        return@forEach
                    }

                    val allStacks = context.prefManager.widgetStackWidgets
                    val stackedWidgets = (allStacks[widgetId] ?: LinkedHashSet()).toList()

                    val index = (context.prefManager.widgetStackIndices[widgetId] ?: 0)
                        .coerceAtMost(stackedWidgets.lastIndex)
                        .coerceAtLeast(0)

                    val newIndex = if (targetIndex != RecyclerView.NO_POSITION) {
                        targetIndex
                    } else {
                        if (backward) {
                            if (index - 1 >= 0) {
                                index - 1
                            } else {
                                stackedWidgets.lastIndex
                            }
                        } else {
                            if (index + 1 <= stackedWidgets.lastIndex) {
                                index + 1
                            } else {
                                0
                            }
                        }
                    }

                    previousIndex = index

                    context.prefManager.widgetStackIndices = context.prefManager.widgetStackIndices.apply {
                        this[widgetId] = newIndex
                    }

                    context.logUtils.debugLog(
                        message = "Updated swap index",
                        throwable = null,
                        extras = mapOf(
                            "widgetId" to widgetId,
                            "newIndex" to newIndex,
                            "previousIndex" to index,
                        ),
                    )
                }

                widgetIds?.let {
                    onUpdate(context, AppWidgetManager.getInstance(context), it)
                }
                return
            }

            ACTION_TOGGLE_BOTTOM_BAR -> {
                context.logUtils.debugLog(
                    message = "ACTION_TOGGLE_BOTTOM_BAR",
                    throwable = null,
                    extras = mapOf(
                        "ids" to widgetIds?.contentToString(),
                    ),
                )

                val currentStyles = context.prefManager.widgetStackStyle

                widgetIds?.forEach { stackId ->
                    currentStyles[stackId] = (currentStyles[stackId] ?: WidgetStackStyle()).let {
                        it.copy(
                            showBottomBar = !it.showBottomBar,
                        )
                    }
                }

                context.prefManager.widgetStackStyle = currentStyles

                widgetIds?.let {
                    onUpdate(context, AppWidgetManager.getInstance(context), it)
                }
                return
            }
        }

        super.onReceive(context, intent)
    }

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        context.logUtils.debugLog(
            message = "onUpdate widget stack",
            throwable = null,
            extras = mapOf(
                "appWidgetIds" to appWidgetIds.contentToString(),
            ),
        )

        appWidgetIds.forEach { appWidgetId ->
           try {
               // Updates pushed by the inner widget carry new content (e.g. the calendar month
               // view sends a loading state, then the loaded data right after), so dropping one
               // inside the throttle window leaves the stack stuck on stale content.
               if (!isSwap && !isBottomBarToggle && !refresh && !fromChild) {
                   val lastUpdateTime = context.prefManager.widgetStackLastUpdates[appWidgetId] ?: 0

                   if (System.currentTimeMillis() - lastUpdateTime < 500) {
                       return@forEach
                   }
               }

               context.prefManager.widgetStackLastUpdates = context.prefManager.widgetStackLastUpdates.apply {
                   this[appWidgetId] = System.currentTimeMillis()
               }

               val root = RemoteViews(context.packageName, R.layout.widget_stack)
               val stackedWidgets = (context.prefManager.widgetStackWidgets[appWidgetId] ?: LinkedHashSet()).toList()
               val index = (context.prefManager.widgetStackIndices[appWidgetId] ?: 0)
                   .coerceAtMost(stackedWidgets.lastIndex)
                   .coerceAtLeast(0)
               val widgetStyle = context.prefManager.widgetStackStyle[appWidgetId] ?: WidgetStackStyle()

               val widgetData = stackedWidgets.getOrNull(index)

               context.logUtils.debugLog(
                   message = "Current index $index for widget stack $appWidgetId",
                   throwable = null,
                   extras = mapOf(
                       "widgetData" to widgetData,
                   ),
               )

               val widgetView =
                   widgetData?.let {
                       // The host only refreshes the cached view while it's listening for
                       // updates. On an explicit refresh (or when nothing is listening) fetch
                       // the latest views from the service so the nested widget actually
                       // re-renders with current content.
                       val useCache = !refresh && context.widgetHostCompat.isListening
                       val cached = if (useCache) {
                           context.widgetHostCompat.cachedRemoteViews[it.id]
                       } else {
                           null
                       }

                       cached?.let { cached ->
                           if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                               RemoteViews(cached)
                           } else {
                               cached
                           }.also {
                               context.logUtils.debugLog(
                                   message = "Using cached widget view for widget ${widgetData.id} in stack $appWidgetId",
                                   throwable = null,
                               )
                           }
                       } ?: appWidgetService.getAppWidgetViewsCompat(context.packageName, it.id).also { view ->
                           context.widgetHostCompat.cachedRemoteViews[widgetData.id] = view

                           context.logUtils.debugLog(
                               message = "Creating widget view for widget ${widgetData.id} in stack $appWidgetId",
                               throwable = null,
                           )
                       }
                   }

               root.setViewVisibility(
                   R.id.add_widget,
                   if (widgetView == null) View.VISIBLE else View.GONE,
               )
               root.setViewVisibility(
                   R.id.widget_content_wrapper,
                   if (widgetView == null) View.GONE else View.VISIBLE,
               )

               // Dummy click listener to prevent default click behavior opening the main app.
               root.setOnClickPendingIntent(
                   android.R.id.background,
                   PendingIntentCompat.getBroadcast(
                       context,
                       Int.MAX_VALUE,
                       Intent(context, WidgetStackProvider::class.java),
                       0,
                       false,
                   ),
               )

               if (widgetView != null) {
                   fillInWidgetViews(
                       context = context,
                       appWidgetManager = appWidgetManager,
                       stackId = appWidgetId,
                       innerWidgetId = widgetData.id,
                       index = index,
                       rootWidgetViews = widgetView,
                       root = root,
                       stackSize = stackedWidgets.size,
                       style = widgetStyle,
                   )

                   root.setViewVisibility(
                       R.id.bottom_bar,
                       if (!widgetStyle.showBottomBar) {
                           View.GONE
                       } else {
                           View.VISIBLE
                       },
                   )

                   root.setOnClickPendingIntent(
                       R.id.bottom_bar_toggler,
                       PendingIntent.getBroadcast(
                           context,
                           appWidgetId.hashCode(),
                           createBottomBarToggleIntent(
                               context = context,
                               ids = [appWidgetId],
                           ),
                           PendingIntent.FLAG_IMMUTABLE,
                       ),
                   )
               } else {
                   context.logUtils.debugLog(
                       message = "No widgets in stack $appWidgetId or view failed to inflate",
                       throwable = null,
                   )
                   root.setOnClickPendingIntent(
                       R.id.add_widget,
                       PendingIntentCompat.getActivity(
                           context,
                           appWidgetId,
                           Intent(context, WidgetStackConfigure::class.java)
                               .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId),
                           0,
                           false,
                       ),
                   )
                   root.setViewVisibility(
                       R.id.bottom_bar,
                       View.VISIBLE,
                   )
               }

               root.setViewVisibility(
                   R.id.bottom_bar_toggler,
                   if (widgetStyle.showToggler && widgetData != null) {
                       View.VISIBLE
                   } else {
                       View.GONE
                   },
               )

               if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                   root.reduceImageSizes(512, 512)
               }

               updateAutoChangeForStack(context.safeApplicationContext, appWidgetId)
               try {
                   appWidgetManager.updateAppWidget(appWidgetId, root)
               } catch (e: Exception) {
                   context.logUtils.normalLog(
                       message = "Error updating widget stack widget",
                       throwable = e,
                       extras = mapOf(
                           "stackId" to appWidgetId,
                           "widgetId" to widgetData?.id,
                           "widgetProvider" to widgetData?.widgetProvider,
                       ),
                   )
               }
               updateWidgetStackMonitor(context)
               context.eventManager.sendEvent(Event.StackUpdateComplete(appWidgetId))
           } catch (e: Exception) {
               context.logUtils.normalLog(
                   message = "Error updating widget stack",
                   throwable = e,
                   extras = mapOf(
                       "stackId" to appWidgetId,
                   ),
               )
           }
        }
    }

    @SuppressLint("RestrictedApi")
    private fun fillInWidgetViews(
        context: Context,
        appWidgetManager: AppWidgetManager,
        stackId: Int,
        innerWidgetId: Int,
        index: Int,
        rootWidgetViews: RemoteViews,
        root: RemoteViews,
        stackSize: Int,
        style: WidgetStackStyle,
    ) {
        val options = appWidgetManager.getAppWidgetOptions(stackId)
        val applyPadding = context.prefManager.widgetStackWidgetPadding[stackId]?.get(innerWidgetId) ?: false
        val iconColor = style.getIconColor(context.themedContext)
        val realSize = options?.let { options ->
            extractSizeFromOptions(
                options = options,
                applyPadding = applyPadding,
                showBottomBar = style.showBottomBar,
                landscape = context.resources.configuration.orientation ==
                        Configuration.ORIENTATION_LANDSCAPE,
            ).also { size ->
                // The options that get forwarded to the nested widget have to describe the
                // same size the stack just computed. Bundles that only have their MIN/MAX
                // values rewritten keep the stack's own (unadjusted) OPTION_APPWIDGET_SIZES,
                // so widgets that read the size list see a different size than the one the
                // stack is actually laying them out at.
                options.putSizeOptions(size)
            }
        }

        context.logUtils.debugLog(
            message = "fillInWidgetViews",
            throwable = null,
            extras = mapOf(
                "stackId" to stackId,
                "innerWidgetId" to innerWidgetId,
                "index" to index,
                "stackSize" to stackSize,
                "style" to style,
                "realSize" to realSize,
                "options" to options?.keySet()?.associateWith {
                    @Suppress("DEPRECATION")
                    options.get(it)
                },
            ),
        )

        setClickListeners(
            context = context,
            root = root,
            stackId = stackId,
        )

        setBackgrounds(
            root = root,
            style = style,
        )

        setColors(
            root = root,
            iconColor = iconColor,
        )

        fillInPageRow(
            context = context,
            root = root,
            realSize = realSize,
            stackSize = stackSize,
            index = index,
            stackId = stackId,
            iconColor = iconColor,
        )

        if (options?.matches(appWidgetManager.getAppWidgetOptions(innerWidgetId)) != true) {
            context.logUtils.debugLog(
                message = "Options don't match, updating",
                throwable = null,
                extras = mapOf(
                    "stackId" to stackId,
                    "innerWidgetId" to innerWidgetId,
                ),
            )
            appWidgetManager.updateAppWidgetOptions(innerWidgetId, options)
        }

        val viewsToApply = rootWidgetViews.getRemoteViewsToApplyCompat(
            context = context,
            size = realSize,
        )

        processActions(
            context = context,
            innerView = viewsToApply,
            innerWidgetId = innerWidgetId,
        )

        hoistCollections(
            innerView = viewsToApply,
            rootWidgetViews = rootWidgetViews,
            outerView = root,
            stackId = stackId,
        )

        if (!isBottomBarToggle) {
            fillInFlipper(
                context = context,
                index = index,
                stackSize = stackSize,
                stackId = stackId,
                root = root,
                viewsToApply = viewsToApply,
            )
        }

        applyPadding(
            context = context,
            applyPadding = applyPadding,
            root = root,
        )

        hoistWidgetData(
            innerView = viewsToApply,
            outerView = root,
            stackId = stackId,
        )
    }

    private fun applyPadding(
        context: Context,
        applyPadding: Boolean,
        root: RemoteViews,
    ) {
        val dpVal = with(Density(context)) {
            8.dp.roundToPx()
        }
        root.setViewPadding(
            R.id.widget_content,
            if (applyPadding) dpVal else 0,
            if (applyPadding) dpVal else 0,
            if (applyPadding) dpVal else 0,
            0,
        )
    }

    private fun setBackgrounds(
        root: RemoteViews,
        style: WidgetStackStyle,
    ) {
        val buttonBackground = if (style.showButtonBackground) R.drawable.pill else R.drawable.pill_transparent
        root.setViewBackgroundResource(R.id.add_widget, buttonBackground)
        root.setViewBackgroundResource(R.id.start_controls_wrapper, buttonBackground)
        root.setViewBackgroundResource(R.id.end_controls_wrapper, buttonBackground)
        root.setViewBackgroundResource(R.id.stack_dot_row, buttonBackground)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            root.setViewBackgroundResource(
                android.R.id.background,
                if (style.roundedCorners) {
                    R.drawable.widget_stack_background
                } else {
                    R.drawable.widget_stack_background_square
                },
            )
        }
    }

    private fun setColors(
        root: RemoteViews,
        @ColorInt
        iconColor: Int,
    ) {
        root.setImageViewColorFilter(
            R.id.stack_configure_img,
            iconColor,
        )

        root.setViewBackgroundColor(
            R.id.divider_left,
            iconColor,
        )

        root.setImageViewColorFilter(
            R.id.stack_refresh_img,
            iconColor,
        )

        root.setImageViewColorFilter(
            R.id.stack_backward_img,
            iconColor,
        )

        root.setViewBackgroundColor(
            R.id.divider_right,
            iconColor,
        )

        root.setImageViewColorFilter(
            R.id.stack_forward_img,
            iconColor,
        )
    }

    private fun setClickListeners(
        context: Context,
        root: RemoteViews,
        stackId: Int,
    ) {
        root.setOnClickPendingIntent(
            R.id.stack_forward,
            PendingIntentCompat.getBroadcast(
                context,
                stackId,
                createSwapIntent(context, intArrayOf(stackId), false),
                0,
                false,
            ),
        )
        root.setOnClickPendingIntent(
            R.id.stack_backward,
            PendingIntentCompat.getBroadcast(
                context,
                stackId + 100000,
                createSwapIntent(context, intArrayOf(stackId), true),
                0,
                false,
            ),
        )
        root.setOnClickPendingIntent(
            R.id.stack_configure,
            PendingIntentCompat.getActivity(
                context,
                stackId + 10000,
                Intent(context, WidgetStackConfigure::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, stackId),
                0,
                false,
            ),
        )
        root.setOnClickPendingIntent(
            R.id.stack_refresh,
            PendingIntentCompat.getBroadcast(
                context,
                stackId + 20000,
                createBaseIntent(context, intArrayOf(stackId))
                    .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(EXTRA_REFRESH, true),
                0,
                false,
            ),
        )
    }

    private fun fillInFlipper(
        context: Context,
        index: Int,
        stackSize: Int,
        stackId: Int,
        root: RemoteViews,
        viewsToApply: RemoteViews,
    ) {
        val rem = index % 3
        val prevIndex = if (index > 0) {
            index - 1
        } else {
            stackSize - 1
        }
        val prevRem = prevIndex % 3
        val realRem = if (rem == prevRem) {
            if (rem > 0) {
                rem - 1
            } else {
                2
            }
        } else {
            rem
        }

        // On a page swap, leave the other pages' views in place so the outgoing page can animate
        // out. Anything else rebuilds the whole flipper.
        if (!isSwap || refresh) {
            root.removeAllViews(R.id.widget_content_even)
            root.removeAllViews(R.id.widget_content_odd)
            root.removeAllViews(R.id.widget_content_third)
        }

        try {
            when (realRem) {
                0 -> {
                    root.removeAllViews(R.id.widget_content_even)
                    root.addView(R.id.widget_content_even, viewsToApply)
                }

                1 -> {
                    root.removeAllViews(R.id.widget_content_odd)
                    root.addView(R.id.widget_content_odd, viewsToApply)
                }

                2 -> {
                    root.removeAllViews(R.id.widget_content_third)
                    root.addView(R.id.widget_content_third, viewsToApply)
                }
            }
        } catch (e: IllegalArgumentException) {
            context.logUtils.normalLog(
                message = "Unable to add nested RemoteViews",
                throwable = e,
                extras = mapOf(
                    "stackId" to stackId,
                ),
            )

            val errorViews = RemoteViews(context.packageName, R.layout.widget_stack_error_layout)

            root.addView(R.id.widget_content_even, errorViews)
            root.addView(R.id.widget_content_odd, errorViews)
            root.addView(R.id.widget_content_third, errorViews)
        }

        // ViewAnimator re-runs its in-animation for setDisplayedChild even when the target
        // child is already the displayed one, so skip it for updates pushed by the inner widget
        // (they'd replay the animation on every content change). Everything else has to set it:
        // a host view that gets inflated fresh from these views would otherwise show child 0.
        if (!fromChild) {
            root.setDisplayedChild(R.id.widget_content, realRem)
        }
    }

    private fun fillInPageRow(
        context: Context,
        root: RemoteViews,
        realSize: SizeF?,
        stackSize: Int,
        index: Int,
        stackId: Int,
        @ColorInt
        iconColor: Int,
    ) {
        root.removeAllViews(R.id.stack_dot_row)

        val availableDotWidth = realSize?.let { it.width - 162 }
        val singleDotWidth = 16

        val maxDots = availableDotWidth?.let {
            floor(it / singleDotWidth).toInt()
        }
        val dotSizeDp = maxDots?.takeIf { it < stackSize }?.let {
            (floor(12 * it.toFloat() / stackSize) - 1)
                .coerceAtMost(12f)
                .takeIf { size -> size >= 9 }
        }
        val showText = maxDots != null &&
                maxDots < stackSize &&
                (dotSizeDp == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S)

        if (!showText) {
            repeat(stackSize) {
                val dot = RemoteViews(context.packageName, R.layout.widget_stack_page_dot)
                dot.setViewVisibility(
                    R.id.page_dot_active,
                    if (index == it && previousIndex != RecyclerView.NO_POSITION) {
                        View.VISIBLE
                    } else {
                        View.INVISIBLE
                    },
                )

                dot.setProgressIndeterminateTintListCompat(
                    R.id.page_dot_active,
                    ColorStateList.valueOf(iconColor),
                )

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    dot.setProgressBarIndeterminateTintBlendMode(
                        R.id.page_dot_active,
                        BlendMode.SRC_ATOP,
                    )

                    dot.setViewLayoutWidth(R.id.page_dot_active, dotSizeDp ?: 12f, TypedValue.COMPLEX_UNIT_DIP)
                    dot.setViewLayoutHeight(R.id.page_dot_active, dotSizeDp ?: 12f, TypedValue.COMPLEX_UNIT_DIP)
                }
                dot.setViewVisibility(
                    R.id.page_dot_inactive,
                    if (it == previousIndex) {
                        View.VISIBLE
                    } else {
                        View.INVISIBLE
                    },
                )
                dot.setProgressIndeterminateTintListCompat(
                    R.id.page_dot_inactive,
                    ColorStateList.valueOf(iconColor),
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    dot.setProgressBarIndeterminateTintBlendMode(
                        R.id.page_dot_inactive,
                        BlendMode.SRC_ATOP,
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    dot.setViewLayoutWidth(R.id.page_dot_inactive, dotSizeDp ?: 12f, TypedValue.COMPLEX_UNIT_DIP)
                    dot.setViewLayoutHeight(R.id.page_dot_inactive, dotSizeDp ?: 12f, TypedValue.COMPLEX_UNIT_DIP)
                }
                dot.setViewVisibility(
                    R.id.page_dot_static,
                    if (previousIndex == RecyclerView.NO_POSITION || (index != previousIndex && index != it)) {
                        View.VISIBLE
                    } else {
                        View.INVISIBLE
                    },
                )
                dot.setImageViewResource(
                    R.id.page_dot_static,
                    if (index == it) {
                        R.drawable.circle_5
                    } else {
                        R.drawable.circle_0
                    },
                )
                dot.setImageViewColorFilter(
                    R.id.page_dot_static,
                    iconColor,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    dot.setImageViewImageTintList(
                        R.id.page_dot_static,
                        ColorStateList.valueOf(iconColor),
                    )
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    dot.setViewLayoutWidth(R.id.page_dot_static, dotSizeDp ?: 12f, TypedValue.COMPLEX_UNIT_DIP)
                    dot.setViewLayoutHeight(R.id.page_dot_static, dotSizeDp ?: 12f, TypedValue.COMPLEX_UNIT_DIP)
                }
                if (index != it) {
                    dot.setOnClickPendingIntent(
                        R.id.page_dot_root,
                        PendingIntentCompat.getBroadcast(
                            context,
                            80000 + stackId + it,
                            createSwapIntent(
                                context = context,
                                ids = intArrayOf(stackId),
                                backward = false,
                                autoSwap = false,
                                swapIndex = it,
                            ),
                            0,
                            false,
                        ),
                    )
                }
                root.addView(R.id.stack_dot_row, dot)
            }
        } else {
            val textViews = RemoteViews(context.packageName, R.layout.stack_page_text)
            textViews.setTextViewText(R.id.stack_page_text, "${index + 1}/${stackSize}")

            root.addView(R.id.stack_dot_row, textViews)
        }
    }

    private fun updateAutoChangeForStack(context: Context, stackId: Int) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val changeInfo = context.prefManager.widgetStackAutoChange[stackId]

        val pi = PendingIntentCompat.getBroadcast(
            context,
            stackId + 50000,
            createSwapIntent(
                context = context,
                ids = intArrayOf(stackId),
                backward = false,
                autoSwap = true,
            ),
            0,
            true,
        )!!

        if (changeInfo?.first == true) {
            alarmManager.set(
                AlarmManager.RTC,
                System.currentTimeMillis() + changeInfo.second,
                pi,
            )
        } else {
            alarmManager.cancel(pi)
        }
    }

    private fun scheduleWidgetRefresh(context: Context, id: Int) {
        pendingRefreshes[id]?.let(mainHandler::removeCallbacks)

        val runnable = Runnable {
            pendingRefreshes.remove(id)
            update(
                context = context.safeApplicationContext,
                ids = intArrayOf(id),
                fromChild = false,
                refresh = true,
            )
        }
        pendingRefreshes.put(id, runnable)

        mainHandler.postDelayed(
            runnable,
            300,
        )
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle?,
    ) {
        scheduleWidgetRefresh(context, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        super.onDeleted(context, appWidgetIds)

        appWidgetIds.forEach { appWidgetId ->
            context.idManager.removeId(appWidgetId)

            PendingIntentCompat.getBroadcast(
                context,
                appWidgetId + 50000,
                createSwapIntent(
                    context = context,
                    ids = intArrayOf(appWidgetId),
                    backward = false,
                    autoSwap = true,
                ),
                0,
                true,
            )?.let {
                (context.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(it)
            }
        }
    }

    companion object {
        const val ACTION_SWAP_INDEX = "${BuildConfig.APPLICATION_ID}.intent.action.SWAP_INDEX"
        const val ACTION_TOGGLE_BOTTOM_BAR = "${BuildConfig.APPLICATION_ID}.intent.action.TOGGLE_BOTTOM_BAR"
        const val FROM_CHILD = "from_child"
        const val EXTRA_BACKWARD = "backward"
        const val EXTRA_AUTO_SWAP = "auto_swap"
        const val EXTRA_SWAP_INDEX = "swap_index"
        const val EXTRA_PREVIOUS_INDEX = "previous_index"
        const val EXTRA_REFRESH = "refresh"

        private val remoteViewsClass = RemoteViews::class.java

        private const val REFRESH_ALL_DEBOUNCE_MS = 1000L

        @Volatile
        private var lastRefreshAllTime = 0L

        private val pendingRefreshes = SparseArray<Runnable>()

        fun update(context: Context, ids: IntArray, fromChild: Boolean = false, refresh: Boolean = false) {
            context.sendBroadcast(
                createBaseIntent(context, ids)
                    .setAction(AppWidgetManager.ACTION_APPWIDGET_UPDATE)
                    .putExtra(FROM_CHILD, fromChild)
                    .putExtra(EXTRA_REFRESH, refresh),
            )
        }

        @Synchronized
        fun refreshAll(context: Context) {
            val now = SystemClock.elapsedRealtime()

            if (now - lastRefreshAllTime < REFRESH_ALL_DEBOUNCE_MS) {
                return
            }

            lastRefreshAllTime = now

            val appContext = context.safeApplicationContext

            appContext.prefManager.widgetStackWidgets.keys.forEach { stackId ->
                update(appContext, intArrayOf(stackId))
            }
        }

        fun updateOptions(context: Context, ids: IntArray, options: Bundle?) {
            context.sendBroadcast(
                createBaseIntent(context, ids)
                    .setAction(AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED)
                    .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, options),
            )
        }

        fun createSwapIntent(
            context: Context,
            ids: IntArray,
            backward: Boolean,
            autoSwap: Boolean = false,
            swapIndex: Int? = null,
        ): Intent {
            return createBaseIntent(context, ids)
                .setAction(ACTION_SWAP_INDEX)
                .putExtra(EXTRA_BACKWARD, backward)
                .putExtra(EXTRA_AUTO_SWAP, autoSwap)
                .apply {
                    swapIndex?.let {
                        putExtra(EXTRA_SWAP_INDEX, it)
                    }
                }
        }

        fun createBottomBarToggleIntent(
            context: Context,
            ids: IntArray,
        ): Intent {
            return createBaseIntent(context, ids)
                .setAction(ACTION_TOGGLE_BOTTOM_BAR)
        }

        fun Bundle.putSizeOptions(size: SizeF) {
            val width = size.width.roundToInt()
            val height = size.height.roundToInt()

            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                putParcelableArrayList(
                    AppWidgetManager.OPTION_APPWIDGET_SIZES,
                    arrayListOf(SizeF(width.toFloat(), height.toFloat())),
                )
            }
        }

        fun currentSizeFromOptions(options: Bundle, landscape: Boolean): SizeF {
            val reportedSizes = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BundleCompat.getParcelableArrayList(
                    options,
                    AppWidgetManager.OPTION_APPWIDGET_SIZES,
                    SizeF::class.java,
                )?.filter { it.isValidSize }?.takeIf { it.isNotEmpty() }
            } else {
                null
            }

            return when {
                reportedSizes == null -> options.getBoundsSize(landscape)
                reportedSizes.size == 1 -> reportedSizes.first()
                else -> {
                    val boundsSize = options.getBoundsSize(landscape)

                    reportedSizes.firstOrNull { it.isSameSizeAs(boundsSize) }
                        // The reported sizes don't line up with the reported bounds, so fall
                        // back to a shape that matches the orientation we're in rather than
                        // assuming the stack is always portrait.
                        ?: reportedSizes.firstOrNull { (it.width >= it.height) == landscape }
                        ?: reportedSizes.maxByOrNull { it.width * it.height }
                        ?: boundsSize
                }
            }
        }

        fun extractSizeFromOptions(
            options: Bundle,
            applyPadding: Boolean,
            showBottomBar: Boolean,
            landscape: Boolean,
        ): SizeF {
            val horizontalPaddingDp = if (applyPadding) 16 else 0
            val verticalPaddingDp = if (applyPadding) 8 else 0
            // The bottom bar is 32dp tall and has a 4dp top margin.
            val bottomBarHeightDp = if (showBottomBar) 36 else 0

            val currentSize = currentSizeFromOptions(options, landscape)

            return SizeF(
                (currentSize.width - horizontalPaddingDp).coerceAtLeast(1f),
                (currentSize.height - bottomBarHeightDp - verticalPaddingDp).coerceAtLeast(1f),
            )
        }

        /**
         * The size the host says the widget currently is, taking the orientation into account.
         *
         * Hosts report the portrait size as MIN_WIDTH x MAX_HEIGHT and the landscape size as
         * MAX_WIDTH x MIN_HEIGHT, so the two dimensions have to be paired consistently instead
         * of assuming one of those shapes.
         */
        private fun Bundle.getBoundsSize(landscape: Boolean): SizeF {
            val portraitSize = SizeF(
                getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH).toFloat(),
                getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT).toFloat(),
            )
            val landscapeSize = SizeF(
                getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH).toFloat(),
                getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT).toFloat(),
            )

            val preferred = if (landscape) landscapeSize else portraitSize
            val fallback = if (landscape) portraitSize else landscapeSize

            return when {
                preferred.isValidSize -> preferred
                fallback.isValidSize -> fallback
                // Neither pairing has usable values (a host that only set some of the keys), so
                // use the outer bounds.
                else -> SizeF(
                    maxOf(portraitSize.width, landscapeSize.width),
                    maxOf(portraitSize.height, landscapeSize.height),
                )
            }
        }

        private fun SizeF.isSameSizeAs(other: SizeF): Boolean {
            // MIN/MAX are stored as rounded ints while the size list keeps the exact values.
            return abs(width - other.width) <= 1f && abs(height - other.height) <= 1f
        }

        private val SizeF.isValidSize: Boolean
            get() = width > 0f && height > 0f

        /**
         * The monitor service is only needed when there are widget stacks and the accessibility
         * service (which hosts the frame, and keeps the process alive) isn't running.
         */
        fun shouldRunWidgetStackMonitor(context: Context): Boolean {
            val appContext = context.safeApplicationContext

            return appContext.prefManager.widgetStackWidgets.isNotEmpty() &&
                    (WidgetFrameDelegate.peekInstance(appContext) == null ||
                            !appContext.isAccessibilityEnabled)
        }

        fun updateWidgetStackMonitor(context: Context, direct: Boolean = false) {
            val appContext = context.safeApplicationContext
            val shouldRun = shouldRunWidgetStackMonitor(appContext)
            val alarmManager = appContext.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            val serviceRunning = WidgetStackMonitorService.isRunning

            val serviceIntent = Intent(appContext, WidgetStackMonitorService::class.java)

            if (shouldRun) {
                if (!serviceRunning) {
                    if (!canStartMonitor(context, direct)) {
                        // Not allowed to start FGS. Try again later.
                        return
                    }

                    val pi = if (!direct) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            PendingIntentCompat.getForegroundService(
                                appContext,
                                10101,
                                serviceIntent,
                                0,
                                false,
                            )
                        } else {
                            PendingIntentCompat.getService(
                                appContext,
                                10101,
                                serviceIntent,
                                0,
                                false,
                            )
                        }
                    } else {
                        null
                    }

                    if (pi == null) {
                        try {
                            ContextCompat.startForegroundService(appContext, serviceIntent)
                        } catch (e: Exception) {
                            appContext.logUtils.debugLog("Couldn't start foreground service", e)
                        }
                    } else {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()) {
                            alarmManager.setExactAndAllowWhileIdle(
                                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                                SystemClock.elapsedRealtime() + 200,
                                pi,
                            )
                        } else {
                            alarmManager.setAndAllowWhileIdle(
                                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                                SystemClock.elapsedRealtime() + 200,
                                pi,
                            )
                        }
                    }
                }
            } else if (serviceRunning) {
                // Only stop a service that's actually up. If a start is still in flight (or an alarm
                // for one is pending), stopping now can leave the system waiting on a
                // startForeground() call that never comes. The service re-checks shouldRun once it
                // starts and stops itself.
                appContext.stopService(serviceIntent)
            }
        }

        private fun canStartMonitor(context: Context, direct: Boolean): Boolean {
            if (direct) return true
            if (WidgetStackMonitorService.isRunning) return true
            if (App.isInForeground) return true
            return (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
                .isIgnoringBatteryOptimizations(context.packageName)
        }

        private fun createBaseIntent(context: Context, ids: IntArray): Intent {
            return Intent(context, WidgetStackProvider::class.java)
                .putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                .setData("widgets://${ids.contentToString()}".toUri())
        }

        @SuppressLint("PrivateApi")
        @Suppress("UNCHECKED_CAST", "DuplicatedCode")
        private fun hoistCollections(
            innerView: RemoteViews,
            rootWidgetViews: RemoteViews,
            outerView: RemoteViews,
            stackId: Int,
        ) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    val collectionCacheSource = remoteViewsClass.getDeclaredField("mCollectionCache")
                        .apply { isAccessible = true }
                        .get(innerView)
                    val rootCollectionCacheSource = remoteViewsClass.getDeclaredField("mCollectionCache")
                        .apply { isAccessible = true }
                        .get(rootWidgetViews)

                    val collectionCacheDest = remoteViewsClass.getDeclaredField("mCollectionCache")
                        .apply { isAccessible = true }
                        .get(outerView)

                    val collectionCacheClass = collectionCacheSource::class.java

                    val sourceIdToUriMapping = collectionCacheClass.getDeclaredField("mIdToUriMapping")
                        .apply { isAccessible = true }
                        .get(collectionCacheSource) as SparseArray<String>
                    val sourceUriToCollectionMapping = collectionCacheClass.getDeclaredField("mUriToCollectionMapping")
                        .apply { isAccessible = true }
                        .get(collectionCacheSource) as Map<String, *>

                    val rootSourceIdToUriMapping = collectionCacheClass.getDeclaredField("mIdToUriMapping")
                        .apply { isAccessible = true }
                        .get(rootCollectionCacheSource) as SparseArray<String>
                    val rootSourceUriToCollectionMapping = collectionCacheClass.getDeclaredField("mUriToCollectionMapping")
                        .apply { isAccessible = true }
                        .get(rootCollectionCacheSource) as Map<String, *>

                    (sourceIdToUriMapping + rootSourceIdToUriMapping).forEach { intentId, uri ->
                        val items = sourceUriToCollectionMapping[uri]
                            ?: rootSourceUriToCollectionMapping[uri]
                            ?: return@forEach

                        collectionCacheClass.getDeclaredMethod(
                            "addMapping",
                            Int::class.java,
                            String::class.java,
                            items::class.java,
                        ).apply {
                            isAccessible = true
                        }.invoke(
                            collectionCacheDest,
                            intentId,
                            uri,
                            items,
                        )
                    }
                }
            } catch (e: Exception) {
                peekLogUtils?.debugLog(
                    message = "Unable to hoist stack collections",
                    throwable = e,
                    extras = mapOf(
                        "stackId" to stackId,
                    ),
                )
            }
        }

        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        @Suppress("UNCHECKED_CAST")
        private fun processActions(
            context: Context,
            innerView: RemoteViews,
            innerWidgetId: Int,
        ) {
            val sourceActions = remoteViewsClass.getDeclaredField("mActions")
                .apply { isAccessible = true }
                .get(innerView) as? MutableList<Any>

            sourceActions?.forEach { action ->
                val actionClass = action::class.java

                if (actionClass.name.contains("SetRemoteViewsAdapterIntent")) {
                    val wrappedIntentField = try {
                        actionClass.getDeclaredField("mIntent")
                    } catch (_: NoSuchFieldException) {
                        actionClass.getDeclaredField("intent")
                    }.apply { isAccessible = true }
                    val wrappedIntent = wrappedIntentField.get(action) as? Intent

                    if (wrappedIntent?.data == null || wrappedIntent.data?.scheme != "widgetproxy") {
                        val newIntent = RemoteViewsProxyService.createProxyIntent(
                            context = context,
                            widgetId = innerWidgetId,
                            widgetIntent = wrappedIntent,
                        )
                        wrappedIntentField.set(action, newIntent)
                    }
                }
            }
        }

        @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
        @Suppress("UNCHECKED_CAST")
        private fun hoistWidgetData(
            innerView: RemoteViews,
            outerView: RemoteViews,
            stackId: Int,
        ) {
            try {
                val sourceActions = remoteViewsClass.getDeclaredField("mActions")
                    .apply { isAccessible = true }
                    .get(innerView) as? MutableList<Any>

                val collectionActions = (sourceActions?.filter { action ->
                    val actionClassName = action::class.java.name
                    actionClassName.contains("SetRemoteCollectionItemListAdapterAction")
                            || actionClassName.contains("SetRemoteViewsAdapterIntent")
                }.orEmpty())

                val destActionsField = remoteViewsClass.getDeclaredField("mActions")
                    .apply { isAccessible = true }

                if (destActionsField.get(outerView) == null) {
                    destActionsField.set(outerView, collectionActions)
                } else {
                    (destActionsField.get(outerView) as? MutableList<Any>)?.addAll(collectionActions)
                }
            } catch (e: Exception) {
                peekLogUtils?.debugLog(
                    message = "Unable to hoist widget stack data",
                    throwable = e,
                    extras = mapOf(
                        "stackId" to stackId,
                    ),
                )
            }
        }
    }
}
