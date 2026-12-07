package com.decio.skipii

import android.view.inputmethod.InputMethodManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

// ── Phone side: Discovery, 4-digit Pairing & Remote Control Sheet ──────────────

/**
 * Phone-side "Play on TV" bottom sheet.
 * Discovers TVs on the same Wi-Fi/Ethernet while open, pairs via 4-digit code shown on the TV,
 * sends [targetVideo] at [startPositionMs] once connected, and stays open as a live remote control
 * (play/pause, seek, volume, and TV search bar).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastSheet(
    targetVideo: VideoItem?,
    startPositionMs: Long,
    onVideoSent: () -> Unit,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var switchingTv by remember { mutableStateOf(false) }
    var sentTargetId by remember(targetVideo?.id) { mutableStateOf<String?>(null) }

    // Discover only while the sheet is visible so mDNS/multicast stays silent otherwise.
    DisposableEffect(Unit) {
        TvCastClient.startDiscovery(context)
        onDispose { TvCastClient.stopDiscovery() }
    }

    val connected = TvCastClient.connectedTv
    val pairing = TvCastClient.pairingTarget

    // Auto-send the requested video as soon as a TV is connected (or finishes pairing).
    LaunchedEffect(connected?.id, targetVideo?.id) {
        val tv = connected ?: return@LaunchedEffect
        val video = targetVideo ?: return@LaunchedEffect
        if (sentTargetId == video.id) return@LaunchedEffect
        sentTargetId = video.id
        if (TvCastClient.sendPlay(video, startPositionMs)) {
            onVideoSent()
            onMessage(str(R.string.cast_sent_video, tv.name))
        }
    }

    // Keep TV playback position and volume fresh while the remote is open.
    LaunchedEffect(connected?.id, switchingTv) {
        if (connected == null || switchingTv) return@LaunchedEffect
        while (isActive) {
            TvCastClient.fetchStatus()
            delay(1_500L)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = c.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            when {
                pairing != null -> CastPairingSection(
                    tv = pairing,
                    busy = TvCastClient.busy,
                    error = TvCastClient.errorMessage,
                    onSubmitCode = { code ->
                        scope.launch {
                            if (TvCastClient.confirmPairing(pairing, code)) {
                                switchingTv = false
                            }
                        }
                    },
                    onRequestNewCode = {
                        scope.launch { TvCastClient.requestPairingCode(pairing, forceNew = true) }
                    },
                    onBack = { TvCastClient.cancelPairing() },
                )

                connected != null && !switchingTv -> CastRemoteSection(
                    tv = connected,
                    status = TvCastClient.remoteStatus,
                    targetVideo = targetVideo,
                    startPositionMs = startPositionMs,
                    error = TvCastClient.errorMessage,
                    onSwitchTv = { switchingTv = true },
                    onDisconnect = {
                        TvCastClient.disconnect()
                        switchingTv = false
                    },
                    onSendTarget = { video ->
                        scope.launch {
                            if (TvCastClient.sendPlay(video, startPositionMs)) {
                                sentTargetId = video.id
                                onVideoSent()
                                onMessage(str(R.string.cast_sent_video, connected.name))
                            }
                        }
                    },
                    onPlayPause = { scope.launch { TvCastClient.sendPlayPause() } },
                    onSeekDelta = { delta -> scope.launch { TvCastClient.sendSeekDelta(delta) } },
                    onSeekTo = { pos -> scope.launch { TvCastClient.sendSeek(pos) } },
                    onVolumeDelta = { delta -> scope.launch { TvCastClient.sendVolumeDelta(delta) } },
                    onSendSearch = { query ->
                        scope.launch {
                            if (TvCastClient.sendSearch(query)) {
                                onMessage(str(R.string.cast_sent_search, connected.name))
                            }
                        }
                    },
                )

                else -> CastDiscoverySection(
                    hasLan = TvCastClient.hasLan,
                    scanning = TvCastClient.scanning,
                    tvs = TvCastClient.discoveredTvs,
                    connectedId = connected?.id,
                    pairedIds = TvCastClient.pairedTvIds,
                    busy = TvCastClient.busy,
                    error = TvCastClient.errorMessage,
                    showBackToRemote = connected != null && switchingTv,
                    onBackToRemote = { switchingTv = false },
                    onRetry = { TvCastClient.restartDiscovery(context) },
                    onPickTv = { tv ->
                        scope.launch {
                            val ok = TvCastClient.selectTv(tv)
                            if (ok) switchingTv = false
                        }
                    },
                    onForgetTv = { tv -> TvCastClient.forgetTv(tv.id) },
                )
            }
        }
    }
}

@Composable
private fun CastDiscoverySection(
    hasLan: Boolean,
    scanning: Boolean,
    tvs: List<DiscoveredTv>,
    connectedId: String?,
    pairedIds: Set<String>,
    busy: Boolean,
    error: String?,
    showBackToRemote: Boolean,
    onBackToRemote: () -> Unit,
    onRetry: () -> Unit,
    onPickTv: (DiscoveredTv) -> Unit,
    onForgetTv: (DiscoveredTv) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Rounded.Cast, contentDescription = null, tint = c.primary, modifier = Modifier.size(24.dp))
            Text(
                text = stringResource(R.string.cast_sheet_title),
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 20.sp,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (showBackToRemote) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(c.surfaceContainerHigh)
                        .pressable(onClick = onBackToRemote)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    Text(stringResource(R.string.cast_connected_badge), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
            if (scanning || busy) {
                CircularProgressIndicator(color = c.primary, strokeWidth = 2.5.dp, modifier = Modifier.size(20.dp))
            } else {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(c.surfaceContainerHigh)
                        .pressable(onClick = onRetry)
                        .testTag("cast_rescan_button"),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.cast_retry), tint = c.onSurface, modifier = Modifier.size(20.dp))
                }
            }
        }
    }

    if (error != null) {
        CastErrorBanner(error)
    }

    if (!hasLan) {
        CastEmptyBox(
            icon = Icons.Rounded.WifiOff,
            title = stringResource(R.string.cast_no_lan_title),
            body = stringResource(R.string.cast_no_lan_body),
            actionLabel = stringResource(R.string.cast_retry),
            onAction = onRetry,
        )
        return
    }

    if (tvs.isEmpty()) {
        CastEmptyBox(
            icon = Icons.Rounded.Tv,
            title = stringResource(if (scanning) R.string.cast_scanning else R.string.cast_no_tvs_title),
            body = stringResource(R.string.cast_no_tvs_body),
            actionLabel = stringResource(R.string.cast_retry),
            onAction = onRetry,
        )
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tvs.forEach { tv ->
            val isConnected = tv.id == connectedId
            val isPaired = tv.id in pairedIds
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(if (isConnected) c.primaryContainer else c.surfaceContainerHigh)
                    .pressable(enabled = !busy, pressedScale = 0.98f) { onPickTv(tv) }
                    .padding(horizontal = 14.dp, vertical = 14.dp)
                    .testTag("cast_tv_row_${tv.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(if (isConnected) c.primary else c.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isConnected) Icons.Rounded.CastConnected else Icons.Rounded.Tv,
                        contentDescription = null,
                        tint = if (isConnected) c.onPrimary else c.onSurface,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = tv.name,
                        color = if (isConnected) c.onPrimaryContainer else c.onSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            isConnected -> stringResource(R.string.cast_connected_badge)
                            isPaired -> stringResource(R.string.cast_paired_badge)
                            else -> tv.host
                        },
                        color = if (isConnected) c.onPrimaryContainer.copy(alpha = 0.8f) else c.onSurfaceVariant,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                if (isPaired) {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(c.surfaceContainerHighest.copy(alpha = 0.7f))
                            .pressable { onForgetTv(tv) }
                            .testTag("cast_forget_${tv.id}"),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = stringResource(R.string.cast_forget),
                            tint = c.onSurfaceVariant,
                            modifier = Modifier.size(19.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CastPairingSection(
    tv: DiscoveredTv,
    busy: Boolean,
    error: String?,
    onSubmitCode: (String) -> Unit,
    onRequestNewCode: () -> Unit,
    onBack: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    var code by remember(tv.id) { mutableStateOf("") }
    val requester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val view = LocalView.current

    fun submit() {
        if (code.length != 4 || busy) return
        keyboard?.hide()
        focus.clearFocus()
        view.postDelayed({
            view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        }, 120)
        onSubmitCode(code)
    }

    LaunchedEffect(tv.id) {
        delay(120)
        runCatching { requester.requestFocus() }
    }

    Text(
        text = stringResource(R.string.cast_pair_title, tv.name),
        fontFamily = RoundedHeavy,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 20.sp,
    )
    Text(
        text = stringResource(R.string.cast_pair_body),
        color = c.onSurfaceVariant,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    )

    if (error != null) {
        CastErrorBanner(error)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(c.surfaceContainerHigh)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (code.isEmpty()) {
            Text(
                text = stringResource(R.string.cast_pair_hint),
                color = c.onSurfaceVariant.copy(alpha = 0.6f),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 4.sp,
            )
        }
        BasicTextField(
            value = code,
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(4)
                code = digits
                if (digits.length == 4) submit()
            },
            singleLine = true,
            textStyle = TextStyle(
                color = c.onSurface,
                fontSize = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = 12.sp,
                textAlign = TextAlign.Center,
            ),
            cursorBrush = SolidColor(c.primary),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(requester)
                .testTag("cast_pair_code_input"),
        )
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(c.surfaceContainerHigh)
                .pressable(enabled = !busy, onClick = onBack)
                .testTag("cast_pair_back_button"),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(R.string.cast_pair_back), fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .height(48.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(if (code.length == 4 && !busy) c.primary else c.surfaceContainerHighest)
                .pressable(enabled = code.length == 4 && !busy, onClick = ::submit)
                .testTag("cast_pair_confirm_button"),
            contentAlignment = Alignment.Center,
        ) {
            if (busy) {
                CircularProgressIndicator(color = c.onPrimary, strokeWidth = 2.5.dp, modifier = Modifier.size(20.dp))
            } else {
                Text(
                    stringResource(R.string.cast_pair_confirm),
                    color = if (code.length == 4) c.onPrimary else c.onSurfaceVariant,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 14.sp,
                )
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .pressable(enabled = !busy, onClick = onRequestNewCode)
            .padding(vertical = 10.dp)
            .testTag("cast_pair_new_code_button"),
        contentAlignment = Alignment.Center,
    ) {
        Text(stringResource(R.string.cast_pair_request_new), color = c.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp)
    }
}

@Composable
private fun CastRemoteSection(
    tv: DiscoveredTv,
    status: CastTvStatus?,
    targetVideo: VideoItem?,
    startPositionMs: Long,
    error: String?,
    onSwitchTv: () -> Unit,
    onDisconnect: () -> Unit,
    onSendTarget: (VideoItem) -> Unit,
    onPlayPause: () -> Unit,
    onSeekDelta: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onVolumeDelta: (Int) -> Unit,
    onSendSearch: (String) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    val view = LocalView.current

    var searchText by remember { mutableStateOf("") }
    var draggingSeek by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    fun submitSearch() {
        val clean = CastProtocol.sanitizeQuery(searchText) ?: return
        keyboard?.hide()
        focus.clearFocus()
        // Window-level IME hide matches SearchScreen.submit (CLAUDE.md rule 4).
        view.postDelayed({
            view.context.getSystemService(InputMethodManager::class.java)?.hideSoftInputFromWindow(view.windowToken, 0)
        }, 120)
        onSendSearch(clean)
        searchText = ""
    }

    // Header: connected TV + Switch / Disconnect
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(c.primary),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.CastConnected, contentDescription = null, tint = c.onPrimary, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                text = tv.name,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 18.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.cast_connected_badge),
                color = c.primary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(c.surfaceContainerHigh)
                .pressable(onClick = onSwitchTv)
                .padding(horizontal = 12.dp, vertical = 8.dp)
                .testTag("cast_switch_tv_button"),
        ) {
            Text(stringResource(R.string.cast_switch_tv), fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(c.surfaceContainerHigh)
                .pressable(onClick = onDisconnect)
                .testTag("cast_disconnect_button"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.cast_disconnect), tint = c.onSurface, modifier = Modifier.size(19.dp))
        }
    }

    if (error != null) {
        CastErrorBanner(error)
    }

    // Quick button to send the currently selected video if it isn't already on the TV.
    if (targetVideo != null && status?.videoId != targetVideo.id) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(c.primaryContainer)
                .pressable(pressedScale = 0.98f) { onSendTarget(targetVideo) }
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .testTag("cast_send_current_button"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.PlayArrow, contentDescription = null, tint = c.onPrimaryContainer, modifier = Modifier.size(22.dp))
            Text(
                text = stringResource(R.string.cast_remote_send_current, targetVideo.title.ifBlank { targetVideo.id }),
                color = c.onPrimaryContainer,
                fontWeight = FontWeight.Bold,
                fontSize = 13.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }

    // Now Playing + Seek + Transport Controls
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(c.surfaceContainerHigh)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.cast_remote_now_playing).uppercase(),
            color = c.primary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Black,
            letterSpacing = 0.8.sp,
        )
        Text(
            text = status?.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.cast_remote_nothing_playing),
            fontWeight = FontWeight.Bold,
            fontSize = 16.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        status?.channel?.takeIf { it.isNotBlank() }?.let { ch ->
            Text(ch, color = c.onSurfaceVariant, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        val durMs = status?.durationMs ?: 0L
        val posMs = status?.positionMs ?: 0L
        if (durMs > 0L) {
            val shownFraction = if (draggingSeek) dragFraction else (posMs.toFloat() / durMs.toFloat()).coerceIn(0f, 1f)
            val shownPosMs = if (draggingSeek) (dragFraction * durMs).toLong() else posMs
            Slider(
                value = shownFraction,
                onValueChange = {
                    draggingSeek = true
                    dragFraction = it
                },
                onValueChangeFinished = {
                    draggingSeek = false
                    onSeekTo((dragFraction * durMs).toLong())
                },
                colors = SliderDefaults.colors(
                    thumbColor = c.primary,
                    activeTrackColor = c.primary,
                    inactiveTrackColor = c.surfaceContainerHighest,
                ),
                modifier = Modifier.fillMaxWidth().testTag("cast_remote_seek_slider"),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(formatDuration(shownPosMs), color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                Text(formatDuration(durMs), color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(c.surfaceContainerHighest)
                    .pressable { onSeekDelta(-10_000L) }
                    .testTag("cast_remote_back10"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Replay10, contentDescription = stringResource(R.string.cast_remote_back_10), tint = c.onSurface, modifier = Modifier.size(28.dp))
            }
            Box(
                modifier = Modifier
                    .size(66.dp)
                    .clip(CircleShape)
                    .background(c.primary)
                    .pressable(onClick = onPlayPause)
                    .testTag("cast_remote_play_pause"),
                contentAlignment = Alignment.Center,
            ) {
                val playing = status?.isPlaying == true
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = stringResource(if (playing) R.string.video_pause else R.string.video_play),
                    tint = c.onPrimary,
                    modifier = Modifier.size(34.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(c.surfaceContainerHighest)
                    .pressable { onSeekDelta(10_000L) }
                    .testTag("cast_remote_fwd10"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Forward10, contentDescription = stringResource(R.string.cast_remote_forward_10), tint = c.onSurface, modifier = Modifier.size(28.dp))
            }
        }
    }

    // TV Volume Controls
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.surfaceContainerHigh)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(c.surfaceContainerHighest)
                .pressable { onVolumeDelta(-1) }
                .testTag("cast_remote_vol_down"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.VolumeDown, contentDescription = stringResource(R.string.cast_remote_vol_down), tint = c.onSurface, modifier = Modifier.size(24.dp))
        }
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.cast_remote_volume), color = c.onSurfaceVariant, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            val vol = status?.volume ?: 0
            val max = (status?.maxVolume ?: 15).coerceAtLeast(1)
            val pct = (vol.toFloat() / max.toFloat()).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(CircleShape)
                    .background(c.surfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(pct)
                        .height(6.dp)
                        .clip(CircleShape)
                        .background(c.primary),
                )
            }
        }
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(CircleShape)
                .background(c.surfaceContainerHighest)
                .pressable { onVolumeDelta(1) }
                .testTag("cast_remote_vol_up"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = stringResource(R.string.cast_remote_vol_up), tint = c.onSurface, modifier = Modifier.size(24.dp))
        }
    }

    // Type-to-search box pushed directly to TV's Search screen
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(c.surfaceContainerHigh)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Rounded.Search, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (searchText.isEmpty()) {
                Text(stringResource(R.string.cast_remote_search_hint), color = c.onSurfaceVariant.copy(alpha = 0.7f), fontSize = 15.sp)
            }
            BasicTextField(
                value = searchText,
                onValueChange = { searchText = it.take(CastProtocol.MAX_SEARCH_QUERY_LEN) },
                singleLine = true,
                textStyle = TextStyle(color = c.onSurface, fontSize = 15.sp, fontWeight = FontWeight.Medium),
                cursorBrush = SolidColor(c.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { submitSearch() }),
                modifier = Modifier.fillMaxWidth().testTag("cast_remote_search_input"),
            )
        }
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(if (searchText.isNotBlank()) c.primary else c.surfaceContainerHighest)
                .pressable(enabled = searchText.isNotBlank(), onClick = ::submitSearch)
                .testTag("cast_remote_search_send"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.Send,
                contentDescription = stringResource(R.string.cast_remote_search_send),
                tint = if (searchText.isNotBlank()) c.onPrimary else c.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun CastErrorBanner(message: String) {
    val c = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(c.errorContainer)
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Text(message, color = c.onErrorContainer, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, lineHeight = 18.sp)
    }
}

@Composable
private fun CastEmptyBox(
    icon: ImageVector,
    title: String,
    body: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(c.surfaceContainerHigh)
            .padding(horizontal = 20.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = c.onSurfaceVariant, modifier = Modifier.size(36.dp))
        Text(title, fontWeight = FontWeight.ExtraBold, fontSize = 16.sp, textAlign = TextAlign.Center)
        Text(body, color = c.onSurfaceVariant, fontSize = 13.5.sp, lineHeight = 19.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(c.primary)
                .pressable(onClick = onAction)
                .padding(horizontal = 20.dp, vertical = 10.dp),
        ) {
            Text(actionLabel, color = c.onPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        }
    }
}

// ── TV side: Touch-Free 4-Digit Pairing Overlay ────────────────────────────────

/**
 * Full D-pad focusable pairing modal shown on Android TV whenever a phone starts pairing
 * or when the user opens "Phone remote" from the TV sidebar.
 * All text respects TV legibility minimums (>= 14sp, body 16–18sp).
 */
