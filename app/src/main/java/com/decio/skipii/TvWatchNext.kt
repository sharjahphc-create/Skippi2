package com.decio.skipii

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.tvprovider.media.tv.TvContractCompat
import androidx.tvprovider.media.tv.WatchNextProgram
import java.util.concurrent.Executors

/**
 * Pure mapping and reconciliation rules for the Google TV / Android TV "Continue Watching" row
 * (WatchNextProgram). Kept free of Android framework calls so every edge case (>95% completion,
 * Guest privacy, person removal, deep-link formatting, and row reconciliation) is unit-tested on JVM.
 */
internal const val WATCH_NEXT_FINISHED_FRACTION = 0.95
internal const val WATCH_NEXT_MIN_POSITION_MS = 10_000L
internal const val WATCH_NEXT_MAX_ITEMS = 12

internal data class WatchNextEntry(
    val personId: String,
    val videoId: String,
    val title: String,
    val channel: String,
    val thumbnailUrl: String,
    val durationMs: Long,
    val positionMs: Long,
    val lastEngagedTimeUtcMs: Long,
) {
    /** Namespaces each Watch Next row by person so switching or removing a person cleans up precisely. */
    val internalProviderId: String get() = watchNextProviderId(personId, videoId)

    /** Standard YouTube watch URL with saved timestamp, handled by MainActivity's IncomingLinks flow. */
    val deepLinkUrl: String get() = watchNextDeepLink(videoId, positionMs)
}

internal data class WatchNextReconcilePlan(
    val toUpsert: List<WatchNextEntry>,
    val toDeleteRowIds: List<Long>,
)

/** True once more than 95% of [durationMs] has been watched (strictly > 0.95), or playback hit the end. */
internal fun isWatchNextFinished(positionMs: Long, durationMs: Long): Boolean {
    if (durationMs <= 0L) return false
    if (positionMs >= durationMs) return true
    return positionMs.toDouble() / durationMs.toDouble() > WATCH_NEXT_FINISHED_FRACTION
}

internal fun watchNextProviderId(personId: String, videoId: String): String = "$personId:$videoId"

internal fun watchNextPersonOf(internalProviderId: String?): String? {
    val raw = internalProviderId?.takeIf { it.contains(':') } ?: return null
    return raw.substringBefore(':').takeIf { it.isNotBlank() }
}

internal fun watchNextVideoOf(internalProviderId: String?): String? {
    val raw = internalProviderId?.takeIf { it.contains(':') } ?: return null
    return raw.substringAfter(':').takeIf { it.isNotBlank() }
}

internal fun watchNextThumbnailUrl(videoId: String, thumbnail: String?): String =
    thumbnail?.takeIf { it.isNotBlank() } ?: "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

/**
 * Builds a YouTube watch link carrying the saved resume offset so tapping a Google TV Watch Next card
 * routes straight into Skipii's existing YouTube-link intent handler ([IncomingLinks] in MainActivity).
 */
internal fun watchNextDeepLink(videoId: String, positionMs: Long): String {
    val sec = (positionMs / 1000L).coerceAtLeast(0L)
    return if (sec > 0L) "https://www.youtube.com/watch?v=$videoId&t=${sec}s"
    else "https://www.youtube.com/watch?v=$videoId"
}

/**
 * Maps a single playback snapshot to a [WatchNextEntry], or null when it should not be published
 * (Guest active, live stream, barely started < 10 s, finished > 95%, or missing title/duration).
 */
internal fun toWatchNextEntry(
    personId: String,
    isGuest: Boolean,
    videoId: String,
    title: String,
    channel: String,
    thumbnail: String?,
    positionMs: Long,
    durationMs: Long,
    isLive: Boolean,
    nowMs: Long,
): WatchNextEntry? {
    if (isGuest || personId == People.GUEST || personId.isBlank()) return null
    if (isLive || videoId.isBlank() || title.isBlank()) return null
    if (durationMs <= 0L) return null
    if (positionMs < WATCH_NEXT_MIN_POSITION_MS) return null
    if (isWatchNextFinished(positionMs, durationMs)) return null
    return WatchNextEntry(
        personId = personId,
        videoId = videoId,
        title = title.trim(),
        channel = channel.trim(),
        thumbnailUrl = watchNextThumbnailUrl(videoId, thumbnail),
        durationMs = durationMs,
        positionMs = positionMs.coerceIn(0L, durationMs),
        lastEngagedTimeUtcMs = nowMs,
    )
}

