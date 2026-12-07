package com.decio.skipii

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.WatchLater
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * Android TV Cinematic Video Details Screen:
 * Full-bleed artwork backdrop, title, channel info, metadata badges, expandable description,
 * Play / Queue / Watch Later / Like / Save / Channel actions, and Related Videos shelf.
 * Preloads [YouTube.details] into [StreamCache] so launching playback is fast.
 */
@Composable
fun TvVideoDetailsScreen(
    video: VideoItem,
    player: PlayerState,
    onBack: () -> Unit,
    onPlay: (VideoItem) -> Unit,
    onSelectRelated: (VideoItem) -> Unit,
    onOpenChannel: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onBack)

    val scope = rememberCoroutineScope()
    val playFocus = remember { FocusRequester() }
    var details by remember(video.id) { mutableStateOf<VideoDetails?>(null) }
    var loadingDetails by remember(video.id) { mutableStateOf(true) }
    var accountState by remember(video.id) { mutableStateOf<VideoAccountState?>(null) }
    var savedWatchLater by remember(video.id) { mutableStateOf(false) }
    var descriptionExpanded by remember(video.id) { mutableStateOf(false) }

    LaunchedEffect(video.id) {
        playFocus.focusWhenReady()
    }

    LaunchedEffect(video.id) {
        loadingDetails = true
        runCatching { YouTube.details(video.id) }
            .onSuccess { details = it }
        loadingDetails = false
    }

    LaunchedEffect(video.id, Account.signedIn) {
        if (Account.signedIn) {
            runCatching { InnerTube.videoState(video.id) }
                .onSuccess { accountState = it }
        }
    }

    val shownItem = details?.item?.takeIf { it.id == video.id } ?: video
    val related = remember(details) {
        details?.related.orEmpty().filterNot(Dismissed::hides).take(20)
    }
    val hasProgress = ResumeStore.progress(video.id) != null
    val isQueued = LocalQueueIndex.current.containsKey(video.id)
    val liked = accountState?.like == LikeStatus.Like
    val descriptionText = details?.description?.text?.trim().orEmpty()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CinematicColors.Background),
    ) {
        // Backdrop artwork pinned behind scrolling content
        Box(Modifier.fillMaxWidth().height(480.dp)) {
            CinematicArtwork(
                video = shownItem,
                contentDescription = shownItem.title,
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.fillMaxSize().background(CinematicColors.HeroStartScrim))
            Box(Modifier.fillMaxSize().background(CinematicColors.HeroBottomScrim))
        }

        LazyColumn(
            contentPadding = PaddingValues(top = 28.dp, bottom = 56.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            // Top bar with Back button
            item(key = "details_top_bar") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 44.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    var backFocused by remember { mutableStateOf(false) }
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .onFocusChanged { backFocused = it.isFocused }
                            .pressable(pressedScale = 0.94f, focusedScale = 1.08f, focusTone = false, onClick = onBack)
                            .clip(CircleShape)
                            .background(if (backFocused) Color.White else CinematicColors.CardElevated.copy(alpha = 0.82f))
                            .border(if (backFocused) 2.dp else 1.dp, if (backFocused) Color.White else Color.White.copy(alpha = 0.16f), CircleShape)
                            .testTag("tv_details_back"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = stringResource(R.string.ui_back),
                            tint = if (backFocused) CinematicColors.Background else Color.White,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
            }

            // Hero Details Block
            item(key = "details_hero") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth(0.74f)
                        .padding(start = 44.dp, end = 24.dp, top = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    // Metadata badges
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (shownItem.live) {
                            DetailsBadge(stringResource(R.string.cinematic_live_badge), accent = true)
                        }
                        if (!shownItem.live && shownItem.durationSec > 0) {
                            DetailsBadge(formatDuration(shownItem.durationSec * 1000L))
                        }
                        details?.quality?.takeIf { it.isNotBlank() }?.let { q ->
                            DetailsBadge(q)
                        }
                        details?.likes?.takeIf { it > 0 }?.let { likes ->
                            DetailsBadge("${formatCount(likes)} ♥")
                        }
                    }

                    // Video Title
                    Text(
                        text = shownItem.title,
                        color = CinematicColors.TextPrimary,
                        fontFamily = RoundedHeavy,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 34.sp,
                        lineHeight = 40.sp,
                        letterSpacing = (-0.8).sp,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )

                    // Channel + views + upload age
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (shownItem.channel.isNotBlank()) {
                            ChannelAvatar(shownItem.avatar, shownItem.channel, size = 34)
                        }
                        Column {
                            if (shownItem.channel.isNotBlank()) {
                                Text(
                                    text = shownItem.channel,
                                    color = Color.White,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            val subMeta = listOfNotNull(
                                shownItem.views.takeIf { it >= 0 }?.let(::viewsLine),
                                displayAge(shownItem.uploaded)?.ifBlank { null },
                                details?.subscribers?.takeIf { it > 0 }?.let(::subscribersLine),
                            ).joinDots()
                            if (subMeta.isNotEmpty()) {
                                Text(
                                    text = subMeta,
                                    color = CinematicColors.TextSecondary,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    // Description
                    if (descriptionText.isNotEmpty()) {
                        Text(
                            text = descriptionText,
                            color = CinematicColors.TextSecondary,
                            fontSize = 14.5.sp,
                            lineHeight = 21.sp,
                            maxLines = if (descriptionExpanded) 12 else 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (loadingDetails) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(color = CinematicColors.AccentRed, strokeWidth = 2.5.dp, modifier = Modifier.size(16.dp))
                            Text(
                                text = stringResource(R.string.cinematic_loading),
                                color = CinematicColors.TextMuted,
                                fontSize = 13.sp,
                            )
                        }
                    }

                    Spacer(Modifier.height(6.dp))

                    // Primary Action Buttons
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CinematicPrimaryButton(
                            text = stringResource(if (hasProgress) R.string.cinematic_resume else R.string.cinematic_play),
                            icon = Icons.Rounded.PlayArrow,
                            onClick = { onPlay(shownItem) },
                            focusRequester = playFocus,
                            testTag = "tv_details_play",
                        )
                        CinematicSecondaryButton(
                            text = stringResource(if (isQueued) R.string.cinematic_in_queue else R.string.cinematic_add_to_queue),
                            icon = if (isQueued) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.PlaylistAdd,
                            active = isQueued,
                            onClick = { player.addToQueue(shownItem) },
                            testTag = "tv_details_queue",
                        )
                        if (Account.signedIn) {
                            CinematicSecondaryButton(
                                text = stringResource(if (savedWatchLater) R.string.cinematic_saved else R.string.cinematic_watch_later),
                                icon = if (savedWatchLater) Icons.Rounded.Check else Icons.Rounded.WatchLater,
                                active = savedWatchLater,
                                onClick = {
                                    val add = !savedWatchLater
                                    savedWatchLater = add
                                    scope.launch {
                                        runCatching { InnerTube.setInPlaylist("WL", shownItem.id, add = add) }
                                            .onSuccess {
                                                player.actionMessage = str(if (add) R.string.cinematic_saved else R.string.ui_remove_from_watch_later)
                                            }
                                            .onFailure {
                                                savedWatchLater = !add
                                                player.actionMessage = YouTube.friendlyError(it)
                                            }
                                    }
                                },
                                testTag = "tv_details_watch_later",
                            )
                            CinematicSecondaryButton(
                                text = stringResource(R.string.player_like),
                                icon = Icons.Rounded.ThumbUp,
                                active = liked,
                                onClick = {
                                    val next = if (liked) LikeStatus.None else LikeStatus.Like
                                    val prev = accountState
                                    accountState = (prev ?: VideoAccountState(LikeStatus.None, null, null)).copy(like = next)
                                    scope.launch {
                                        runCatching { InnerTube.setLike(shownItem.id, next) }
                                            .onFailure { accountState = prev }
                                    }
                                },
                                testTag = "tv_details_like",
                            )
                            CinematicSecondaryButton(
                                text = stringResource(R.string.cinematic_save_to_playlist),
                                icon = Icons.Rounded.BookmarkAdd,
                                onClick = { player.openPlaylists(shownItem) },
                                testTag = "tv_details_save",
                            )
                        }
                        shownItem.channelUrl?.let { url ->
                            CinematicSecondaryButton(
                                text = stringResource(R.string.cinematic_open_channel),
                                icon = Icons.Rounded.AccountCircle,
                                onClick = { onOpenChannel(url) },
                                testTag = "tv_details_channel",
                            )
                        }
                    }

                    if (descriptionText.length > 180) {
                        Spacer(Modifier.height(2.dp))
                        CinematicCategoryChip(
                            label = stringResource(if (descriptionExpanded) R.string.cinematic_show_less else R.string.cinematic_show_more),
                            selected = descriptionExpanded,
                            onClick = { descriptionExpanded = !descriptionExpanded },
                        )
                    }
                }
            }

            // Related Videos Shelf
            if (related.isNotEmpty()) {
                item(key = "details_related") {
                    CinematicShelf(
                        title = stringResource(R.string.cinematic_related_videos),
                        videos = related,
                        onVideoClick = onSelectRelated,
                    )
                }
            }
        }
    }
}

@Composable
private fun DetailsBadge(label: String, accent: Boolean = false) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (accent) CinematicColors.AccentRed else CinematicColors.CardElevated.copy(alpha = 0.9f))
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.ExtraBold,
        )
    }
}
