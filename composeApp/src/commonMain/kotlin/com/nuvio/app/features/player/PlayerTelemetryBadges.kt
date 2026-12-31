package com.nuvio.app.features.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeContent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.nuvio.app.core.ui.NuvioLoadingIndicator
import com.nuvio.app.core.ui.nuvioTypeScale
import com.nuvio.app.features.watchprogress.WatchProgressClock
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.player_buffering_label
import nuvio.composeapp.generated.resources.player_buffering_percent
import org.jetbrains.compose.resources.stringResource
import kotlin.math.abs
import kotlin.math.roundToInt

// Fork: Real buffering indicator + live adaptive bitrate telemetry badges.

internal enum class BitrateTrend {
    NONE,
    UP,
    DOWN,
}

internal data class PlayerTelemetryState(
    val isBuffering: Boolean = false,
    val bufferPercent: Int? = null,
    val bitrateBps: Long = 0L,
    val bitrateTrend: BitrateTrend = BitrateTrend.NONE,
)

/**
 * Throttles bitrate and buffer-percentage UI updates to at most once every [minIntervalMs]
 * (1–2 seconds) while letting real buffering start/stop transitions pass through immediately.
 */
internal class PlayerTelemetryThrottler(
    private val minIntervalMs: Long = DEFAULT_THROTTLE_INTERVAL_MS,
) {
    private var lastSampleEpochMs: Long = Long.MIN_VALUE
    private var lastState: PlayerTelemetryState = PlayerTelemetryState()
    private var lastSignificantBitrateBps: Long = 0L

    fun onSnapshot(
        snapshot: PlayerPlaybackSnapshot,
        nowEpochMs: Long = WatchProgressClock.nowEpochMs(),
    ): PlayerTelemetryState {
        val nextPercent = computeBufferedProgressPercent(
            bufferPercent = snapshot.bufferPercent,
            bufferedPositionMs = snapshot.bufferedPositionMs,
            durationMs = snapshot.durationMs,
        )
        val bufferingChanged = snapshot.isBuffering != lastState.isBuffering
        val intervalElapsed = lastSampleEpochMs == Long.MIN_VALUE ||
            (nowEpochMs - lastSampleEpochMs) >= minIntervalMs

        if (!bufferingChanged && !intervalElapsed) {
            return lastState
        }

        val validBitrateBps = snapshot.bitrateBps.takeIf { it >= MIN_DISPLAY_BITRATE_BPS } ?: 0L
        val nextTrend = when {
            validBitrateBps <= 0L -> BitrateTrend.NONE
            lastSignificantBitrateBps <= 0L -> BitrateTrend.NONE
            else -> computeBitrateTrend(lastSignificantBitrateBps, validBitrateBps)
        }
        val nextBitrateBps = if (intervalElapsed || lastState.bitrateBps <= 0L) {
            if (validBitrateBps > 0L && (nextTrend != BitrateTrend.NONE || lastSignificantBitrateBps <= 0L)) {
                lastSignificantBitrateBps = validBitrateBps
            } else if (validBitrateBps <= 0L) {
                lastSignificantBitrateBps = 0L
            }
            validBitrateBps
        } else {
            lastState.bitrateBps
        }

        val updated = PlayerTelemetryState(
            isBuffering = snapshot.isBuffering,
            bufferPercent = if (snapshot.isBuffering) nextPercent else null,
            bitrateBps = nextBitrateBps,
            bitrateTrend = if (intervalElapsed || nextBitrateBps == 0L) nextTrend else lastState.bitrateTrend,
        )
        if (intervalElapsed) {
            lastSampleEpochMs = nowEpochMs
        }
        lastState = updated
        return updated
    }

    fun reset() {
        lastSampleEpochMs = Long.MIN_VALUE
        lastState = PlayerTelemetryState()
        lastSignificantBitrateBps = 0L
    }

    companion object {
        const val DEFAULT_THROTTLE_INTERVAL_MS = 1_250L
    }
}

internal const val MIN_DISPLAY_BITRATE_BPS = 1_000L
private const val BITRATE_TREND_MIN_DELTA_BPS = 50_000L
private const val BITRATE_TREND_MIN_RATIO = 0.05

/**
 * Formats a real stream bitrate in bps into a compact Mbps/Kbps label.
 * Returns null when bitrate metadata is unavailable (<= 0 or < 1 Kbps).
 */
internal fun formatBitrate(bitrateBps: Long): String? {
    if (bitrateBps < MIN_DISPLAY_BITRATE_BPS) return null
    return if (bitrateBps >= 1_000_000L) {
        val tenths = ((bitrateBps / 100_000.0).roundToInt())
        val whole = tenths / 10
        val fraction = tenths % 10
        "$whole.$fraction Mbps"
    } else {
        val kbps = (bitrateBps / 1_000.0).roundToInt().coerceAtLeast(1)
        "$kbps Kbps"
    }
}