/**
 * Builds the active person's ordered Watch Next list from [ResumeStore.positions], [RecentVideos.items],
 * and [SavedSession.Entry] metadata. Always empty for Guest so Guest never exposes or publishes history.
 */
internal fun buildWatchNextEntries(
    personId: String,
    isGuest: Boolean,
    positions: Map<String, Pair<Long, Long>>,
    recentVideos: List<VideoItem>,
    savedSession: List<SavedSession.Entry>,
    nowMs: Long,
    maxItems: Int = WATCH_NEXT_MAX_ITEMS,
): List<WatchNextEntry> {
    if (isGuest || personId == People.GUEST || personId.isBlank()) return emptyList()

    // RecentVideos is newest-first; SavedSession fills in anything paused before RecentVideos recorded it.
    val orderedMeta = LinkedHashMap<String, VideoMeta>()
    for (v in recentVideos) {
        if (v.id.isNotBlank() && v.title.isNotBlank() && !v.live) {
            orderedMeta.putIfAbsent(v.id, VideoMeta(v.title, v.channel, v.thumbnail, v.durationSec * 1000L))
        }
    }
    for (s in savedSession) {
        if (s.id.isNotBlank() && s.title.isNotBlank()) {
            orderedMeta.putIfAbsent(s.id, VideoMeta(s.title, s.channel, s.thumbnail, s.durationSec * 1000L))
        }
    }

    val out = ArrayList<WatchNextEntry>(minOf(maxItems, orderedMeta.size))
    var rank = 0
    for ((id, meta) in orderedMeta) {
        if (out.size >= maxItems) break
        val spot = positions[id] ?: continue
        val posMs = spot.first
        val durMs = if (spot.second > 0L) spot.second else meta.durationMs
        val entry = toWatchNextEntry(
            personId = personId,
            isGuest = false,
            videoId = id,
            title = meta.title,
            channel = meta.channel,
            thumbnail = meta.thumbnail,
            positionMs = posMs,
            durationMs = durMs,
            isLive = false,
            // Monotonically descending timestamps keep Google TV's Continue Watching order newest-first.
            nowMs = nowMs - rank * 1_000L,
        ) ?: continue
        out += entry
        rank++
    }
    return out
}

private data class VideoMeta(
    val title: String,
    val channel: String,
    val thumbnail: String?,
    val durationMs: Long,
)

/**
 * Diffs existing TvProvider Watch Next rows `(rowId, internalProviderId)` against [desired].
 * Any row not in [desired] (other person, Guest switch, finished >95%, or duplicate) is marked for deletion.
 */
internal fun planWatchNextReconcile(
    existing: List<Pair<Long, String?>>,
    desired: List<WatchNextEntry>,
): WatchNextReconcilePlan {
    val wantedIds = desired.mapTo(HashSet()) { it.internalProviderId }
    val seenWanted = HashSet<String>()
    val toDelete = ArrayList<Long>()
    for ((rowId, providerId) in existing) {
        if (providerId == null || providerId !in wantedIds || !seenWanted.add(providerId)) {
            toDelete += rowId
        }
    }
    return WatchNextReconcilePlan(toUpsert = desired, toDeleteRowIds = toDelete)
}

/**
 * Publishes Skipii's "Continue Watching" row into Google TV / Android TV's Watch Next provider
 * (`androidx.tvprovider`). Strictly a no-op on phones/tablets ([Context.isTv]) and never publishes
 * history for Guest. All ContentResolver I/O runs serially off the main thread.
 */
object TvWatchNext {
    private const val TAG = "Skipii"
    private val io = Executors.newSingleThreadExecutor { r ->
        Thread(r, "skipii-watch-next").apply { isDaemon = true }
    }

