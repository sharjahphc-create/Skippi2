package com.decio.skipii

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/**
 * Pure TV scrub-acceleration, chapter-jump, and lazy storyboard sheet selection helpers.
 * Separated from [TvPlayer] so every timing tier and chapter boundary can be verified in JVM unit tests.
 */
object TvScrubSteps {
    const val STEP_1_MS = 10_000L
    const val STEP_2_MS = 30_000L
    const val STEP_3_MS = 60_000L

    /** Repeat count or consecutive same-direction presses that escalate 10s → 30s → 60s. */
    const val TIER_2_PRESSES = 4
    const val TIER_3_PRESSES = 10

    /** Continuous hold time thresholds (ms) so slow-repeat TV remotes also escalate cleanly. */
    const val TIER_2_HOLD_MS = 1_200L
    const val TIER_3_HOLD_MS = 2_800L
}

/**
 * Escalates D-pad Left/Right hold steps through 10s → 30s → 60s while scrubbing in one direction.
 * Reversing direction or releasing the key ([reset]) immediately drops back to 10s for fine control.
 */
class TvScrubAccelerator(private val clockMs: () -> Long = { System.currentTimeMillis() }) {
    private var lastDirection = 0
    private var holdStartedAtMs = 0L
    private var streakCount = 0

    var currentStepMs: Long = TvScrubSteps.STEP_1_MS
        private set

    fun nextStepMs(direction: Int, repeatCount: Int): Long {
        val dir = if (direction < 0) -1 else 1
        val now = clockMs()
        if (dir != lastDirection) {
            lastDirection = dir
            holdStartedAtMs = now
            streakCount = 0
        }
        streakCount++
        val heldMs = (now - holdStartedAtMs).coerceAtLeast(0L)
        val effectiveCount = maxOf(streakCount, repeatCount + 1)
        val step = when {
            effectiveCount >= TvScrubSteps.TIER_3_PRESSES || heldMs >= TvScrubSteps.TIER_3_HOLD_MS -> TvScrubSteps.STEP_3_MS
            effectiveCount >= TvScrubSteps.TIER_2_PRESSES || heldMs >= TvScrubSteps.TIER_2_HOLD_MS -> TvScrubSteps.STEP_2_MS
            else -> TvScrubSteps.STEP_1_MS
        }
        currentStepMs = step
        return step
    }

    fun reset() {
        lastDirection = 0
        holdStartedAtMs = 0L
        streakCount = 0
        currentStepMs = TvScrubSteps.STEP_1_MS
    }
}

data class TvChapterJump(
    val index: Int,
    val total: Int,
    val chapter: Chapter,
)

/** Index of the chapter active at [positionMs], or -1 if [chapters] is empty or before the first chapter. */
internal fun tvCurrentChapterIndex(chapters: List<Chapter>, positionMs: Long): Int {
    if (chapters.isEmpty()) return -1
    return chapters.indexOfLast { it.startMs <= positionMs }
}

/**
 * Computes the destination chapter for TV remote Channel Up ([direction] > 0) and Channel Down ([direction] < 0).
 * - Channel Up advances strictly to the next chapter (null if already on the final chapter).
 * - Channel Down steps to the previous chapter (clamping to the start of the first chapter if already in chapter 0).
 */
internal fun tvChapterJumpTarget(
    chapters: List<Chapter>,
    positionMs: Long,
    direction: Int,
): TvChapterJump? {
    if (chapters.isEmpty() || direction == 0) return null
    val current = tvCurrentChapterIndex(chapters, positionMs)
    val targetIndex = if (direction > 0) {
        val next = current + 1
        if (next >= chapters.size) return null else next
    } else {
        when {
            current <= 0 -> 0
            else -> current - 1
        }
    }
    return TvChapterJump(index = targetIndex, total = chapters.size, chapter = chapters[targetIndex])
}

/**
 * Computes the minimal set of storyboard sprite sheet URLs to load lazily while scrubbing at [targetMs]:
 * 1. The sharpest level's sheet for [targetMs]
 * 2. One adjacent sharp sheet in [direction] (so holding Left/Right crosses sheet boundaries seamlessly)
 * 3. The smaller "quick" fallback level's sheet for [targetMs] (shown immediately while the sharp sheet decodes)
 */
