package com.decio.skipii

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Touch-friendly Mobile Cinematic Explore Screen:
 * Category chips (Trending, Music, Gaming, Technology, Education, Sports, Entertainment),
 * featured hero banner, discovered channels row, and real YouTube video feed.
 */
@Composable
fun MobileExploreScreen(
    initialCategory: ExploreCategory,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    onOpen: (VideoItem) -> Unit,
    onQueue: (VideoItem) -> Unit,
    onChannel: (String) -> Unit,
) {
    BackHandler(onBack = onBack)

    var selected by rememberSaveable(initialCategory) { mutableStateOf(initialCategory) }
    var reloadKey by remember { mutableIntStateOf(0) }
    var videos by remember { mutableStateOf<List<VideoItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(selected, reloadKey) {
        loading = true
        error = null
        runCatching { TopVideos.loadCategory(selected, forceRefresh = reloadKey > 0) }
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
        }.distinctBy { it.first.id }.take(10)
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface)) {
        CollapsingHeaderLayout(
            resetKey = selected to reloadKey,
            header = {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 12.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    CircleAction(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.ui_back), onBack)
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = stringResource(R.string.cinematic_nav_explore),
                        fontFamily = RoundedHeavy,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 24.sp,
                        letterSpacing = (-0.8).sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
        ) { top ->
            PullToRefresh(
                enabled = true,
                refreshing = loading && videos.isNotEmpty(),
                onRefresh = { reloadKey++ },
                topPadding = top,
            ) {
                LazyColumn(
                    contentPadding = contentPadding.withTop(top),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    item(key = "explore_mobile_chips") {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            items(ExploreCategory.entries, key = { it.name }) { cat ->
                                CinematicCategoryChip(
                                    label = stringResource(cat.labelRes),
                                    selected = cat == selected,
                                    onClick = { selected = cat },
                                    testTag = "mobile_explore_cat_${cat.name.lowercase()}",
                                )
                            }
                        }
                    }

                    if (loading && videos.isEmpty()) {
                        item(key = "explore_mobile_loading") {
                            Box(
                                Modifier.fillMaxWidth().padding(vertical = 64.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(color = CinematicColors.AccentRed, strokeWidth = 3.5.dp)
                            }
                        }
                    } else if (error != null && videos.isEmpty()) {
                        item(key = "explore_mobile_error") {
                            CinematicErrorBanner(
                                message = error.orEmpty(),
                                onRetry = { reloadKey++ },
                                modifier = Modifier.padding(16.dp),
                            )
                        }
                    } else {
                        val hero = videos.firstOrNull()
                        if (hero != null) {
                            item(key = "explore_mobile_hero") {
                                MobileHeroCard(
                                    video = hero,
                                    onPlay = { onOpen(hero) },
                                    onQueue = { onQueue(hero) },
                                )
                            }
                        }
                        if (channels.isNotEmpty()) {
                            item(key = "explore_mobile_channels") {
                                Column(Modifier.padding(top = 8.dp, bottom = 6.dp)) {
                                    SectionTitle(stringResource(R.string.cinematic_shelf_channels))
                                    LazyRow(
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        items(channels, key = { it.first.id }) { (ch, url) ->
                                            CinematicChannelChip(
                                                channel = ch,
                                                selected = false,
                                                onClick = { onChannel(url) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                        items(videos.drop(1), key = { it.id }) { video ->
                            SwipeVideo(video) {
                                VideoCard(video = video, onClick = { onOpen(video) })
                            }
                        }
                    }
                }
            }
        }
    }
}
