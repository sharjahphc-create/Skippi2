package com.decio.skipii

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private data class HomeShelfData(
    val key: String,
    val title: String,
    val videos: List<VideoItem>,
)

/**
 * Android TV Cinematic Home Screen:
 * Full-bleed featured hero banner that dynamically crossfades to the focused video,
 * followed by horizontally scrolling shelves powered exclusively by real YouTube feeds.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvHomeScreen(
    lib: LibraryData,
    player: PlayerState,
    focusCoordinator: TvFocusCoordinator,
    onPlay: (VideoItem) -> Unit,
    onMoreInfo: (VideoItem) -> Unit,
    onAddToQueue: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    val signedIn = Account.signedIn
    val listState = rememberLazyListState()
    val heroPlayFocus = remember { FocusRequester() }
    val firstShelfFocus = remember { FocusRequester() }
    var entertainmentVideos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }

    // Load real YouTube feeds for Home shelves.
    LaunchedEffect(signedIn) {
        if (signedIn) {
            lib.home.ensureLoaded()
            lib.subscriptions.ensureLoaded()
            lib.history.ensureLoaded()
        }
        lib.top.ensureLoaded()
    }
    LaunchedEffect(Unit) {
        runCatching { TopVideos.loadCategory(ExploreCategory.Entertainment) }
            .onSuccess { entertainmentVideos = it.videos }
    }

    // Derive real shelves from loaded YouTube data.
    val recommended = remember(lib.home.videos, signedIn) {
        if (signedIn) FeedFilters.apply(lib.home.videos) else emptyList()
    }
    val trending = remember(lib.top.videos) {
        lib.top.videos.filterNot(Dismissed::hides)
    }
    val subscriptions = remember(lib.subscriptions.videos, signedIn) {
        if (signedIn) FeedFilters.apply(lib.subscriptions.videos) else emptyList()
    }
    val historyVideos = remember(lib.history.videos, signedIn) {
        if (signedIn) lib.history.videos.filterNot(Dismissed::hides) else emptyList()
    }
    val continueWatching = remember(historyVideos, ResumeStore.positions.size) {
        historyVideos.filter { ResumeStore.progress(it.id) != null }.take(16)
    }
    val watchAgain = remember(historyVideos, ResumeStore.positions.size) {
        historyVideos.filter { ResumeStore.progress(it.id) == null }.take(16)
    }
    val popularVideos = remember(recommended, trending) {
        val pool = (trending + recommended).distinctBy { it.id }
        val sorted = pool.filter { it.views > 0 }.sortedByDescending { it.views }
        val topIds = trending.take(6).mapTo(HashSet()) { it.id }
        sorted.filterNot { it.id in topIds }.ifEmpty { sorted }.take(16)
    }
    val recentlyUploaded = remember(subscriptions, recommended) {
        val recentSubs = subscriptions.take(16)
        if (recentSubs.isNotEmpty()) recentSubs else recommended.drop(8).take(16)
    }

    val titleContinue = stringResource(R.string.cinematic_shelf_continue)
    val titleRecommended = stringResource(R.string.cinematic_shelf_recommended)
    val titleTrending = stringResource(R.string.cinematic_shelf_trending)
    val titleSubscriptions = stringResource(R.string.cinematic_shelf_subscriptions)
    val titlePopular = stringResource(R.string.cinematic_shelf_popular)
    val titleRecent = stringResource(R.string.cinematic_shelf_recent)
    val titleMusicEnt = stringResource(R.string.cinematic_shelf_music_ent)
    val titleWatchAgain = stringResource(R.string.cinematic_shelf_watch_again)

    val shelves = remember(
        continueWatching, recommended, trending, subscriptions,
        popularVideos, recentlyUploaded, entertainmentVideos, watchAgain,
    ) {
        buildList {
            if (continueWatching.isNotEmpty()) add(HomeShelfData("continue", titleContinue, continueWatching))
            if (recommended.isNotEmpty()) add(HomeShelfData("recommended", titleRecommended, recommended.take(20)))
            if (trending.isNotEmpty()) add(HomeShelfData("trending", titleTrending, trending.take(20)))
            if (subscriptions.isNotEmpty()) add(HomeShelfData("subscriptions", titleSubscriptions, subscriptions.take(20)))
            if (popularVideos.isNotEmpty()) add(HomeShelfData("popular", titlePopular, popularVideos))
            if (recentlyUploaded.isNotEmpty() && recentlyUploaded != subscriptions.take(16)) {
                add(HomeShelfData("recent", titleRecent, recentlyUploaded))
            }
            if (entertainmentVideos.isNotEmpty()) add(HomeShelfData("entertainment", titleMusicEnt, entertainmentVideos.take(20)))
            if (watchAgain.isNotEmpty()) add(HomeShelfData("watch_again", titleWatchAgain, watchAgain))
        }
    }

    val defaultHero = remember(recommended, trending, continueWatching) {
        recommended.firstOrNull() ?: trending.firstOrNull() ?: continueWatching.firstOrNull()
    }
    var focusedHero by remember { mutableStateOf<VideoItem?>(null) }
    val activeHero = focusedHero ?: defaultHero

    val initialLoading = shelves.isEmpty() && ((signedIn && lib.home.loading) || lib.top.loading)
    val loadError = if (shelves.isEmpty() && !initialLoading) {
        (if (signedIn) lib.home.error else null) ?: lib.top.error
    } else null

    LaunchedEffect(activeHero?.id, shelves.isNotEmpty()) {
        if (shelves.isNotEmpty() && !focusCoordinator.sidebarExpanded) {
            // Focus hero Play button initially so user can immediately play or D-pad down into shelves.
            if (focusedHero == null) {
                heroPlayFocus.focusWhenReady()
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CinematicColors.Background),
    ) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            // Hero Banner
            item(key = "tv_hero") {
                if (initialLoading) {
                    CinematicHeroSkeleton(modifier = Modifier.height(410.dp))
                } else if (activeHero != null) {
                    TvHeroBanner(
                        video = activeHero,
                        isQueued = LocalQueueIndex.current.containsKey(activeHero.id),
                        playFocus = heroPlayFocus,
                        contentEntryFocus = focusCoordinator.contentFocus,
                        sidebarFocus = focusCoordinator.sidebarFocus,
                        onPlay = { onPlay(activeHero) },
                        onMoreInfo = { onMoreInfo(activeHero) },
                        onAddToQueue = { onAddToQueue(activeHero) },
                    )
                }
            }

            if (loadError != null) {
                item(key = "tv_home_error") {
                    CinematicErrorBanner(
                        message = loadError,
                        onRetry = {
                            if (signedIn) lib.home.refresh()
                            lib.top.refresh()
                        },
                        modifier = Modifier.padding(horizontal = 44.dp, vertical = 20.dp),
                    )
                }
            } else if (initialLoading) {
                items(2, key = { "skeleton_$it" }) {
                    CinematicShelfSkeleton()
                }
            } else {
                shelves.forEachIndexed { shelfIndex, shelf ->
                    item(key = "shelf_${shelf.key}") {
                        CinematicShelf(
                            title = shelf.title,
                            videos = shelf.videos,
                            onVideoClick = { video ->
                                focusCoordinator.lastFocusedVideoId = video.id
                                onMoreInfo(video)
                            },
                            firstItemFocus = if (shelfIndex == 0) firstShelfFocus else null,
                            sidebarFocus = focusCoordinator.sidebarFocus,
                            onVideoFocused = { video ->
                                focusedHero = video
                                focusCoordinator.lastFocusedVideoId = video.id
                            },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvHeroBanner(
    video: VideoItem,
    isQueued: Boolean,
    playFocus: FocusRequester,
    contentEntryFocus: FocusRequester,
    sidebarFocus: FocusRequester,
    onPlay: () -> Unit,
    onMoreInfo: () -> Unit,
    onAddToQueue: () -> Unit,
) {
    val reduced = rememberReducedMotion()
    val hasProgress = ResumeStore.progress(video.id) != null

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(415.dp)
            .background(CinematicColors.Background),
    ) {
        // Full-bleed crossfading backdrop artwork
        AnimatedContent(
            targetState = video,
            transitionSpec = {
                if (reduced) fadeIn(snap()) togetherWith fadeOut(snap())
                else fadeIn(tween(340)) togetherWith fadeOut(tween(260))
            },
            label = "tvHeroArtwork",
        ) { target ->
            CinematicArtwork(
                video = target,
                contentDescription = target.title,
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Layered gradients into #08090D for theatrical contrast
        Box(Modifier.fillMaxSize().background(CinematicColors.HeroStartScrim))
        Box(Modifier.fillMaxSize().background(CinematicColors.HeroBottomScrim))

        // Foreground typography & action cluster
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.64f)
                .padding(start = 44.dp, end = 24.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Badge row (LIVE or FEATURED + duration)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(CinematicColors.AccentRed)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = stringResource(if (video.live) R.string.cinematic_live_badge else R.string.cinematic_featured),
                        color = Color.White,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 1.sp,
                    )
                }
                if (!video.live && video.durationSec > 0) {
                    Text(
                        text = formatDuration(video.durationSec * 1000L),
                        color = CinematicColors.TextSecondary,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            // Hero Title
            Text(
                text = video.title,
                color = CinematicColors.TextPrimary,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 34.sp,
                lineHeight = 40.sp,
                letterSpacing = (-0.8).sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            // Channel avatar + metadata row
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (video.channel.isNotBlank()) {
                    ChannelAvatar(video.avatar, video.channel, size = 28)
                }
                val meta = metaLine(video)
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        color = CinematicColors.TextSecondary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // Action Buttons: Play, More Info, Add to Queue
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CinematicPrimaryButton(
                    text = stringResource(if (hasProgress) R.string.cinematic_resume else R.string.cinematic_play),
                    icon = Icons.Rounded.PlayArrow,
                    onClick = onPlay,
                    focusRequester = playFocus,
                    modifier = Modifier
                        .focusProperties { left = sidebarFocus }
                        .then(Modifier.focusRequester(contentEntryFocus)),
                    testTag = "tv_hero_play_button",
                )
                CinematicSecondaryButton(
                    text = stringResource(R.string.cinematic_more_info),
                    icon = Icons.Rounded.Info,
                    onClick = onMoreInfo,
                    testTag = "tv_hero_info_button",
                )
                CinematicSecondaryButton(
                    text = stringResource(if (isQueued) R.string.cinematic_in_queue else R.string.cinematic_add_to_queue),
                    icon = if (isQueued) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.PlaylistAdd,
                    active = isQueued,
                    onClick = onAddToQueue,
                    testTag = "tv_hero_queue_button",
                )
            }
        }
    }
}
