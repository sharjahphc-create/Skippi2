package com.decio.skipii

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Android TV Cinematic Search Screen:
 * Remote-friendly search input, recent searches, live YouTube suggestions, type filter pills,
 * and a responsive grid of videos, channels, and playlists. Preserves [SearchState] across navigation.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvSearchScreen(
    state: SearchState,
    focusCoordinator: TvFocusCoordinator,
    onVideoClick: (VideoItem) -> Unit,
    onChannelClick: (String) -> Unit,
    onPlaylistClick: (PlaylistRef) -> Unit,
    modifier: Modifier = Modifier,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    var inputFocused by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        focusCoordinator.contentFocus.focusWhenReady()
    }

    fun executeSearch(query: String = state.query) {
        if (query.isBlank()) return
        keyboard?.hide()
        state.submit(query)
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CinematicColors.Background)
            .padding(top = 28.dp),
    ) {
        // Large TV search bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(58.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(CinematicColors.SurfaceSecondary)
                    .border(
                        width = if (inputFocused) 2.5.dp else 1.dp,
                        color = if (inputFocused) Color.White else Color.White.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(14.dp),
                    )
                    .padding(horizontal = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = if (inputFocused) Color.White else CinematicColors.TextSecondary,
                    modifier = Modifier.size(24.dp),
                )
                Spacer(Modifier.width(14.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (state.query.isEmpty()) {
                        Text(
                            text = stringResource(R.string.cinematic_search_hint),
                            color = CinematicColors.TextMuted,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    BasicTextField(
                        value = state.query,
                        onValueChange = state::type,
                        singleLine = true,
                        textStyle = TextStyle(
                            color = CinematicColors.TextPrimary,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        cursorBrush = SolidColor(CinematicColors.AccentRed),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { executeSearch() }),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(focusCoordinator.contentFocus)
                            .focusProperties { left = focusCoordinator.sidebarFocus }
                            .onFocusChanged { inputFocused = it.isFocused }
                            .testTag("tv_search_input"),
                    )
                }
            }

            if (state.query.isNotEmpty()) {
                CinematicSecondaryButton(
                    text = stringResource(R.string.cinematic_search_clear),
                    icon = Icons.Rounded.Close,
                    onClick = { state.type("") },
                    testTag = "tv_search_clear",
                )
            }
            CinematicPrimaryButton(
                text = stringResource(R.string.cinematic_nav_search),
                icon = Icons.Rounded.Search,
                accent = true,
                onClick = { executeSearch() },
                testTag = "tv_search_submit",
            )
        }

        Spacer(Modifier.height(16.dp))

        // Live suggestions while typing
        if (state.suggestions.isNotEmpty() && state.query.trim() != state.submitted) {
            Column(Modifier.padding(bottom = 12.dp)) {
                Text(
                    text = stringResource(R.string.cinematic_search_suggestions),
                    color = CinematicColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 44.dp, vertical = 4.dp),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 44.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(state.suggestions, key = { _, s -> "sug_$s" }) { idx, suggestion ->
                        CinematicCategoryChip(
                            label = suggestion,
                            selected = false,
                            onClick = { executeSearch(suggestion) },
                            modifier = if (idx == 0) Modifier.focusProperties { left = focusCoordinator.sidebarFocus } else Modifier,
                        )
                    }
                }
            }
        }

        // Recent searches when idle or before first submission
        val recent = SearchHistory.entries
        if (state.submitted.isBlank() && recent.isNotEmpty()) {
            Column(Modifier.padding(bottom = 14.dp)) {
                Text(
                    text = stringResource(R.string.cinematic_search_recent),
                    color = CinematicColors.TextSecondary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 44.dp, vertical = 6.dp),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 44.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    itemsIndexed(recent.take(12), key = { _, q -> "rec_$q" }) { idx, item ->
                        CinematicSecondaryButton(
                            text = item,
                            icon = Icons.Rounded.History,
                            onClick = { executeSearch(item) },
                            modifier = if (idx == 0) Modifier.focusProperties { left = focusCoordinator.sidebarFocus } else Modifier,
                        )
                    }
                }
            }
        }

        // Type filter pills once a search has been submitted
        if (state.submitted.isNotBlank()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 44.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.padding(bottom = 8.dp),
            ) {
                itemsIndexed(SearchType.entries, key = { _, t -> t.name }) { idx, type ->
                    CinematicCategoryChip(
                        label = stringResource(type.labelRes),
                        selected = state.filters.type == type,
                        onClick = { state.pickType(type) },
                        modifier = if (idx == 0) Modifier.focusProperties { left = focusCoordinator.sidebarFocus } else Modifier,
                    )
                }
            }
        }

        // Results Grid
        if (state.submitted.isBlank()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(horizontal = 44.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = stringResource(R.string.cinematic_search_hint),
                    color = CinematicColors.TextMuted,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        } else if (state.loading && state.hits.isEmpty()) {
            Column(Modifier.padding(horizontal = 44.dp, vertical = 16.dp)) {
                CinematicShelfSkeleton(horizontalPadding = 0.dp, count = 4)
            }
        } else if (state.error != null && state.hits.isEmpty()) {
            CinematicErrorBanner(
                message = state.error.orEmpty(),
                onRetry = state::retry,
                modifier = Modifier.padding(horizontal = 44.dp, vertical = 20.dp),
            )
        } else {
            val filteredHits = remember(state.hits) {
                state.hits.filter { hit -> hit !is SearchHit.Video || !Dismissed.hides(hit.video) }
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 240.dp),
                contentPadding = PaddingValues(start = 44.dp, end = 44.dp, top = 10.dp, bottom = 56.dp),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalArrangement = Arrangement.spacedBy(22.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "results_header", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        text = stringResource(R.string.cinematic_search_results_for, state.submitted),
                        color = CinematicColors.TextPrimary,
                        fontFamily = RoundedHeavy,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 20.sp,
                    )
                }

                itemsIndexed(filteredHits, key = { _, hit -> hit.key }) { index, hit ->
                    val leftMod = if (index % 4 == 0) Modifier.focusProperties { left = focusCoordinator.sidebarFocus } else Modifier
                    when (hit) {
                        is SearchHit.Video -> CinematicVideoCard(
                            video = hit.video,
                            onClick = { onVideoClick(hit.video) },
                            modifier = leftMod,
                        )
                        is SearchHit.Channel -> TvSearchChannelCard(
                            hit = hit,
                            onClick = { onChannelClick("https://www.youtube.com/channel/${hit.channel.id}") },
                            modifier = leftMod,
                        )
                        is SearchHit.Playlist -> TvSearchPlaylistCard(
                            hit = hit,
                            onClick = { onPlaylistClick(hit.playlist) },
                            modifier = leftMod,
                        )
                    }
                }

                if (state.hasMore) {
                    item(key = "load_more", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                            if (state.loading) {
                                CircularProgressIndicator(color = CinematicColors.AccentRed, strokeWidth = 3.dp, modifier = Modifier.size(32.dp))
                            } else {
                                CinematicSecondaryButton(
                                    text = stringResource(R.string.cinematic_search_load_more),
                                    icon = Icons.Rounded.Refresh,
                                    onClick = { if (state.moreFailed) state.retryMore() else state.loadMore() },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvSearchChannelCard(
    hit: SearchHit.Channel,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.05f, focusTone = false, onClick = onClick)
            .clip(shape)
            .background(if (focused) CinematicColors.CardElevated else CinematicColors.SurfaceSecondary)
            .border(if (focused) 2.5.dp else 1.dp, if (focused) Color.White else Color.White.copy(alpha = 0.08f), shape)
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelAvatar(hit.channel.avatar, hit.channel.name, size = 56)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(hit.channel.name, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(hit.handle, hit.subscribers.takeIf { it >= 0 }?.let(::subscribersLine)).joinDots()
            if (sub.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(sub, color = CinematicColors.TextSecondary, fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun TvSearchPlaylistCard(
    hit: SearchHit.Playlist,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.05f, focusTone = false, onClick = onClick)
            .clip(shape)
            .background(if (focused) CinematicColors.CardElevated else CinematicColors.SurfaceSecondary)
            .border(if (focused) 2.5.dp else 1.dp, if (focused) Color.White else Color.White.copy(alpha = 0.08f), shape),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            Thumbnail(hit.playlist.thumbnail, Modifier.fillMaxSize(), radius = 14)
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.78f))
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, contentDescription = null, tint = Color.White, modifier = Modifier.size(14.dp))
                hit.playlist.subtitle?.let {
                    Spacer(Modifier.width(4.dp))
                    Text(it, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Column(Modifier.padding(12.dp)) {
            Text(hit.playlist.title, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.5.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            hit.channel?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(3.dp))
                Text(it, color = CinematicColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