    private val PROJECTION = arrayOf(
        TvContractCompat.WatchNextPrograms._ID,
        TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID,
    )

    /**
     * Called when playback pauses, stops, or leaves a video. Updates or adds the Watch Next card
     * for the active non-Guest person, or removes it if the video finished (>95%) or isn't resumable.
     */
    fun onPlaybackPausedOrStopped(
        context: Context,
        videoId: String,
        title: String,
        channel: String,
        thumbnail: String?,
        positionMs: Long,
        durationMs: Long,
        isLive: Boolean,
    ) {
        if (!context.isTv() || videoId.isBlank()) return
        val app = context.applicationContext
        val personId = People.activeId
        val guest = People.isGuest
        if (guest || personId == People.GUEST) return

        val resolvedTitle = title.ifBlank {
            RecentVideos.items.firstOrNull { it.id == videoId }?.title
                ?: SavedSession.load().firstOrNull { it.id == videoId }?.title
                ?: ""
        }
        val resolvedChannel = channel.ifBlank {
            RecentVideos.items.firstOrNull { it.id == videoId }?.channel
                ?: SavedSession.load().firstOrNull { it.id == videoId }?.channel
                ?: ""
        }
        val resolvedThumb = thumbnail?.takeIf { it.isNotBlank() }
            ?: RecentVideos.items.firstOrNull { it.id == videoId }?.thumbnail
            ?: SavedSession.load().firstOrNull { it.id == videoId }?.thumbnail

        val entry = toWatchNextEntry(
            personId = personId,
            isGuest = false,
            videoId = videoId,
            title = resolvedTitle,
            channel = resolvedChannel,
            thumbnail = resolvedThumb,
            positionMs = positionMs,
            durationMs = durationMs,
            isLive = isLive,
            nowMs = System.currentTimeMillis(),
        )
        val providerId = watchNextProviderId(personId, videoId)
        io.execute {
            if (entry == null) {
                deleteByProviderId(app, providerId)
            } else {
                upsertEntry(app, entry)
            }
        }
    }

    /** Removes a single video from the Watch Next row (e.g. finished >95% or STATE_ENDED). */
    fun removeVideo(context: Context, videoId: String, personId: String = People.activeId) {
        if (!context.isTv() || videoId.isBlank() || personId == People.GUEST) return
        val app = context.applicationContext
        val providerId = watchNextProviderId(personId, videoId)
        io.execute { deleteByProviderId(app, providerId) }
    }

    /** Removes every Watch Next card previously published for a removed person ([People.remove]). */
    fun removeForPerson(context: Context, personId: String) {
        if (!context.isTv() || personId.isBlank()) return
        val app = context.applicationContext
        io.execute {
            val rows = queryExistingRows(app)
            rows.filter { watchNextPersonOf(it.second) == personId }
                .forEach { deleteRowById(app, it.first) }
        }
    }

    /**
     * Reconciles the Google TV Watch Next row with the active person's [ResumeStore] + [RecentVideos].
     * Switching to Guest clears all Skipii Watch Next entries; switching back restores the person's row.
     */
    fun syncActivePerson(context: Context) {
        if (!context.isTv()) return
        val app = context.applicationContext
        // Snapshot per-person Compose/SharedPreferences state on the calling thread before hopping to IO.
        val personId = People.activeId
        val guest = People.isGuest
        val positions = ResumeStore.positions.toMap()
        val recent = RecentVideos.items.toList()
        val session = SavedSession.load()
        val nowMs = System.currentTimeMillis()

        io.execute {
            val desired = buildWatchNextEntries(
                personId = personId,
                isGuest = guest,
                positions = positions,
                recentVideos = recent,
                savedSession = session,
                nowMs = nowMs,
            )
            val existing = queryExistingRows(app)
            val plan = planWatchNextReconcile(existing, desired)
            plan.toDeleteRowIds.forEach { deleteRowById(app, it) }

            val existingByProviderId = LinkedHashMap<String, Long>()
            for ((rowId, providerId) in existing) {
                if (providerId != null && rowId !in plan.toDeleteRowIds) {
                    existingByProviderId.putIfAbsent(providerId, rowId)
                }
            }
            for (entry in plan.toUpsert) {
                val values = buildProgram(app, entry).toContentValues()
                val existingRowId = existingByProviderId[entry.internalProviderId]
                runCatching {
                    if (existingRowId != null) {
                        app.contentResolver.update(
                            TvContractCompat.buildWatchNextProgramUri(existingRowId),
                            values,
                            null,
                            null,
                        )
                    } else {
                        app.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
                    }
                }.onFailure { AppLog.w(TAG, "watch-next: upsert failed for ${entry.videoId}", it) }
            }
        }
    }