@Composable
fun TvPairingDialog(
    tvName: String,
    challenge: PairingChallenge?,
    pairedCount: Int,
    onNewCode: () -> Unit,
    onUnpairAll: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(onBack = onDismiss)

    val closeFocus = remember { FocusRequester() }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        closeFocus.focusWhenReady()
    }
    LaunchedEffect(challenge?.expiresAtMs) {
        while (isActive) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val remainingSec = challenge?.let { ((it.expiresAtMs - nowMs) / 1000L).coerceAtLeast(0L) } ?: 0L
    val codeDigits = (challenge?.code ?: "----").padEnd(4, '-').take(4)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.80f))
            .trapFocus(),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = 580.dp)
                .fillMaxWidth(0.72f)
                .clip(RoundedCornerShape(24.dp))
                .background(CinematicColors.SurfacePrimary)
                .padding(horizontal = 36.dp, vertical = 32.dp)
                .testTag("tv_pairing_dialog"),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.Cast, contentDescription = null, tint = CinematicColors.AccentRed, modifier = Modifier.size(30.dp))
                Text(
                    text = stringResource(R.string.tv_cast_dialog_title),
                    color = Color.White,
                    fontFamily = RoundedHeavy,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 28.sp,
                )
            }

            challenge?.requesterName?.let { requester ->
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(CinematicColors.CardElevated)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.tv_cast_dialog_requester, requester),
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Text(
                text = stringResource(R.string.tv_cast_dialog_subtitle),
                color = CinematicColors.TextSecondary,
                fontSize = 16.sp,
                lineHeight = 23.sp,
                textAlign = TextAlign.Center,
            )

            // Large 4-digit pairing tiles readable from across the room
            Row(
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(vertical = 8.dp).testTag("tv_pairing_code_digits"),
            ) {
                codeDigits.forEach { ch ->
                    Box(
                        modifier = Modifier
                            .size(width = 84.dp, height = 96.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(CinematicColors.CardElevated),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = ch.toString(),
                            color = Color.White,
                            fontFamily = RoundedHeavy,
                            fontWeight = FontWeight.Black,
                            fontSize = 48.sp,
                        )
                    }
                }
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.tv_cast_dialog_device_name, tvName),
                    color = CinematicColors.TextSecondary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (challenge != null && remainingSec > 0L) {
                    Text(
                        text = stringResource(R.string.tv_cast_dialog_expires, remainingSec.toInt()),
                        color = CinematicColors.TextMuted,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvPairingButton(
                    label = stringResource(R.string.tv_cast_dialog_new_code),
                    primary = false,
                    onClick = onNewCode,
                    modifier = Modifier.testTag("tv_pairing_new_code"),
                )
                if (pairedCount > 0) {
                    TvPairingButton(
                        label = stringResource(R.string.tv_cast_dialog_unpair_all, pairedCount),
                        primary = false,
                        onClick = onUnpairAll,
                        modifier = Modifier.testTag("tv_pairing_unpair_all"),
                    )
                }
                TvPairingButton(
                    label = stringResource(R.string.tv_cast_dialog_close),
                    primary = true,
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(closeFocus).testTag("tv_pairing_close"),
                )
            }
        }
    }
}

@Composable
private fun TvPairingButton(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        focused -> Color.White
        primary -> CinematicColors.AccentRed
        else -> CinematicColors.CardElevated
    }
    val fg = when {
        focused -> CinematicColors.Background
        else -> Color.White
    }
    Box(
        modifier = modifier
            .height(50.dp)
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.06f, focusTone = false, onClick = onClick)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .padding(horizontal = 22.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 16.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}
