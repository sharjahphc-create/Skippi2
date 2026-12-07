package com.decio.skipii

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TvScrubTest {

    @Test
    fun scrubAcceleratorEscalates10s30s60sAndResetsOnReverseOrRelease() {
        var now = 0L
        val acc = TvScrubAccelerator(clockMs = { now })

        // First 3 presses stay at 10s
        assertEquals(TvScrubSteps.STEP_1_MS, acc.nextStepMs(direction = 1, repeatCount = 0))
        now += 150L
        assertEquals(TvScrubSteps.STEP_1_MS, acc.nextStepMs(direction = 1, repeatCount = 1))
        now += 150L
        assertEquals(TvScrubSteps.STEP_1_MS, acc.nextStepMs(direction = 1, repeatCount = 2))

        // 4th press escalates to 30s
        now += 150L
        assertEquals(TvScrubSteps.STEP_2_MS, acc.nextStepMs(direction = 1, repeatCount = 3))

        // 10th press escalates to 60s
        assertEquals(TvScrubSteps.STEP_3_MS, acc.nextStepMs(direction = 1, repeatCount = 9))

        // Reversing direction drops immediately back to 10s for fine control
        now += 100L
        assertEquals(TvScrubSteps.STEP_1_MS, acc.nextStepMs(direction = -1, repeatCount = 0))

        // Sustained hold time also escalates even on low-repeat-rate remotes
        now += TvScrubSteps.TIER_2_HOLD_MS
        assertEquals(TvScrubSteps.STEP_2_MS, acc.nextStepMs(direction = -1, repeatCount = 1))
        now += TvScrubSteps.TIER_3_HOLD_MS
        assertEquals(TvScrubSteps.STEP_3_MS, acc.nextStepMs(direction = -1, repeatCount = 2))

        // Explicit key release reset returns to 10s
        acc.reset()
        assertEquals(TvScrubSteps.STEP_1_MS, acc.currentStepMs)
        assertEquals(TvScrubSteps.STEP_1_MS, acc.nextStepMs(direction = -1, repeatCount = 0))
    }

    @Test
    fun chapterJumpNavigatesForwardAndBackwardAcrossBoundaries() {
        val chapters = listOf(
            Chapter(0L, "Intro"),
            Chapter(60_000L, "Setup"),
            Chapter(180_000L, "Deep Dive"),
            Chapter(300_000L, "Summary"),
        )

        // Channel Up from inside Intro -> Setup
        val next1 = tvChapterJumpTarget(chapters, positionMs = 25_000L, direction = 1)
        assertEquals(1, next1?.index)
        assertEquals("Setup", next1?.chapter?.title)
        assertEquals(60_000L, next1?.chapter?.startMs)

        // Channel Up from exact boundary of Setup -> Deep Dive
        val next2 = tvChapterJumpTarget(chapters, positionMs = 60_000L, direction = 1)
        assertEquals(2, next2?.index)
        assertEquals("Deep Dive", next2?.chapter?.title)

        // Channel Up from final chapter -> null (no jump past end)
        assertNull(tvChapterJumpTarget(chapters, positionMs = 310_000L, direction = 1))

        // Channel Down from Deep Dive -> Setup
        val prev1 = tvChapterJumpTarget(chapters, positionMs = 210_000L, direction = -1)
        assertEquals(1, prev1?.index)
        assertEquals("Setup", prev1?.chapter?.title)

        // Channel Down from Intro clamps to Intro start (0ms)
        val prev0 = tvChapterJumpTarget(chapters, positionMs = 15_000L, direction = -1)
        assertEquals(0, prev0?.index)
        assertEquals(0L, prev0?.chapter?.startMs)

        // Empty chapters returns null in both directions
        assertNull(tvChapterJumpTarget(emptyList(), positionMs = 30_000L, direction = 1))
        assertNull(tvChapterJumpTarget(emptyList(), positionMs = 30_000L, direction = -1))
    }

    @Test
    fun storyboardPrefetchSelectsCurrentNeighborAndQuickFallbackLazily() {
        val quick = Storyboard(
            urls = listOf("https://i.ytimg.com/sb/quick_0.jpg", "https://i.ytimg.com/sb/quick_1.jpg"),
            frameWidth = 80,
            frameHeight = 45,
            columns = 10,
            rows = 10,
            count = 200,
            msPerFrame = 5_000,
        )
        val sharp = Storyboard(
            urls = listOf(
                "https://i.ytimg.com/sb/sharp_0.jpg",
                "https://i.ytimg.com/sb/sharp_1.jpg",
                "https://i.ytimg.com/sb/sharp_2.jpg",
            ),
            frameWidth = 320,
            frameHeight = 180,
            columns = 5,
            rows = 5,
            count = 75,
            msPerFrame = 5_000,
        )

        // Scrubbing forward in sheet 1 (frame 30 = 150s): loads sharp_1, neighbor sharp_2, and quick_0
        val forward = tvStoryboardSheetsToPrefetch(
            boards = listOf(quick, sharp),
            targetMs = 150_000L,
            durationMs = 375_000L,
            direction = 1,
        )
        assertEquals(
            listOf(
                "https://i.ytimg.com/sb/sharp_1.jpg",
                "https://i.ytimg.com/sb/sharp_2.jpg",
                "https://i.ytimg.com/sb/quick_0.jpg",
            ),
            forward,
        )

        // Scrubbing backward in sheet 1: loads sharp_1, neighbor sharp_0, and quick_0
        val backward = tvStoryboardSheetsToPrefetch(
            boards = listOf(quick, sharp),
            targetMs = 150_000L,
            durationMs = 375_000L,
            direction = -1,
        )
        assertEquals(
            listOf(
                "https://i.ytimg.com/sb/sharp_1.jpg",
                "https://i.ytimg.com/sb/sharp_0.jpg",
                "https://i.ytimg.com/sb/quick_0.jpg",
            ),
            backward,
        )

        // Empty storyboards returns empty list cleanly
        assertEquals(emptyList<String>(), tvStoryboardSheetsToPrefetch(emptyList(), 10_000L, 100_000L, 1))
    }
}
