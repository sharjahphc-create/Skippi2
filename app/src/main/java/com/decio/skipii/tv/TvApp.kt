package com.decio.skipii

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CoroutineScope

/**
 * Full Android TV Cinematic Shell:
 * Hosts the collapsible left [TvSidebar], all 7 [TvDestination] screens, [TvVideoDetailsScreen] backstack,
 * existing [ChannelScreen]/[PlaylistScreen]/[HistoryScreen]/[DownloadsScreen]/[SettingsScreen]/[SignInScreen],
 * [ShortsScreen] with remote hints, and the full-screen [TvPlayer].
 * Shares 100% of Skipii's live playback, account, SponsorBlock, search, and library infrastructure.
 */
@Composable
fun TvCinematicShell(
    player: PlayerState,
    lib: LibraryData,
    search: SearchState,
    shorts: ShortsState,
    scope: CoroutineScope,
    onSignInRequest: () -> Unit,
    signingIn: Boolean,
    onSignInDone: () -> Unit,
    onSignInCancel: () -> Unit,
    openChannel: String?,
    channelState: ChannelState?,
    onOpenChannel: (String) -> Unit,
    onCloseChannel: () -> Unit,
    openPlaylist: PlaylistRef?,
    playlistFeed: FeedState?,
    playlistOverChannel: Boolean,
    onOpenPlaylist: (PlaylistRef, Boolean) -> Unit,
    onClosePlaylist: () -> Unit,
    openHistory: Boolean,
    onOpenHistory: (Boolean) -> Unit,
    openDownloads: Boolean,
    onOpenDownloads: (Boolean) -> Unit,
    onOptions: (VideoItem, PlaylistRef?) -> Unit,
) {
    val context = LocalContext.current
    val reduced = rememberReducedMotion()
    var destination by rememberSaveable { mutableStateOf(TvDestination.Home) }
    var shortsReturnTo by rememberSaveable { mutableStateOf(TvDestination.Home) }
    var settingsStart by remember { mutableStateOf<SettingsPage?>(null) }
    val detailsStack = remember { mutableStateListOf<VideoItem>() }
    val focusCoordinator = remember { TvFocusCoordinator() }
    val shortFocus = remember { FocusRequester() }
    val shortsBarFocus = remember { FocusRequester() }
    val playerOpen = player.current != null && player.expanded

    // Manage Shorts playback lifecycle cleanly when entering/leaving TV Shorts destination.
    var resumeMainAfterShorts by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(destination) {
        if (destination == TvDestination.Shorts) {
            resumeMainAfterShorts = resumeMainAfterShorts || player.isPlaying
            player.controller?.pause()
            player.setVideoAside(true)
            shorts.enter()
        } else if (shorts.active) {
            shorts.leave()
            player.setVideoAside(false)
            if (resumeMainAfterShorts) player.controller?.play()
            resumeMainAfterShorts = false
        }
    }
    LaunchedEffect(ShortsSetting.enabled) {
        if (!ShortsSetting.enabled && destination == TvDestination.Shorts) {
            destination = shortsReturnTo
        }
    }
    SideEffect {
        StatusBarOverVideo.shorts = destination == TvDestination.Shorts && openChannel == null
        shorts.onMessage = { player.actionMessage = it }
        shorts.mainBusy = { player.isBuffering }
        shorts.cover(destination == TvDestination.Shorts && openChannel != null)
    }

    // Respond to external intents (search widget / notifications) cleanly on TV.
    LaunchedEffect(OpenDownloads.search) {
        if (OpenDownloads.search) {
            OpenDownloads.search = false
            detailsStack.clear()
            destination = TvDestination.Search
        }
    }

    // Keep Phone-to-TV status snapshot fresh for connected phone remotes (no UI thread blocking on socket reads).
    SideEffect {
        val active = player.current
        TvCastHost.currentStatus = CastTvStatus(
            tvId = TvCastHost.tvId,
            tvName = TvCastHost.tvName,
            videoId = active?.id,
            title = active?.title.orEmpty(),
            channel = active?.channel.orEmpty(),
            isPlaying = player.isPlaying,
            positionMs = player.positionMs,
            durationMs = player.durationMs,
        )
    }

    // Surface pairing / unpair confirmations from TvCastHost through the existing toast banner.
    LaunchedEffect(TvCastHost.notice) {
        val msg = TvCastHost.notice ?: return@LaunchedEffect
        TvCastHost.notice = null
        player.actionMessage = msg
    }

    // Complete phone-to-TV sign-in: refresh feeds/library, player account state, and confirm signed-in name.
    LaunchedEffect(TvCastHost.signInSuccessEvent?.seq) {
        val event = TvCastHost.signInSuccessEvent ?: return@LaunchedEffect
        TvCastHost.consumeSignInSuccess(event.seq)
        lib.reset()
        player.refreshAccountState()
        player.actionMessage = str(R.string.tv_signin_signed_in_as, event.accountName)
    }

    // Dispatch authenticated remote commands received from a paired phone.
    LaunchedEffect(TvCastHost.pendingCommand?.seq) {
        val incoming = TvCastHost.pendingCommand ?: return@LaunchedEffect
        TvCastHost.consumeCommand(incoming.seq)
        when (val cmd = incoming.command) {
            is CastCommand.Play -> {
                TvCastHost.closePairingDialog()
                detailsStack.clear()
                onClosePlaylist()
                onCloseChannel()
                onOpenHistory(false)
                onOpenDownloads(false)
                if (destination == TvDestination.Shorts) destination = shortsReturnTo
                val video = VideoItem(
                    id = cmd.videoId,
                    title = cmd.title,
                    channel = cmd.channel,
                    channelUrl = null,
                    thumbnail = cmd.thumbnail ?: "https://i.ytimg.com/vi/${cmd.videoId}/hqdefault.jpg",
                    avatar = null,
                    durationSec = 0L,
                    views = -1L,
                    uploaded = null,
                )
                player.open(video, expand = true, startAtMs = cmd.positionMs)
                player.actionMessage = str(R.string.tv_cast_phone_sent)
            }
            CastCommand.PlayPause -> {
                if (player.current != null) player.togglePlay()
            }
            is CastCommand.SetPlaying -> {
                if (player.current != null && cmd.playing != player.isPlaying) player.togglePlay()
            }
            is CastCommand.Seek -> {
                if (player.current != null) player.seekTo(cmd.positionMs)
            }
            is CastCommand.SeekDelta -> {
                if (player.current != null && player.durationMs > 0L) {
                    player.seekTo((player.positionMs + cmd.deltaMs).coerceIn(0L, player.durationMs))
                }
            }
            is CastCommand.Search -> {
                TvCastHost.closePairingDialog()
                player.expanded = false
                detailsStack.clear()
                onClosePlaylist()
                onCloseChannel()
                onOpenHistory(false)
                onOpenDownloads(false)
                destination = TvDestination.Search
                search.submit(cmd.query)
            }
            is CastCommand.VolumeDelta, is CastCommand.VolumeSet -> Unit // handled immediately via AudioManager in TvCastHost
        }
    }

    fun openDetails(video: VideoItem) {
        detailsStack.add(video)
    }

    fun playVideo(video: VideoItem) {
        if (destination == TvDestination.Shorts) destination = shortsReturnTo
        player.open(video)
    }

    fun selectDestination(target: TvDestination) {
        detailsStack.clear()
        onClosePlaylist()
        onCloseChannel()
        onOpenHistory(false)
        onOpenDownloads(false)
        if (target == TvDestination.Shorts && destination != TvDestination.Shorts) {
            shortsReturnTo = destination
        }
        if (target != TvDestination.Settings) settingsStart = null
        destination = target
    }

    // Back navigation order: Player -> SignIn -> Overlays -> Details Stack -> Shorts Comments -> Non-Home Destination
    BackHandler(enabled = !playerOpen && !signingIn && openChannel == null && openPlaylist == null && !openHistory && !openDownloads && detailsStack.isEmpty() && destination != TvDestination.Home) {
        if (destination == TvDestination.Shorts) {
            if (shorts.commentsOpen) shorts.commentsOpen = false
            else if (shorts.channelMenu) shorts.channelMenu = false
            else destination = shortsReturnTo
        } else {
            destination = TvDestination.Home
        }
    }

    val showSidebar = !playerOpen &&
        !signingIn &&
        detailsStack.isEmpty() &&
        destination != TvDestination.Shorts &&
        openChannel == null &&
        openPlaylist == null &&
        !openHistory &&
        !openDownloads

    val contentStartPadding = if (showSidebar) TvSidebarCollapsedWidth else 0.dp
    val tvOverlayPadding = PaddingValues(start = 24.dp, end = 24.dp, bottom = 36.dp)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CinematicColors.Background),
    ) {
        // Primary Content Canvas
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = contentStartPadding),
        ) {
            AnimatedContent(
                targetState = destination,
                transitionSpec = {
                    if (reduced) fadeIn(snap()) togetherWith fadeOut(snap())
                    else fadeIn(tween(220)) togetherWith fadeOut(tween(150))
                },
                label = "tvDestinations",
            ) { dest ->
                when (dest) {
                    TvDestination.Home -> TvHomeScreen(
                        lib = lib,
                        player = player,
                        focusCoordinator = focusCoordinator,
                        onPlay = ::playVideo,
                        onMoreInfo = ::openDetails,
                        onAddToQueue = player::addToQueue,
                    )
                    TvDestination.Explore -> TvExploreScreen(
                        focusCoordinator = focusCoordinator,
                        onVideoClick = ::openDetails,
                        onChannelClick = onOpenChannel,
                    )
                    TvDestination.Search -> TvSearchScreen(
                        state = search,
                        focusCoordinator = focusCoordinator,
                        onVideoClick = ::openDetails,
                        onChannelClick = onOpenChannel,
                        onPlaylistClick = { onOpenPlaylist(it, false) },
                    )
                    TvDestination.Subscriptions -> TvSubscriptionsScreen(
                        lib = lib,
                        focusCoordinator = focusCoordinator,
                        onVideoClick = ::openDetails,
                        onChannelClick = onOpenChannel,
                        onSignIn = onSignInRequest,
                        onSignInWithPhone = { TvCastHost.openPhoneSignInDialog(context) },
                    )
                    TvDestination.Shorts -> TvShortsWrapper(
                        shorts = shorts,
                        shortFocus = shortFocus,
                        barFocus = shortsBarFocus,
                        onBack = { destination = shortsReturnTo },
                        onOpenChannel = onOpenChannel,
                    )
                    TvDestination.Library -> TvLibraryScreen(
                        lib = lib,
                        player = player,
                        focusCoordinator = focusCoordinator,
                        onVideoClick = ::openDetails,
                        onOpenPlaylist = { onOpenPlaylist(it, false) },
                        onOpenHistory = { onOpenHistory(true) },
                        onOpenDownloads = { onOpenDownloads(true) },
                        onSignIn = onSignInRequest,
                        onSignInWithPhone = { TvCastHost.openPhoneSignInDialog(context) },
                    )
                    TvDestination.Settings -> Box(
                        Modifier
                            .fillMaxSize()
                            .background(CinematicColors.Background),
                    ) {
                        SettingsScreen(
                            player = player,
                            active = destination == TvDestination.Settings && !playerOpen && !signingIn,
                            onClose = { destination = TvDestination.Home },
                            onSignIn = onSignInRequest,
                            startPage = settingsStart,
                            onOpenDownloads = { onOpenDownloads(true) },
                            onSignedOut = { lib.reset(); player.refreshAccountState() },
                            wide = true,
                        )
                    }
                }
            }
        }

        // Collapsible Left Navigation Sidebar (overlays cleanly when expanded so content never reflows)
        if (showSidebar) {
            TvSidebar(
                selected = destination,
                destinations = TvDestination.visibleEntries(),
                focusCoordinator = focusCoordinator,
                onSelect = ::selectDestination,
                onAccountClick = {
                    if (Account.signedIn) {
                        settingsStart = SettingsPage.Account
                        selectDestination(TvDestination.Settings)
                    } else {
                        onSignInRequest()
                    }
                },
                onPairPhone = { TvCastHost.openPairingDialog() },
                pairedCount = TvCastHost.pairedClients.size,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .zIndex(10f),
            )
        }

        // Floating corner Now Playing pill when audio/video continues in background
        val activeVideo = player.current
        if (activeVideo != null && !playerOpen && destination != TvDestination.Shorts && detailsStack.isEmpty()) {
            TvNowPlayingBadge(
                video = activeVideo,
                isPlaying = player.isPlaying,
                onClick = { player.expanded = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 36.dp, bottom = 28.dp)
                    .zIndex(12f),
            )
        }

        // Video Details Overlay Stack
        AnimatedVisibility(
            visible = detailsStack.isNotEmpty() && !playerOpen,
            enter = if (reduced) fadeIn(snap()) else fadeIn(tween(220)),
            exit = if (reduced) fadeOut(snap()) else fadeOut(tween(160)),
            modifier = Modifier.zIndex(20f),
        ) {
            detailsStack.lastOrNull()?.let { targetVideo ->
                TvVideoDetailsScreen(
                    video = targetVideo,
                    player = player,
                    onBack = { if (detailsStack.isNotEmpty()) detailsStack.removeAt(detailsStack.lastIndex) },
                    onPlay = ::playVideo,
                    onSelectRelated = { related -> detailsStack.add(related) },
                    onOpenChannel = { url -> onOpenChannel(url) },
                )
            }
        }

        // History Overlay
        AnimatedVisibility(
            visible = openHistory && !playerOpen,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(260)) { it / 4 } + fadeIn(tween(180)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(150)),
            modifier = Modifier.zIndex(25f),
        ) {
            Box(Modifier.tvPage()) {
                HistoryScreen(
                    feed = lib.history,
                    contentPadding = tvOverlayPadding,
                    onBack = { onOpenHistory(false) },
                    onOpen = ::openDetails,
                )
            }
        }

        // Downloads Overlay
        AnimatedVisibility(
            visible = openDownloads && !playerOpen,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(260)) { it / 4 } + fadeIn(tween(180)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(150)),
            modifier = Modifier.zIndex(25f),
        ) {
            Box(Modifier.tvPage()) {
                DownloadsScreen(
                    contentPadding = tvOverlayPadding,
                    onBack = { onOpenDownloads(false) },
                    onOpen = ::playVideo,
                    onSettings = {
                        onOpenDownloads(false)
                        settingsStart = SettingsPage.Downloads
                        destination = TvDestination.Settings
                    },
                    player = player,
                )
            }
        }

        // Playlist Overlay
        AnimatedVisibility(
            visible = openPlaylist != null && playlistFeed != null && !playerOpen,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(260)) { it / 4 } + fadeIn(tween(180)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(150)),
            modifier = Modifier.zIndex(if (playlistOverChannel) 31f else 28f),
        ) {
            val pl = openPlaylist
            val feed = playlistFeed
            if (pl != null && feed != null) {
                val editable = Account.signedIn && (pl.id == "WL" || lib.playlists.any { it.id == pl.id })
                Box(Modifier.tvPage()) {
                    PlaylistScreen(
                        playlist = pl,
                        feed = feed,
                        contentPadding = tvOverlayPadding,
                        onBack = onClosePlaylist,
                        onOpen = ::openDetails,
                        onPlayAll = { shuffle -> player.playAll(feed.videos.filterNot(Dismissed::hides), shuffle) },
                        onRemove = if (editable) { v -> removeFromPlaylist(scope, feed, pl, v, player) } else null,
                        onOptions = if (editable) { v -> onOptions(v, pl) } else null,
                    )
                }
            }
        }

        // Channel Overlay
        AnimatedVisibility(
            visible = openChannel != null && channelState != null && !playerOpen,
            enter = if (reduced) fadeIn(snap()) else slideInHorizontally(tween(260)) { it / 4 } + fadeIn(tween(180)),
            exit = if (reduced) fadeOut(snap()) else slideOutHorizontally(tween(200)) { it / 4 } + fadeOut(tween(150)),
            modifier = Modifier.zIndex(29f),
        ) {
            channelState?.let { ch ->
                Box(Modifier.tvPage()) {
                    ChannelScreen(
                        state = ch,
                        contentPadding = tvOverlayPadding,
                        onBack = onCloseChannel,
                        onOpen = ::openDetails,
                        onOpenShorts = { list ->
                            onCloseChannel()
                            shorts.openList(list)
                            shortsReturnTo = destination
                            destination = TvDestination.Shorts
                        },
                        onOpenPlaylist = { pl -> onOpenPlaylist(pl, true) },
                        onMessage = { player.actionMessage = it },
                    )
                }
            }
        }

        // Fullscreen Cinematic TV Player
        if (playerOpen) {
            Box(Modifier.fillMaxSize().zIndex(40f)) {
                TvPlayer(
                    state = player,
                    onClose = { player.expanded = false },
                    onOpen = player::open,
                    onChannel = { url ->
                        player.expanded = false
                        onOpenChannel(url)
                    },
                )
            }
        }

        // Google Sign-In Overlay
        if (signingIn) {
            Box(Modifier.fillMaxSize().zIndex(50f).tvPage()) {
                SignInScreen(onDone = onSignInDone, onCancel = onSignInCancel)
            }
        }

        // Phone-to-TV 4-digit Pairing Dialog Overlay (touch-free D-pad trapped)
        if (TvCastHost.pairingDialogOpen) {
            TvPairingDialog(
                tvName = TvCastHost.tvName,
                challenge = TvCastHost.activeChallenge,
                pairedCount = TvCastHost.pairedClients.size,
                onNewCode = { TvCastHost.refreshPairingCode() },
                onUnpairAll = { TvCastHost.unpairAll() },
                onDismiss = { TvCastHost.closePairingDialog() },
                modifier = Modifier.zIndex(55f),
            )
        }

        // Full-screen "Sign in with your phone" Dialog Overlay (4-digit code + backup QR, D-pad trapped)
        if (TvCastHost.signInDialogOpen) {
            TvPhoneSignInDialog(
                tvId = TvCastHost.tvId,
                lanIp = TvCastHost.lanHostIp,
                port = TvCastHost.listeningPort,
                challenge = TvCastHost.activeChallenge,
                awaitingSession = TvCastHost.signInAwaitingSession,
                keyFingerprint = TvCastHost.signInKeyFingerprint,
                tvName = TvCastHost.tvName,
                onNewCode = { TvCastHost.refreshPairingCode() },
                onCancel = { TvCastHost.closePhoneSignInDialog() },
                modifier = Modifier.zIndex(56f),
            )
        }

        // Action toast banner
        if (!playerOpen) {
            QueueMessage(
                player = player,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 28.dp)
                    .zIndex(60f),
            )
        }
    }
}

