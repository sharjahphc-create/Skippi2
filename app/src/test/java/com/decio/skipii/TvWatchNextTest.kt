package com.decio.skipii

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvWatchNextTest {

    @Test
    fun finishedThresholdDropsVideosAbove95Percent() {
        val dur = 1_000_000L
        assertFalse(isWatchNextFinished(positionMs = 950_000L, durationMs = dur)) // exact 95% stays resumable
        assertTrue(isWatchNextFinished(positionMs = 950_001L, durationMs = dur))  // >95% is finished
        assertTrue(isWatchNextFinished(positionMs = dur, durationMs = dur))
        assertTrue(isWatchNextFinished(positionMs = Long.MAX_VALUE, durationMs = dur))
        assertFalse(isWatchNextFinished(positionMs = 50_000L, durationMs = 0L))
    }

    @Test
    fun entryMappingRespectsGuestLiveBoundsAndDeepLinkRoundTrip() {
        val now = 1_700_000_000_000L
        val valid = toWatchNextEntry(
            personId = People.MAIN,
            isGuest = false,
            videoId = "dQw4w9WgXcQ",
            title = "Cinematic Essay",
            channel = "Film Lab",
            thumbnail = null,
            positionMs = 125_400L,
            durationMs = 600_000L,
            isLive = false,
            nowMs = now,
        )
        assertNotNull(valid)
        assertEquals("main:dQw4w9WgXcQ", valid!!.internalProviderId)
        assertEquals("main", watchNextPersonOf(valid.internalProviderId))
        assertEquals("dQw4w9WgXcQ", watchNextVideoOf(valid.internalProviderId))
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/hqdefault.jpg", valid.thumbnailUrl)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=125s", valid.deepLinkUrl)

        // Deep link parses back cleanly through MainActivity's existing YouTube-link router.
        assertEquals(LinkTarget.Video("dQw4w9WgXcQ"), linkTarget(valid.deepLinkUrl, currentId = null))
        assertEquals(125_000L, linkStartMs(valid.deepLinkUrl))
        assertEquals(LinkTarget.Seek(125_000L), linkTarget(valid.deepLinkUrl, currentId = "dQw4w9WgXcQ"))

        // Guest must never publish Watch Next entries.
        assertNull(
            toWatchNextEntry(
                personId = People.MAIN,
                isGuest = true,
                videoId = "dQw4w9WgXcQ",
                title = "Cinematic Essay",
                channel = "Film Lab",
                thumbnail = null,
                positionMs = 125_000L,
                durationMs = 600_000L,
                isLive = false,
                nowMs = now,
            ),
        )
        assertNull(
            toWatchNextEntry(
                personId = People.GUEST,
                isGuest = false,
                videoId = "dQw4w9WgXcQ",
                title = "Cinematic Essay",
                channel = "Film Lab",
                thumbnail = null,
                positionMs = 125_000L,
                durationMs = 600_000L,
                isLive = false,
                nowMs = now,
            ),
        )

        // Live streams, <10s barely started, and >95% finished are excluded.
        assertNull(toWatchNextEntry(People.MAIN, false, "dQw4w9WgXcQ", "Live", "Ch", null, 60_000L, 600_000L, isLive = true, nowMs = now))
        assertNull(toWatchNextEntry(People.MAIN, false, "dQw4w9WgXcQ", "Early", "Ch", null, 5_000L, 600_000L, isLive = false, nowMs = now))
        assertNull(toWatchNextEntry(People.MAIN, false, "dQw4w9WgXcQ", "Done", "Ch", null, 575_000L, 600_000L, isLive = false, nowMs = now))
    }

    @Test
    fun buildWatchNextEntriesOrdersRecentJoinsResumeAndClearsForGuest() {
        val now = 2_000_000_000_000L
        val recent = listOf(
            video("vid00000001", "Newest Partial", "Chan A", 600),
            video("vid00000002", "Finished One", "Chan B", 600),
            video("vid00000003", "Older Partial", "Chan C", 1200),
        )
        val session = listOf(
            SavedSession.Entry("vid00000004", "From Saved Session", "Chan D", "https://img/4.jpg", 500),
        )
        val positions = mapOf(
            "vid00000001" to (120_000L to 600_000L), // 20% -> include
            "vid00000002" to (580_000L to 600_000L), // 96.7% -> exclude
            "vid00000003" to (300_000L to 1_200_000L), // 25% -> include
            "vid00000004" to (90_000L to 500_000L), // 18% -> include via SavedSession fallback
        )

        val entries = buildWatchNextEntries(
            personId = "p2",
            isGuest = false,
            positions = positions,
            recentVideos = recent,
            savedSession = session,
            nowMs = now,
        )
        assertEquals(listOf("vid00000001", "vid00000003", "vid00000004"), entries.map { it.videoId })
        assertEquals(listOf("p2:vid00000001", "p2:vid00000003", "p2:vid00000004"), entries.map { it.internalProviderId })
        assertTrue(entries[0].lastEngagedTimeUtcMs > entries[1].lastEngagedTimeUtcMs)
        assertTrue(entries[1].lastEngagedTimeUtcMs > entries[2].lastEngagedTimeUtcMs)

        // Switching to Guest yields an empty Watch Next list.
        val guestEntries = buildWatchNextEntries(
            personId = People.GUEST,
            isGuest = true,
            positions = positions,
            recentVideos = recent,
            savedSession = session,
            nowMs = now,
        )
        assertTrue(guestEntries.isEmpty())
    }

    @Test
    fun reconcilePlanDeletesOtherPeopleDuplicatesAndFinishedRows() {
        val desired = listOf(
            WatchNextEntry("main", "vidA0000001", "Title A", "Ch", "https://img/a.jpg", 600_000L, 120_000L, 1000L),
        )
        val existing = listOf(
            10L to "main:vidA0000001",   // keep & update
            11L to "main:vidA0000001",   // duplicate -> delete
            12L to "main:vidFinished",   // no longer unfinished -> delete
            13L to "p2:vidOtherPerson",  // belongs to another/removed person -> delete
            14L to null,                 // orphaned row -> delete
        )

        val plan = planWatchNextReconcile(existing, desired)
        assertEquals(desired, plan.toUpsert)
        assertEquals(listOf(11L, 12L, 13L, 14L), plan.toDeleteRowIds)

        // Switching to Guest (empty desired list) deletes every existing Skipii Watch Next row.
        val guestPlan = planWatchNextReconcile(existing, emptyList())
        assertTrue(guestPlan.toUpsert.isEmpty())
        assertEquals(listOf(10L, 11L, 12L, 13L, 14L), guestPlan.toDeleteRowIds)
    }

    private fun video(id: String, title: String, channel: String, durationSec: Long) = VideoItem(
        id = id,
        title = title,
        channel = channel,
        channelUrl = null,
        thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        avatar = null,
        durationSec = durationSec,
        views = -1,
        uploaded = null,
    )
}
