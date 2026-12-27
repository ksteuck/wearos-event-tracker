package com.example.eventtracker.tile

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.wrap
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Button
import androidx.wear.protolayout.material.ButtonColors
import androidx.wear.protolayout.material.CompactChip
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.example.eventtracker.MainActivity
import com.example.eventtracker.data.EventRepository
import com.example.eventtracker.data.RecordResult
import com.example.eventtracker.sync.SyncWorker
import com.example.eventtracker.ui.HapticHelper
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future

class EventTrackerTileService : TileService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> = serviceScope.future {
        val repository = EventRepository.getInstance(applicationContext)
        val clickedId = requestParams.currentState.lastClickableId
        val nowMs = System.currentTimeMillis()

        val recordResult: RecordResult? = if (clickedId == ACTION_LOG_EVENT) {
            repository.tryRecordEvent(nowMs = nowMs).also { result ->
                if (result is RecordResult.Recorded) {
                    HapticHelper.vibrateRecorded(applicationContext)
                    val settings = repository.settings.value
                    if (settings.autoSync && settings.isConfigured) {
                        SyncWorker.enqueue(applicationContext)
                    }
                    scheduleTileReset(applicationContext, FEEDBACK_DURATION_MS)
                } else if (result is RecordResult.Cooldown) {
                    scheduleTileReset(
                        applicationContext,
                        result.remainingMs.coerceAtLeast(300L)
                    )
                }
            }
        } else {
            null
        }

        val todayCount = repository.getTodayCount(nowMs = nowMs)
        val pendingCount = repository.getPendingEvents().size
        val latest = repository.getLatestEvent()
        val lastTimeText = latest?.shortTimeString() ?: "--:--:--"

        val defaultStatusLine = if (latest != null) "Last: $lastTimeText" else "No events yet"
        val subLine = if (pendingCount > 0) {
            "Today: $todayCount • $pendingCount pending"
        } else {
            "Today: $todayCount • All synced"
        }

        val deviceParameters = requestParams.deviceConfiguration

        val defaultLayout = buildTileLayout(
            deviceParameters = deviceParameters,
            buttonText = "LOG",
            buttonBgColor = COLOR_PRIMARY,
            buttonTextColor = COLOR_ON_PRIMARY,
            statusLine = defaultStatusLine,
            subLine = subLine
        )

        val timelineBuilder = TimelineBuilders.Timeline.Builder()

        when (recordResult) {
            is RecordResult.Recorded -> {
                val feedbackEndMs = nowMs + FEEDBACK_DURATION_MS
                val feedbackLayout = buildTileLayout(
                    deviceParameters = deviceParameters,
                    buttonText = "✓",
                    buttonBgColor = COLOR_SUCCESS,
                    buttonTextColor = COLOR_ON_SUCCESS,
                    statusLine = "Logged $lastTimeText",
                    subLine = subLine
                )
                timelineBuilder.addTimelineEntry(
                    TimelineBuilders.TimelineEntry.Builder()
                        .setValidity(
                            TimelineBuilders.TimeInterval.Builder()
                                .setStartMillis(nowMs)
                                .setEndMillis(feedbackEndMs)
                                .build()
                        )
                        .setLayout(
                            LayoutElementBuilders.Layout.Builder()
                                .setRoot(feedbackLayout)
                                .build()
                        )
                        .build()
                )
                timelineBuilder.addTimelineEntry(
                    TimelineBuilders.TimelineEntry.Builder()
                        .setValidity(
                            TimelineBuilders.TimeInterval.Builder()
                                .setStartMillis(feedbackEndMs)
                                .setEndMillis(Long.MAX_VALUE)
                                .build()
                        )
                        .setLayout(
                            LayoutElementBuilders.Layout.Builder()
                                .setRoot(defaultLayout)
                                .build()
                        )
                        .build()
                )
            }
            is RecordResult.Cooldown -> {
                val cooldownEndMs = nowMs + recordResult.remainingMs.coerceAtLeast(300L)
                val cooldownLayout = buildTileLayout(
                    deviceParameters = deviceParameters,
                    buttonText = "WAIT",
                    buttonBgColor = COLOR_COOLDOWN,
                    buttonTextColor = COLOR_ON_COOLDOWN,
                    statusLine = "Cooldown (1s)",
                    subLine = subLine
                )
                timelineBuilder.addTimelineEntry(
                    TimelineBuilders.TimelineEntry.Builder()
                        .setValidity(
                            TimelineBuilders.TimeInterval.Builder()
                                .setStartMillis(nowMs)
                                .setEndMillis(cooldownEndMs)
                                .build()
                        )
                        .setLayout(
                            LayoutElementBuilders.Layout.Builder()
                                .setRoot(cooldownLayout)
                                .build()
                        )
                        .build()
                )
                timelineBuilder.addTimelineEntry(
                    TimelineBuilders.TimelineEntry.Builder()
                        .setValidity(
                            TimelineBuilders.TimeInterval.Builder()
                                .setStartMillis(cooldownEndMs)
                                .setEndMillis(Long.MAX_VALUE)
                                .build()
                        )
                        .setLayout(
                            LayoutElementBuilders.Layout.Builder()
                                .setRoot(defaultLayout)
                                .build()
                        )
                        .build()
                )
            }
            null -> {
                timelineBuilder.addTimelineEntry(
                    TimelineBuilders.TimelineEntry.Builder()
                        .setLayout(
                            LayoutElementBuilders.Layout.Builder()
                                .setRoot(defaultLayout)
                                .build()
                        )
                        .build()
                )
            }
        }

        TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setTileTimeline(timelineBuilder.build())
            .build()
    }

    private fun buildTileLayout(
        deviceParameters: DeviceParametersBuilders.DeviceParameters,
        buttonText: String,
        buttonBgColor: Int,
        buttonTextColor: Int,
        statusLine: String,
        subLine: String
    ): LayoutElementBuilders.LayoutElement {
        val logClickable = ModifiersBuilders.Clickable.Builder()
            .setId(ACTION_LOG_EVENT)
            .setOnClick(ActionBuilders.LoadAction.Builder().build())
            .build()

        val openAppClickable = ModifiersBuilders.Clickable.Builder()
            .setId(ACTION_OPEN_APP)
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(
                        ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(packageName)
                            .setClassName(MainActivity::class.java.name)
                            .build()
                    )
                    .build()
            )
            .build()

        val logButton = Button.Builder(this, logClickable)
            .setTextContent(buttonText, Typography.TYPOGRAPHY_TITLE3)
            .setContentDescription("Log Event")
            .setSize(dp(72f))
            .setButtonColors(
                ButtonColors(
                    argb(buttonBgColor),
                    argb(buttonTextColor)
                )
            )
            .build()

        val historyChip = CompactChip.Builder(
            this,
            "History",
            openAppClickable,
            deviceParameters
        ).build()

        val centerColumn = LayoutElementBuilders.Column.Builder()
            .setWidth(wrap())
            .setHeight(wrap())
            .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
            .addContent(logButton)
            .addContent(
                LayoutElementBuilders.Spacer.Builder()
                    .setHeight(dp(4f))
                    .build()
            )
            .addContent(
                Text.Builder(this, statusLine)
                    .setTypography(Typography.TYPOGRAPHY_BODY2)
                    .setColor(argb(COLOR_TEXT_PRIMARY))
                    .build()
            )
            .addContent(
                Text.Builder(this, subLine)
                    .setTypography(Typography.TYPOGRAPHY_CAPTION2)
                    .setColor(argb(COLOR_TEXT_SECONDARY))
                    .build()
            )
            .addContent(
                LayoutElementBuilders.Spacer.Builder()
                    .setHeight(dp(4f))
                    .build()
            )
            .addContent(historyChip)
            .build()

        return PrimaryLayout.Builder(deviceParameters)
            .setResponsiveContentInsetEnabled(true)
            .setPrimaryLabelTextContent(
                Text.Builder(this, "Event Tracker")
                    .setTypography(Typography.TYPOGRAPHY_CAPTION1)
                    .setColor(argb(COLOR_PRIMARY))
                    .build()
            )
            .setContent(
                LayoutElementBuilders.Box.Builder()
                    .setWidth(expand())
                    .setHeight(wrap())
                    .setHorizontalAlignment(LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER)
                    .addContent(centerColumn)
                    .build()
            )
            .build()
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> = serviceScope.future {
        ResourceBuilders.Resources.Builder()
            .setVersion(RESOURCES_VERSION)
            .build()
    }

    companion object {
        private const val RESOURCES_VERSION = "1"
        private const val FEEDBACK_DURATION_MS = 1_000L
        const val ACTION_LOG_EVENT = "action_log_event"
        const val ACTION_OPEN_APP = "action_open_app"

        private val mainHandler = Handler(Looper.getMainLooper())
        private var pendingResetRunnable: Runnable? = null

        private fun scheduleTileReset(context: Context, delayMs: Long) {
            val appContext = context.applicationContext
            pendingResetRunnable?.let { mainHandler.removeCallbacks(it) }
            val runnable = Runnable {
                getUpdater(appContext).requestUpdate(EventTrackerTileService::class.java)
                pendingResetRunnable = null
            }
            pendingResetRunnable = runnable
            mainHandler.postDelayed(runnable, delayMs)
        }

        private const val COLOR_PRIMARY = 0xFFA8C7FA.toInt()
        private const val COLOR_ON_PRIMARY = 0xFF062E6F.toInt()
        private const val COLOR_SUCCESS = 0xFF81C995.toInt()
        private const val COLOR_ON_SUCCESS = 0xFF073B1A.toInt()
        private const val COLOR_COOLDOWN = 0xFFFDD663.toInt()
        private const val COLOR_ON_COOLDOWN = 0xFF3E2800.toInt()
        private const val COLOR_TEXT_PRIMARY = 0xFFFFFFFF.toInt()
        private const val COLOR_TEXT_SECONDARY = 0xFFB0B8C4.toInt()
    }
}