/**
 * TV Shorts presentation wrapper: centers vertical Shorts cleanly on #08090D with subtle remote control hints.
 */
@Composable
private fun TvShortsWrapper(
    shorts: ShortsState,
    shortFocus: FocusRequester,
    barFocus: FocusRequester,
    onBack: () -> Unit,
    onOpenChannel: (String) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CinematicColors.Background),
    ) {
        ShortsScreen(
            shorts = shorts,
            progress = { 1f },
            overlayBottom = 104.dp,
            shortFocus = shortFocus,
            barFocus = barFocus,
        )
        ShortsBar(
            shorts = shorts,
            progress = { 1f },
            onBack = onBack,
            focus = barFocus,
            shortFocus = shortFocus,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 36.dp, bottom = 28.dp)
                .width(NavWidth)
                .height(NavHeight),
        )
        ShortsChannelMenu(shorts, bottom = 102.dp, onChannel = onOpenChannel)

        // Subtle remote key hints in top-left safe area
        Column(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 36.dp, top = 28.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(CinematicColors.SurfacePrimary.copy(alpha = 0.76f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.cinematic_shorts_hint_nav), color = CinematicColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.cinematic_shorts_hint_play), color = CinematicColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.cinematic_shorts_hint_actions), color = CinematicColors.TextSecondary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(stringResource(R.string.cinematic_shorts_hint_back), color = CinematicColors.TextMuted, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
        }
    }
}

/** Floating corner badge showing active background playback on TV so the user can return to TvPlayer anytime. */
@Composable
private fun TvNowPlayingBadge(
    video: VideoItem,
    isPlaying: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .width(310.dp)
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.05f, focusTone = false, onClick = onClick)
            .clip(shape)
            .background(if (focused) Color.White else CinematicColors.CardElevated.copy(alpha = 0.94f))
            .border(if (focused) 2.5.dp else 1.dp, if (focused) Color.White else Color.White.copy(alpha = 0.14f), shape)
            .padding(8.dp)
            .testTag("tv_now_playing_badge"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Thumbnail(video.thumbnail, Modifier.width(84.dp).aspectRatio(16f / 9f), radius = 10)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.cinematic_now_playing).uppercase(),
                color = if (focused) CinematicColors.AccentRed else CinematicColors.AccentRed,
                fontSize = 10.sp,
                fontWeight = FontWeight.Black,
                letterSpacing = 0.8.sp,
            )
            Text(
                text = video.title,
                color = if (focused) CinematicColors.Background else Color.White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = stringResource(if (isPlaying) R.string.video_pause else R.string.video_play),
            tint = if (focused) CinematicColors.Background else Color.White,
            modifier = Modifier.size(22.dp),
        )
    }
}