internal fun tvStoryboardSheetsToPrefetch(
    boards: List<Storyboard>,
    targetMs: Long,
    durationMs: Long,
    direction: Int,
): List<String> {
    if (boards.isEmpty() || durationMs <= 0L) return emptyList()
    val best = boards.last()
    val quick = boards.firstOrNull { it.frameWidth >= 80 && it !== best }
    val urls = LinkedHashSet<String>(3)
    best.frameAt(targetMs, durationMs)?.let { current ->
        urls += current.url
        val idx = best.urls.indexOf(current.url)
        if (idx >= 0) {
            val neighborIdx = idx + if (direction < 0) -1 else 1
            best.urls.getOrNull(neighborIdx)?.let { urls += it }
        }
    }
    quick?.frameAt(targetMs, durationMs)?.let { urls += it.url }
    return urls.toList()
}

/**
 * Floating scrub preview card positioned above the [TvTrack] knob.
 * Displays the lazily loaded storyboard thumbnail (sharp with instant quick-level fallback),
 * formatted landing timestamp, active acceleration step badge (10s / 30s / 60s), current chapter name,
 * and SponsorBlock category pill when hovering over a marked segment.
 */
@Composable
internal fun TvScrubPreview(
    scrubMs: Long,
    durationMs: Long,
    trackWidthPx: Int,
    stepMs: Long,
    direction: Int,
    chapterTitle: String?,
    sponsorSegment: SponsorBlock.Segment?,
    boards: List<Storyboard>,
    sheets: StoryboardSheets,
) {
    val c = MaterialTheme.colorScheme
    val safeDuration = durationMs.coerceAtLeast(1L)
    val best = boards.lastOrNull()
    val quick = remember(boards) { boards.firstOrNull { it.frameWidth >= 80 && it !== best } }

    // Lazily request only the active sheet, its immediate neighbor in the scrub direction, and quick fallback.
    val prefetchUrls = remember(boards, scrubMs, safeDuration, direction) {
        tvStoryboardSheetsToPrefetch(boards, scrubMs, safeDuration, direction)
    }
    LaunchedEffect(prefetchUrls) {
        prefetchUrls.forEach(sheets::request)
    }

    val sharpFrame = best?.frameAt(scrubMs, safeDuration)
    val quickFrame = quick?.frameAt(scrubMs, safeDuration)
    val lastRendered = remember(boards) { arrayOfNulls<Pair<ImageBitmap, StoryboardFrame>>(1) }
    val activeFrame: Pair<ImageBitmap, StoryboardFrame>? =
        sharpFrame?.let { f -> sheets.get(f.url)?.let { it to f } }
            ?: quickFrame?.let { f -> sheets.get(f.url)?.let { it to f } }
    if (activeFrame != null) lastRendered[0] = activeFrame
    val drawnFrame = activeFrame ?: lastRendered[0]

    val frameW = 248.dp
    Column(
        modifier = Modifier
            .layout { measurable, _ ->
                val placeable = measurable.measure(Constraints.fixedWidth(frameW.roundToPx()))
                layout(0, 0) {
                    val fraction = (scrubMs.toFloat() / safeDuration).coerceIn(0f, 1f)
                    val x = (trackWidthPx * fraction - placeable.width / 2f)
                        .coerceIn(0f, (trackWidthPx - placeable.width).toFloat().coerceAtLeast(0f))
                    placeable.place(x.roundToInt(), -placeable.height - 8.dp.roundToPx())
                }
            }
            .testTag("tv_scrub_preview"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (boards.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(16f / 9f)
                    .graphicsLayer {
                        shape = RoundedCornerShape(14.dp)
                        clip = true
                        shadowElevation = 14.dp.toPx()
                        ambientShadowColor = Color.Black
                        spotShadowColor = Color.Black
                    }
                    .background(CinematicColors.CardElevated)
                    .drawBehind {
                        val (image, frame) = drawnFrame ?: return@drawBehind
                        drawStoryboardFrame(image, frame)
                    },
            ) {
                if (sponsorSegment != null) {
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(8.dp)
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.78f))
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(sponsorSegment.category.color),
                        )
                        Text(
                            text = stringResource(sponsorSegment.category.labelRes),
                            color = Color.White,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        // Timestamp + active hold-acceleration step pill (10s / 30s / 60s)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = formatDuration(scrubMs),
                color = Color.White,
                fontSize = 18.sp,
                fontWeight = FontWeight.ExtraBold,
            )
            if (stepMs > TvScrubSteps.STEP_1_MS) {
                val sign = if (direction < 0) "−" else "+"
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(c.primary)
                        .padding(horizontal = 10.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = sign + stringResource(R.string.tv_scrub_step_sec, (stepMs / 1000L).toInt()),
                        color = c.onPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.ExtraBold,
                    )
                }
            }
        }

        // Current chapter name directly over the knob (TV-legible 15sp)
        if (!chapterTitle.isNullOrBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(
                text = chapterTitle,
                color = Color.White.copy(alpha = 0.92f),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .testTag("tv_scrub_chapter_name"),
            )
        }
    }
}