internal fun computeBufferedProgressPercent(
    bufferPercent: Int,
    bufferedPositionMs: Long,
    durationMs: Long,
): Int? = when {
    bufferPercent in 0..100 -> bufferPercent
    durationMs > 0L && bufferedPositionMs >= 0L ->
        ((bufferedPositionMs.toDouble() / durationMs.toDouble()) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
    else -> null
}

internal fun computeBitrateTrend(previousBps: Long, currentBps: Long): BitrateTrend {
    if (previousBps <= 0L || currentBps <= 0L) return BitrateTrend.NONE
    val delta = currentBps - previousBps
    val minDelta = maxOf(
        BITRATE_TREND_MIN_DELTA_BPS.toDouble(),
        previousBps.toDouble() * BITRATE_TREND_MIN_RATIO,
    )
    if (abs(delta.toDouble()) < minDelta) return BitrateTrend.NONE
    return if (delta > 0L) BitrateTrend.UP else BitrateTrend.DOWN
}

@Composable
internal fun BoxScope.PlayerTelemetryOverlay(
    telemetry: PlayerTelemetryState,
    showBufferingBadge: Boolean,
    showBitrateBadge: Boolean,
    horizontalSafePadding: Dp,
    horizontalPadding: Dp,
    topBadgeOffset: Dp,
) {
    // Top-center: Real buffering indicator (neutral transparent gray pill).
    PlayerBufferingBadge(
        visible = showBufferingBadge && telemetry.isBuffering,
        progressPercent = telemetry.bufferPercent,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .windowInsetsPadding(WindowInsets.safeContent.only(WindowInsetsSides.Top))
            .padding(top = topBadgeOffset, start = horizontalSafePadding + horizontalPadding, end = horizontalSafePadding + horizontalPadding),
    )

    // Top-end: Live bitrate badge (distinct solid accent pill with network icon + trend arrow).
    PlayerBitrateBadge(
        visible = showBitrateBadge && telemetry.bitrateBps >= MIN_DISPLAY_BITRATE_BPS,
        bitrateBps = telemetry.bitrateBps,
        trend = telemetry.bitrateTrend,
        modifier = Modifier
            .align(Alignment.TopEnd)
            .windowInsetsPadding(WindowInsets.safeContent.only(WindowInsetsSides.Top))
            .padding(top = topBadgeOffset, end = horizontalSafePadding + horizontalPadding),
    )
}

@Composable
internal fun PlayerBufferingBadge(
    visible: Boolean,
    progressPercent: Int?,
    modifier: Modifier = Modifier,
) {
    val isDark = isSystemInDarkTheme()
    val containerColor = if (isDark) {
        Color(0xFF1F2429).copy(alpha = 0.80f)
    } else {
        Color(0xFFF1F5F9).copy(alpha = 0.90f)
    }
    val contentColor = if (isDark) Color.White else Color(0xFF111827)
    val borderColor = if (isDark) {
        Color.White.copy(alpha = 0.16f)
    } else {
        Color(0xFF0F172A).copy(alpha = 0.12f)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 160)),
        exit = fadeOut(animationSpec = tween(durationMillis = 180)),
        modifier = modifier,
    ) {
        Surface(
            color = containerColor,
            contentColor = contentColor,
            shape = RoundedCornerShape(50),
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                NuvioLoadingIndicator(
                    color = contentColor,
                    size = 14.dp,
                    active = visible,
                )
                val label = if (progressPercent != null) {
                    stringResource(Res.string.player_buffering_percent, progressPercent)
                } else {
                    stringResource(Res.string.player_buffering_label)
                }
                Text(
                    text = label,
                    style = MaterialTheme.nuvioTypeScale.labelSm.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun PlayerBitrateBadge(
    visible: Boolean,
    bitrateBps: Long,
    trend: BitrateTrend,
    modifier: Modifier = Modifier,
) {
    val label = formatBitrate(bitrateBps) ?: return
    val isDark = isSystemInDarkTheme()
    val containerColor = if (isDark) {
        Color(0xFF0B4F6C).copy(alpha = 0.88f)
    } else {
        Color(0xFF0284C7).copy(alpha = 0.92f)
    }
    val contentColor = Color.White
    val borderColor = if (isDark) {
        Color(0xFF38BDF8).copy(alpha = 0.45f)
    } else {
        Color.White.copy(alpha = 0.35f)
    }
    val trendColor = when (trend) {
        BitrateTrend.UP -> if (isDark) Color(0xFF34D399) else Color(0xFFA7F3D0)
        BitrateTrend.DOWN -> if (isDark) Color(0xFFFBBF24) else Color(0xFFFDE68A)
        BitrateTrend.NONE -> contentColor
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(animationSpec = tween(durationMillis = 180)),
        exit = fadeOut(animationSpec = tween(durationMillis = 200)),
        modifier = modifier,
    ) {
        Surface(
            color = containerColor,
            contentColor = contentColor,
            shape = RoundedCornerShape(50),
            border = BorderStroke(1.dp, borderColor),
            tonalElevation = 0.dp,
            shadowElevation = 2.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.NetworkCheck,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(14.dp),
                )
                Text(
                    text = label,
                    style = MaterialTheme.nuvioTypeScale.labelSm.copy(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                )
                when (trend) {
                    BitrateTrend.UP -> Icon(
                        imageVector = Icons.Rounded.ArrowUpward,
                        contentDescription = null,
                        tint = trendColor,
                        modifier = Modifier.size(13.dp),
                    )
                    BitrateTrend.DOWN -> Icon(
                        imageVector = Icons.Rounded.ArrowDownward,
                        contentDescription = null,
                        tint = trendColor,
                        modifier = Modifier.size(13.dp),
                    )
                    BitrateTrend.NONE -> Unit
                }
            }
        }
    }
}
