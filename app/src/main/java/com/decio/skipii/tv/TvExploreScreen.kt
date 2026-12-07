package com.decio.skipii

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Android TV Explore Screen:
 * Category selector (Trending, Music, Gaming, Technology, Education, Sports, Entertainment),
 * discovered channels row, and a 4-column cinematic grid backed by real YouTube feeds.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvExploreScreen(
    focusCoordinator: TvFocusCoordinator,
    onVideoClick: (VideoItem) -> Unit,
    onChannelClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedCategory by rememberSaveable { mutableStateOf(ExploreCategory.Trending) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var videos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selectedCategory, reloadKey) {
        loading = true
        error = null
        runCatching { TopVideos.loadCategory(selectedCategory, forceRefresh = reloadKey > 0) }
            .onSuccess { page ->
                videos = page.videos.filterNot(Dismissed::hides)
                loading = false
            }
            .onFailure { t ->
                error = YouTube.friendlyError(t)
                loading = false
            }
    }

    val channels = remember(videos) {
        videos.mapNotNull { v ->
            val url = v.channelUrl ?: return@mapNotNull null
            val id = url.substringAfterLast("/").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            if (v.channel.isBlank()) return@mapNotNull null
            ChannelRef(id = id, name = v.channel, avatar = v.avatar) to url
        }.distinctBy { it.first.id }.take(12)
    }

    LaunchedEffect(Unit) {
        focusCoordinator.contentFocus.focusWhenReady()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CinematicColors.Background)
            .padding(top = 28.dp),
    ) {
        // Header
        Column(Modifier.padding(horizontal = 44.dp)) {
            Text(
                text = stringResource(R.string.cinematic_nav_explore),
                color = CinematicColors.TextPrimary,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 32.sp,
                letterSpacing = (-0.8).sp,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = stringResource(R.string.cinematic_explore_subtitle),
                color = CinematicColors.TextSecondary,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
            )
        }

        Spacer(Modifier.height(18.dp))

        // Category pills
        LazyRow(
            contentPadding = PaddingValues(horizontal = 44.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            itemsIndexed(ExploreCategory.entries, key = { _, cat -> cat.name }) { index, cat ->
                val chipModifier = Modifier
                    .then(if (index == 0) Modifier.focusRequester(focusCoordinator.contentFocus).focusProperties { left = focusCoordinator.sidebarFocus } else Modifier)
                CinematicCategoryChip(
                    label = stringResource(cat.labelRes),
                    selected = cat == selectedCategory,
                    onClick = { selectedCategory = cat },
                    modifier = chipModifier,
                    testTag = "tv_explore_cat_${cat.name.lowercase()}",
                )
            }
        }

        Spacer(Modifier.height(10.dp))

        // Content Grid
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 240.dp),
            contentPadding = PaddingValues(start = 44.dp, end = 44.dp, top = 12.dp, bottom = 52.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (channels.isNotEmpty() && !loading) {
                item(key = "explore_channels", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
                        Text(
                            text = stringResource(R.string.cinematic_shelf_channels),
                            color = CinematicColors.TextPrimary,
                            fontFamily = RoundedHeavy,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 19.sp,
                        )
                        Spacer(Modifier.height(12.dp))
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            contentPadding = PaddingValues(vertical = 6.dp),
                        ) {
                            itemsIndexed(channels, key = { _, pair -> pair.first.id }) { idx, (channel, url) ->
                                CinematicChannelChip(
                                    channel = channel,
                                    selected = false,
                                    onClick = { onChannelClick(url) },
                                    modifier = if (idx == 0) Modifier.focusProperties { left = focusCoordinator.sidebarFocus } else Modifier,
                                )
                            }
                        }
                    }
                }
            }

            if (loading) {
                item(key = "explore_skeleton", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        CinematicShelfSkeleton(horizontalPadding = 0.dp, count = 4)
                        CinematicShelfSkeleton(horizontalPadding = 0.dp, count = 4)
                    }
                }
            } else if (error != null && videos.isEmpty()) {
                item(key = "explore_error", span = { GridItemSpan(maxLineSpan) }) {
                    CinematicErrorBanner(
                        message = error.orEmpty(),
                        onRetry = { reloadKey++ },
                    )
                }
            } else if (videos.isEmpty()) {
                item(key = "explore_empty", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp)) {
                        Text(
                            text = stringResource(R.string.cinematic_no_videos),
                            color = CinematicColors.TextSecondary,
                            fontSize = 16.sp,
                        )
                    }
                }
            } else {
                itemsIndexed(videos, key = { _, v -> v.id }) { index, video ->
                    CinematicVideoCard(
                        video = video,
                        onClick = { onVideoClick(video) },
                        modifier = if (index % 4 == 0) Modifier.focusProperties { left = focusCoordinator.sidebarFocus } else Modifier,
                    )
                }
            }
        }
    }
}
