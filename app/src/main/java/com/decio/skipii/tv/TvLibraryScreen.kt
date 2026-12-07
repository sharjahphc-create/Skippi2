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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.ThumbUp
import androidx.compose.material.icons.rounded.WatchLater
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Android TV Cinematic Library Screen:
 * Quick-access cards (Watch Later, Liked Videos, Watch History, Downloads),
 * Continue Watching shelf, Playback Queue shelf, Recent History shelf, and User Playlists.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvLibraryScreen(
    lib: LibraryData,
    player: PlayerState,
    focusCoordinator: TvFocusCoordinator,
    onVideoClick: (VideoItem) -> Unit,
    onOpenPlaylist: (PlaylistRef) -> Unit,
    onOpenHistory: () -> Unit,
    onOpenDownloads: () -> Unit,
    onSignIn: () -> Unit,
    onSignInWithPhone: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val signedIn = Account.signedIn
    LaunchedEffect(signedIn) {
        if (signedIn) {
            lib.history.ensureLoaded()
            if (lib.playlists.isEmpty()) lib.loadPlaylists()
        }
    }
    LaunchedEffect(Unit) {
        focusCoordinator.contentFocus.focusWhenReady()
    }

    val watchLaterLabel = stringResource(R.string.ui_watch_later)
    val likedLabel = stringResource(R.string.ui_liked_videos)
    val historyLabel = stringResource(R.string.cinematic_shelf_history)
    val downloadsLabel = stringResource(R.string.cinematic_shelf_downloads)

    val historyVideos = remember(lib.history.videos, signedIn) {
        if (signedIn) lib.history.videos.filterNot(Dismissed::hides) else emptyList()
    }
    val continueWatching = remember(historyVideos, ResumeStore.positions.size) {
        historyVideos.filter { ResumeStore.progress(it.id) != null }.take(16)
    }

    LazyColumn(
        contentPadding = PaddingValues(top = 28.dp, bottom = 56.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
        modifier = modifier
            .fillMaxSize()
            .background(CinematicColors.Background),
    ) {
        item(key = "lib_header") {
            Text(
                text = stringResource(R.string.cinematic_nav_library),
                color = CinematicColors.TextPrimary,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 32.sp,
                letterSpacing = (-0.8).sp,
                modifier = Modifier.padding(horizontal = 44.dp),
            )
        }

        // Quick Access Tiles
        item(key = "lib_quick_access") {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 44.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                if (signedIn) {
                    item(key = "qa_wl") {
                        TvLibraryActionTile(
                            title = watchLaterLabel,
                            icon = Icons.Rounded.WatchLater,
                            accent = CinematicColors.AccentRed,
                            onClick = { onOpenPlaylist(PlaylistRef("WL", watchLaterLabel, null, null)) },
                            modifier = Modifier
                                .focusRequester(focusCoordinator.contentFocus)
                                .focusProperties { left = focusCoordinator.sidebarFocus },
                        )
                    }
                    item(key = "qa_ll") {
                        TvLibraryActionTile(
                            title = likedLabel,
                            icon = Icons.Rounded.ThumbUp,
                            accent = Color(0xFF3B82F6),
                            onClick = { onOpenPlaylist(PlaylistRef("LL", likedLabel, null, null)) },
                        )
                    }
                    item(key = "qa_history") {
                        TvLibraryActionTile(
                            title = historyLabel,
                            icon = Icons.Rounded.History,
                            accent = Color(0xFF10B981),
                            onClick = onOpenHistory,
                        )
                    }
                }
                item(key = "qa_downloads") {
                    TvLibraryActionTile(
                        title = downloadsLabel,
                        icon = Icons.Rounded.DownloadDone,
                        accent = Color(0xFFF59E0B),
                        onClick = onOpenDownloads,
                        modifier = if (!signedIn) Modifier
                            .focusRequester(focusCoordinator.contentFocus)
                            .focusProperties { left = focusCoordinator.sidebarFocus } else Modifier,
                    )
                }
            }
        }

        // Playback Queue (works signed in or out)
        if (player.queue.isNotEmpty()) {
            item(key = "lib_queue") {
                CinematicShelf(
                    title = stringResource(R.string.cinematic_up_next_queue),
                    videos = player.queue,
                    onVideoClick = onVideoClick,
                    sidebarFocus = focusCoordinator.sidebarFocus,
                )
            }
        }

        if (!signedIn) {
            item(key = "lib_signin_card") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 44.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(CinematicColors.SurfaceSecondary)
                        .padding(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = stringResource(R.string.cinematic_sign_in_prompt_title),
                            color = Color.White,
                            fontFamily = RoundedHeavy,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 20.sp,
                        )
                        Text(
                            text = stringResource(R.string.cinematic_sign_in_prompt_body),
                            color = CinematicColors.TextSecondary,
                            fontSize = 14.5.sp,
                            lineHeight = 21.sp,
                        )
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.End,
                    ) {
                        CinematicPrimaryButton(
                            text = stringResource(R.string.tv_signin_with_phone),
                            icon = Icons.Rounded.Smartphone,
                            accent = true,
                            onClick = onSignInWithPhone,
                            modifier = Modifier.focusProperties { left = focusCoordinator.sidebarFocus },
                        )
                        CinematicPrimaryButton(
                            text = stringResource(R.string.ui_sign_in_with_google),
                            icon = Icons.Rounded.AccountCircle,
                            accent = false,
                            onClick = onSignIn,
                            modifier = Modifier.focusProperties { left = focusCoordinator.sidebarFocus },
                        )
                    }
                }
            }
        } else {
            // Continue Watching
            if (continueWatching.isNotEmpty()) {
                item(key = "lib_continue") {
                    CinematicShelf(
                        title = stringResource(R.string.cinematic_shelf_continue),
                        videos = continueWatching,
                        onVideoClick = onVideoClick,
                        sidebarFocus = focusCoordinator.sidebarFocus,
                    )
                }
            }

            // Recent Watch History
            if (historyVideos.isNotEmpty()) {
                item(key = "lib_history_shelf") {
                    CinematicShelf(
                        title = historyLabel,
                        videos = historyVideos.take(20),
                        onVideoClick = onVideoClick,
                        sidebarFocus = focusCoordinator.sidebarFocus,
                    )
                }
            }

            // User Playlists
            if (lib.playlists.isNotEmpty()) {
                item(key = "lib_playlists") {
                    Column(Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(R.string.cinematic_shelf_playlists),
                            color = CinematicColors.TextPrimary,
                            fontFamily = RoundedHeavy,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 22.sp,
                            modifier = Modifier.padding(horizontal = 44.dp),
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 44.dp, vertical = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                        ) {
                            itemsIndexed(lib.playlists, key = { _, pl -> pl.id }) { idx, pl ->
                                TvLibraryPlaylistCard(
                                    playlist = pl,
                                    onClick = { onOpenPlaylist(pl) },
                                    modifier = if (idx == 0) Modifier.focusProperties { left = focusCoordinator.sidebarFocus } else Modifier,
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
private fun TvLibraryActionTile(
    title: String,
    icon: ImageVector,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .width(210.dp)
            .height(82.dp)
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.06f, focusTone = false, onClick = onClick)
            .clip(shape)
            .background(if (focused) Color.White else CinematicColors.SurfaceSecondary)
            .border(if (focused) 2.5.dp else 1.dp, if (focused) Color.White else Color.White.copy(alpha = 0.1f), shape)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(if (focused) accent else accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (focused) Color.White else accent,
                modifier = Modifier.size(24.dp),
            )
        }
        Text(
            text = title,
            color = if (focused) CinematicColors.Background else Color.White,
            fontSize = 15.5.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun TvLibraryPlaylistCard(
    playlist: PlaylistRef,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .width(240.dp)
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.06f, focusTone = false, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(shape)
                .background(CinematicColors.SurfaceSecondary)
                .border(if (focused) 2.5.dp else 0.dp, if (focused) Color.White else Color.Transparent, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (playlist.thumbnail != null) {
                Thumbnail(playlist.thumbnail, Modifier.fillMaxSize(), radius = 14)
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.PlaylistPlay,
                    contentDescription = null,
                    tint = CinematicColors.TextSecondary,
                    modifier = Modifier.size(42.dp),
                )
            }
            playlist.subtitle?.takeIf { it.isNotBlank() }?.let { count ->
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.78f))
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Rounded.PlaylistPlay, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(count, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = playlist.title,
            color = if (focused) Color.White else CinematicColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
