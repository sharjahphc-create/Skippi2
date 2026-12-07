package com.decio.skipii

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * "Top on YouTube" (guest Home, Derek 2026-11-29): what's big on YouTube right now, with no account. YouTube's own
 * Trending page is gone (removed in 2025), and a fresh visitor gets no Home at all, so the list is mixed from what
 * YouTube still shows anyone (probed anonymously 2026-11-29): its "Top 100 Music Videos United States" chart (a
 * playlist from the Music topic page's Top Charts shelf; that page's own videos are new / rising artists, not the top),
 * its Sports and News topic pages (shelves such as "Trending", "Highlights", "Top stories") and its Gaming and
 * Podcasts trending lists. One page, the
 * sources taken in turn so the first screen is varied; each source in its own order (YouTube's ranking). Videos only:
 * no live streams, no scheduled ones, no Shorts.
 */
object TopVideos {
    /** A source of top videos, in the order they're dealt out. */
    private sealed interface Source { val name: String }
    private data class TopicPage(override val name: String, val channelId: String) : Source
    private data class Trending(override val name: String, val kioskId: String) : Source
    private data class Chart(override val name: String, val playlistId: String) : Source

    private val SOURCES = listOf(
        Chart("music", "PL4fGSI1pDJn69On1f-8NAvX_CYlx7QyZc"),
        TopicPage("sports", "UCEgdi0XIXXZ-qJOFPf4JSKw"),
        Trending("gaming", "trending_gaming"),
        TopicPage("news", "UCYfdidRxbB8Qhf0Nx7ioOYw"),
        Trending("podcasts", "trending_podcasts_episodes"),
    )

    /** At most this many from any one source (News alone has ~170). */
    private const val PER_SOURCE = 30

    /** A trending-list video this short is a Short (the lists can't tell otherwise: every link is /watch). */
    private const val SHORT_MAX_SEC = 60L

    suspend fun load(): FeedPage = withContext(Dispatchers.IO) {
        val results = coroutineScope {
            SOURCES.map { source ->
                async {
                    runCatching { fetch(source) }
                        .onSuccess { AppLog.i("Skipii", "top videos: ${source.name} ${it.size}") }
                        .onFailure { AppLog.w("Skipii", "top videos: ${source.name} failed (${it.javaClass.simpleName}: ${it.message})") }
                }
            }.awaitAll()
        }
        val lists = results.mapNotNull { it.getOrNull() }
        // Every source failed: say so (the list shows its error and Try again), never an empty page.
        if (lists.all { it.isEmpty() }) results.firstNotNullOfOrNull { it.exceptionOrNull() }?.let { throw it }
        FeedPage(deal(lists.map { list -> list.filter(::keep).take(PER_SOURCE) }), next = null)
    }

    private suspend fun fetch(source: Source): List<VideoItem> = when (source) {
        is TopicPage -> InnerTube.parseFeed(InnerTube.post("browse", JSONObject().put("browseId", source.channelId), anonymous = true)).videos
        is Trending -> YouTube.kiosk(source.kioskId)
        is Chart -> InnerTube.parseFeed(InnerTube.post("browse", JSONObject().put("browseId", "VL" + source.playlistId), anonymous = true)).videos
    }

    private fun keep(v: VideoItem) = !v.live && !v.upcoming && !(v.durationSec in 1..SHORT_MAX_SEC)

    /** One from each list in turn, the first time a video turns up wins. */
    internal fun deal(lists: List<List<VideoItem>>): List<VideoItem> {
        val out = LinkedHashMap<String, VideoItem>()
        val longest = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) for (list in lists) list.getOrNull(i)?.let { out.putIfAbsent(it.id, it) }
        return out.values.toList()
    }

    private val categoryCache = java.util.concurrent.ConcurrentHashMap<ExploreCategory, List<VideoItem>>()

    /**
     * Loads real YouTube videos for an Explore category (anonymous or signed-in) using YouTube's
     * topic pages, charts, trending kiosks, and InnerTube search. Results are cached for the session.
     */
    suspend fun loadCategory(category: ExploreCategory, forceRefresh: Boolean = false): FeedPage = withContext(Dispatchers.IO) {
        if (!forceRefresh) {
            categoryCache[category]?.takeIf { it.isNotEmpty() }?.let { return@withContext FeedPage(it, next = null) }
        }
        val videos: List<VideoItem> = when (category) {
            ExploreCategory.Trending -> load().videos
            ExploreCategory.Music -> runCatching {
                fetch(Chart("music", "PL4fGSI1pDJn69On1f-8NAvX_CYlx7QyZc")).filter(::keep)
            }.getOrElse { searchFallback("official music video", SearchSort.Popularity) }
            ExploreCategory.Gaming -> runCatching {
                fetch(Trending("gaming", "trending_gaming")).filter(::keep)
            }.getOrElse { searchFallback("gaming highlights gameplay", SearchSort.Popularity) }
            ExploreCategory.Sports -> runCatching {
                fetch(TopicPage("sports", "UCEgdi0XIXXZ-qJOFPf4JSKw")).filter(::keep)
            }.getOrElse { searchFallback("sports highlights", SearchSort.Popularity) }
            ExploreCategory.Technology -> searchFallback("technology review documentary", SearchSort.Relevance)
            ExploreCategory.Education -> searchFallback("science history documentary explained", SearchSort.Relevance)
            ExploreCategory.Entertainment -> runCatching {
                val music = fetch(Chart("music", "PL4fGSI1pDJn69On1f-8NAvX_CYlx7QyZc")).filter(::keep).take(12)
                val podcasts = fetch(Trending("podcasts", "trending_podcasts_episodes")).filter(::keep).take(12)
                deal(listOf(music, podcasts))
            }.getOrElse { searchFallback("entertainment trailers cinema", SearchSort.Popularity) }
        }.distinctBy { it.id }

        if (videos.isNotEmpty()) categoryCache[category] = videos
        FeedPage(videos, next = null)
    }

    private suspend fun searchFallback(query: String, sort: SearchSort): List<VideoItem> {
        val page = InnerTube.search(
            query = query,
            filters = SearchFilters(type = SearchType.Videos, date = SearchDate.Month, sort = sort),
        )
        return page.hits.filterIsInstance<SearchHit.Video>().map { it.video }.filter(::keep)
    }
}

enum class ExploreCategory(@androidx.annotation.StringRes val labelRes: Int) {
    Trending(R.string.cinematic_cat_trending),
    Music(R.string.cinematic_cat_music),
    Gaming(R.string.cinematic_cat_gaming),
    Technology(R.string.cinematic_cat_technology),
    Education(R.string.cinematic_cat_education),
    Sports(R.string.cinematic_cat_sports),
    Entertainment(R.string.cinematic_cat_entertainment),
}

