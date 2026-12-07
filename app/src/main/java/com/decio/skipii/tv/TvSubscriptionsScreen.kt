package com.decio.skipii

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Android TV Cinematic Subscriptions Screen:
 * Horizontal subscribed channel avatar strip for quick filtering or opening a channel,
 * followed by a responsive grid of latest uploads from real YouTube subscriptions.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvSubscriptionsScreen(
    lib: LibraryData,
    focusCoordinator: TvFocusCoordinator,
    onVideoClick: (VideoItem) -> Unit,
    onChannelClick: (String) -> Unit,
    onSignIn: () -> Unit,
    onSignInWithPhone: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val signedIn = Account.signedIn
    var selectedChannelId by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(signedIn) {
        if (signedIn) lib.showSubscriptions()
    }
    LaunchedEffect(Unit) {
        focusCoordinator.contentFocus.focusWhenReady()
    }

    if (!signedIn) {
        TvSignedOutPrompt(
            title = stringResource(R.string.ui_subscriptions_signed_out_title),
            body = stringResource(R.string.ui_subscriptions_signed_out_body),
            focusCoordinator = focusCoordinator,
            onSignIn = onSignIn,
            onSignInWithPhone = onSignInWithPhone,
            modifier = modifier,
        )
        return
    }

    val allVideos = remember(lib.subscriptions.videos) {
        FeedFilters.apply(lib.subscriptions.videos)
    }
    val selectedChannel = remember(selectedChannelId, lib.channels) {
        lib.channels.firstOrNull { it.id == selectedChannelId }
    }
    val shownVideos = remember(allVideos, selectedChannel) {
        if (selectedChannel == null) allVideos
        else allVideos.filter { v ->
            v.channelUrl?.contains(selectedChannel.id, ignoreCase = true) == true ||
                v.channel.equals(selectedChannel.name, ignoreCase = true)
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(CinematicColors.Background)
            .padding(top = 28.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 44.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = selectedChannel?.name ?: stringResource(R.string.cinematic_nav_subscriptions),
                color = CinematicColors.TextPrimary,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 32.sp,
                letterSpacing = (-0.8).sp,
            )
            if (selectedChannel != null) {
                CinematicSecondaryButton(
                    text = stringResource(R.string.cinematic_open_channel),
                    icon = Icons.Rounded.OpenInNew,
                    onClick = { onChannelClick("https://www.youtube.com/channel/${selectedChannel.id}") },
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // Subscribed channels avatar rail
        LazyRow(
            contentPadding = PaddingValues(horizontal = 44.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            item(key = "all_channels") {
                CinematicCategoryChip(
                    label = stringResource(R.string.cinematic_all_channels),
                    selected = selectedChannelId == null,
                    onClick = { selectedChannelId = null },
                    modifier = Modifier
                        .focusRequester(focusCoordinator.contentFocus)
                        .focusProperties { left = focusCoordinator.sidebarFocus },
                )
            }
            itemsIndexed(lib.channels, key = { _, ch -> ch.id }) { _, channel ->
                CinematicChannelChip(
                    channel = channel,
                    selected = channel.id == selectedChannelId,
                    onClick = {
                        if (selectedChannelId == channel.id) {
                            onChannelClick("https://www.youtube.com/channel/${channel.id}")
                        } else {
                            selectedChannelId = channel.id
                        }
                    },
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Uploads Grid
        LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 240.dp),
            contentPadding = PaddingValues(start = 44.dp, end = 44.dp, top = 12.dp, bottom = 52.dp),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (lib.subscriptions.loading && shownVideos.isEmpty()) {
                item(key = "subs_loading", span = { GridItemSpan(maxLineSpan) }) {
                    CinematicShelfSkeleton(horizontalPadding = 0.dp, count = 4)
                }
            } else if (lib.subscriptions.error != null && shownVideos.isEmpty()) {
                item(key = "subs_error", span = { GridItemSpan(maxLineSpan) }) {
                    CinematicErrorBanner(
                        message = lib.subscriptions.error.orEmpty(),
                        onRetry = lib.subscriptions::refresh,
                    )
                }
            } else if (shownVideos.isEmpty()) {
                item(key = "subs_empty", span = { GridItemSpan(maxLineSpan) }) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 48.dp)) {
                        Text(
                            text = stringResource(R.string.cinematic_no_videos),
                            color = CinematicColors.TextSecondary,
                            fontSize = 16.sp,
                        )
                    }
                }
            } else {
                itemsIndexed(shownVideos, key = { _, v -> v.id }) { index, video ->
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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TvSignedOutPrompt(
    title: String,
    body: String,
    focusCoordinator: TvFocusCoordinator,
    onSignIn: () -> Unit,
    onSignInWithPhone: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(CinematicColors.Background)
            .padding(horizontal = 64.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(0.72f),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = title,
                color = CinematicColors.TextPrimary,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 30.sp,
            )
            Text(
                text = body,
                color = CinematicColors.TextSecondary,
                fontSize = 16.sp,
                lineHeight = 24.sp,
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                CinematicPrimaryButton(
                    text = stringResource(R.string.tv_signin_with_phone),
                    icon = Icons.Rounded.Smartphone,
                    accent = true,
                    onClick = onSignInWithPhone,
                    focusRequester = focusCoordinator.contentFocus,
                    modifier = Modifier.focusProperties { left = focusCoordinator.sidebarFocus },
                )
                CinematicPrimaryButton(
                    text = stringResource(R.string.ui_sign_in_with_google),
                    icon = Icons.Rounded.AccountCircle,
                    accent = false,
                    onClick = onSignIn,
                )
            }
        }
    }
}