    private fun buildProgram(context: Context, entry: WatchNextEntry): WatchNextProgram {
        // Explicit package pins the YouTube deep link to Skipii even when the official YouTube app is installed.
        val deepLinkIntent = Intent(Intent.ACTION_VIEW, Uri.parse(entry.deepLinkUrl))
            .setPackage(context.packageName)
        return WatchNextProgram.Builder()
            .setType(TvContractCompat.WatchNextPrograms.TYPE_CLIP)
            .setWatchNextType(TvContractCompat.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
            .setLastEngagementTimeUtcMillis(entry.lastEngagedTimeUtcMs)
            .setTitle(entry.title)
            .apply { if (entry.channel.isNotBlank()) setDescription(entry.channel) }
            .setPosterArtUri(Uri.parse(entry.thumbnailUrl))
            .setPosterArtAspectRatio(TvContractCompat.WatchNextPrograms.ASPECT_RATIO_16_9)
            .setDurationMillis(entry.durationMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .setLastPlaybackPositionMillis(entry.positionMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            .setIntent(deepLinkIntent)
            .setInternalProviderId(entry.internalProviderId)
            .build()
    }

    private fun queryExistingRows(context: Context): List<Pair<Long, String?>> = runCatching {
        val out = ArrayList<Pair<Long, String?>>()
        context.contentResolver.query(
            TvContractCompat.WatchNextPrograms.CONTENT_URI,
            PROJECTION,
            null,
            null,
            null,
        )?.use { cursor ->
            val idCol = cursor.getColumnIndex(TvContractCompat.WatchNextPrograms._ID)
            val providerCol = cursor.getColumnIndex(TvContractCompat.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID)
            if (idCol < 0) return@use
            while (cursor.moveToNext()) {
                val rowId = cursor.getLong(idCol)
                val providerId = if (providerCol >= 0 && !cursor.isNull(providerCol)) cursor.getString(providerCol) else null
                out += rowId to providerId
            }
        }
        out
    }.onFailure { AppLog.w(TAG, "watch-next: query failed", it) }.getOrDefault(emptyList())

    private fun upsertEntry(context: Context, entry: WatchNextEntry) {
        val existing = queryExistingRows(context).filter { it.second == entry.internalProviderId }
        val values = buildProgram(context, entry).toContentValues()
        runCatching {
            if (existing.isNotEmpty()) {
                val keepId = existing.first().first
                context.contentResolver.update(
                    TvContractCompat.buildWatchNextProgramUri(keepId),
                    values,
                    null,
                    null,
                )
                // Clean up any duplicate rows for the same (person, video) pair.
                existing.drop(1).forEach { deleteRowById(context, it.first) }
            } else {
                context.contentResolver.insert(TvContractCompat.WatchNextPrograms.CONTENT_URI, values)
            }
        }.onFailure { AppLog.w(TAG, "watch-next: upsert failed for ${entry.videoId}", it) }
    }

    private fun deleteByProviderId(context: Context, providerId: String) {
        queryExistingRows(context)
            .filter { it.second == providerId }
            .forEach { deleteRowById(context, it.first) }
    }

    private fun deleteRowById(context: Context, rowId: Long) {
        runCatching {
            context.contentResolver.delete(TvContractCompat.buildWatchNextProgramUri(rowId), null, null)
        }.onFailure { AppLog.w(TAG, "watch-next: delete failed for row $rowId", it) }
    }
}
