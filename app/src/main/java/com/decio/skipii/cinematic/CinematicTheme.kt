package com.decio.skipii

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil.compose.AsyncImage

/**
 * Skipii Cinematic Design System tokens and reusable streaming UI components.
 * Shared across Android TV and Android mobile with platform-appropriate sizing and focus cues.
 */
object CinematicColors {
    val Background = Color(0xFF08090D)
    val SurfacePrimary = Color(0xFF11131A)
    val SurfaceSecondary = Color(0xFF191C25)
    val CardElevated = Color(0xFF222633)
    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFA7AAB5)
    val TextMuted = Color(0xFF737887)
    val AccentRed = Color(0xFFE50914)
    val FocusWhite = Color(0xFFFFFFFF)

    val HeroBottomScrim = Brush.verticalGradient(
        0f to Color.Transparent,
        0.45f to Color(0x5508090D),
        0.78f to Color(0xCC08090D),
        1f to Background,
    )

    val HeroStartScrim = Brush.horizontalGradient(
        0f to Color(0xF008090D),
        0.42f to Color(0xB808090D),
        0.72f to Color(0x3808090D),
        1f to Color.Transparent,
    )

    val CardBottomScrim = Brush.verticalGradient(
        0f to Color.Transparent,
        0.6f to Color.Transparent,
        1f to Color(0xCC08090D),
    )

    val SidebarScrim = Brush.horizontalGradient(
        0f to Color(0xF508090D),
        0.75f to Color(0xE00B0D14),
        1f to Color.Transparent,
    )
}

/** High-resolution hero artwork URL for a YouTube video id (maxresdefault with hq720 fallback). */
internal fun heroArtworkUrls(video: VideoItem): Pair<String, String> {
    val maxRes = "https://i.ytimg.com/vi/${video.id}/maxresdefault.jpg"
    val fallback = sharperThumbnail(video.thumbnail) ?: video.thumbnail ?: "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg"
    return maxRes to fallback
}

/** Full-bleed hero artwork image with graceful fallback from maxresdefault to hq720/hqdefault. */
@Composable
fun CinematicArtwork(
    video: VideoItem,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val (primary, fallback) = remember(video.id, video.thumbnail) { heroArtworkUrls(video) }
    var useFallback by remember(video.id) { mutableStateOf(false) }
    var useRaw by remember(video.id) { mutableStateOf(false) }
    val url = when {
        !useFallback -> primary
        !useRaw -> fallback
        else -> video.thumbnail ?: "https://i.ytimg.com/vi/${video.id}/hqdefault.jpg"
    }
    AsyncImage(
        model = url,
        onError = {
            if (!useFallback) useFallback = true
            else if (!useRaw) useRaw = true
        },
        contentDescription = contentDescription,
        contentScale = ContentScale.Crop,
        modifier = modifier.background(CinematicColors.SurfacePrimary),
    )
}

/**
 * Cinematic 16:9 landscape video card designed for both TV horizontal shelves/grids and mobile carousels.
 * Highlights focus with smooth scale, crisp #FFFFFF border, soft elevation shadow, and z-index lift.
 */
@Composable
fun CinematicVideoCard(
    video: VideoItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    cardWidth: Dp? = null,
    tvStyle: Boolean = LocalWindowLayout.current.tv,
    focusRequester: FocusRequester? = null,
    onFocused: (() -> Unit)? = null,
    showChannelAvatar: Boolean = false,
) {
    val menu = LocalVideoMenu.current
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused && tvStyle && !reduced) 1.06f else 1f,
        animationSpec = if (reduced) snap() else spring(dampingRatio = 0.78f, stiffness = 480f),
        label = "cinematicCardScale",
    )
    val borderColor by animateColorAsState(
        targetValue = if (focused && tvStyle) CinematicColors.FocusWhite else Color.Transparent,
        animationSpec = if (reduced) snap() else tween(140),
        label = "cinematicCardBorder",
    )
    val shape = RoundedCornerShape(14.dp)
    val progress = ResumeStore.progress(video.id)

    Column(
        modifier = modifier
            .then(if (cardWidth != null) Modifier.width(cardWidth) else Modifier.fillMaxWidth())
            .zIndex(if (focused) 2f else 0f)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                shadowElevation = if (focused && tvStyle) 22.dp.toPx() else 0f
                ambientShadowColor = Color.Black
                spotShadowColor = Color.Black
            }
            .prefetchOnPress(video.id)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { state ->
                val now = state.isFocused
                if (now && !focused) {
                    StreamCache.prefetch(video.id)
                    onFocused?.invoke()
                }
                focused = now
            }
            .pressable(
                pressedScale = 0.96f,
                focusedScale = 1f, // handled above with elevation & zIndex
                focusTone = false,
                onLongClick = { menu(video) },
                onClick = onClick,
            )
            .testTag("cinematic_video_card_${video.id}"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(shape)
                .background(CinematicColors.SurfaceSecondary)
                .border(
                    width = if (focused && tvStyle) 2.5.dp else 0.dp,
                    color = borderColor,
                    shape = shape,
                ),
        ) {
            Thumbnail(video.thumbnail, Modifier.fillMaxSize(), radius = 14)
            Box(Modifier.fillMaxSize().background(CinematicColors.CardBottomScrim))
            QueuedBadge(video.id, Modifier.align(Alignment.TopStart).padding(8.dp), small = true)
            VideoCornerBadge(video, Modifier.align(Alignment.BottomEnd).padding(8.dp), small = true)
            if (progress != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .background(Color.White.copy(alpha = 0.24f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(progress.coerceIn(0.03f, 1f))
                            .height(3.5.dp)
                            .background(CinematicColors.AccentRed),
                    )
                }
            }
        }
        Spacer(Modifier.height(if (tvStyle) 10.dp else 8.dp))
        Row(verticalAlignment = Alignment.Top) {
            if (showChannelAvatar) {
                ChannelAvatar(video.avatar, video.channel, size = 34)
                Spacer(Modifier.width(10.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    text = video.title,
                    color = if (focused && tvStyle) CinematicColors.TextPrimary else MaterialTheme.colorScheme.onSurface,
                    fontSize = if (tvStyle) 15.sp else 14.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = if (tvStyle) 20.sp else 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                val meta = metaLine(video)
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        color = if (focused && tvStyle) CinematicColors.TextSecondary else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = if (tvStyle) 12.5.sp else 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Primary streaming CTA button (e.g., Play): high-contrast white or crimson pill/rounded button
 * with clear TV focus halo and 48.dp+ touch target.
 */
@Composable
fun CinematicPrimaryButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: Boolean = false,
    focusRequester: FocusRequester? = null,
    testTag: String? = null,
) {
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused && !reduced) 1.06f else 1f,
        if (reduced) snap() else spring(dampingRatio = 0.78f, stiffness = 500f),
        label = "primaryBtnScale",
    )
    val bg = when {
        accent -> CinematicColors.AccentRed
        else -> Color.White
    }
    val fg = if (accent) Color.White else CinematicColors.Background
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1f, focusTone = false, onClick = onClick)
            .clip(shape)
            .background(bg)
            .then(
                if (focused) Modifier.border(
                    width = 2.5.dp,
                    color = if (accent) Color.White else CinematicColors.AccentRed,
                    shape = shape,
                ) else Modifier,
            )
            .padding(horizontal = 22.dp, vertical = 12.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            color = fg,
            fontSize = 15.sp,
            fontWeight = FontWeight.ExtraBold,
            maxLines = 1,
        )
    }
}

/**
 * Secondary translucent glass CTA button (e.g., More Info, Add to Queue, Watch Later).
 */
@Composable
fun CinematicSecondaryButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    focusRequester: FocusRequester? = null,
    testTag: String? = null,
) {
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused && !reduced) 1.06f else 1f,
        if (reduced) snap() else spring(dampingRatio = 0.78f, stiffness = 500f),
        label = "secondaryBtnScale",
    )
    val bg by animateColorAsState(
        when {
            focused -> Color.White
            active -> CinematicColors.AccentRed.copy(alpha = 0.24f)
            else -> CinematicColors.CardElevated.copy(alpha = 0.88f)
        },
        if (reduced) snap() else tween(140),
        label = "secondaryBtnBg",
    )
    val fg = when {
        focused -> CinematicColors.Background
        active -> Color.White
        else -> Color.White
    }
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1f, focusTone = false, onClick = onClick)
            .clip(shape)
            .background(bg)
            .border(
                width = if (focused) 2.5.dp else 1.dp,
                color = when {
                    focused -> Color.White
                    active -> CinematicColors.AccentRed.copy(alpha = 0.7f)
                    else -> Color.White.copy(alpha = 0.14f)
                },
                shape = shape,
            )
            .padding(horizontal = 18.dp, vertical = 12.dp)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            text = text,
            color = fg,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

/**
 * Category / filter chip designed for both TV D-pad focus and mobile touch.
 */
@Composable
fun CinematicCategoryChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    testTag: String? = null,
) {
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused && !reduced) 1.06f else 1f,
        if (reduced) snap() else spring(dampingRatio = 0.8f, stiffness = 500f),
        label = "chipScale",
    )
    val bg by animateColorAsState(
        when {
            focused -> Color.White
            selected -> CinematicColors.AccentRed
            else -> CinematicColors.SurfaceSecondary
        },
        if (reduced) snap() else tween(140),
        label = "chipBg",
    )
    val fg = when {
        focused -> CinematicColors.Background
        selected -> Color.White
        else -> CinematicColors.TextSecondary
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = bg,
        border = if (focused) BorderStroke(2.dp, Color.White) else if (!selected) BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)) else null,
        modifier = modifier
            .heightIn(min = 42.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1f, focusTone = false, onClick = onClick)
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = 14.sp,
                fontWeight = if (selected || focused) FontWeight.ExtraBold else FontWeight.SemiBold,
                maxLines = 1,
            )
        }
    }
}

/**
 * Horizontal cinematic shelf of landscape video cards with generous focus clearance so cards never clip.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CinematicShelf(
    title: String,
    videos: List<VideoItem>,
    onVideoClick: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    cardWidth: Dp = 264.dp,
    horizontalPadding: Dp = 44.dp,
    tvStyle: Boolean = LocalWindowLayout.current.tv,
    firstItemFocus: FocusRequester? = null,
    sidebarFocus: FocusRequester? = null,
    onVideoFocused: ((VideoItem) -> Unit)? = null,
) {
    if (videos.isEmpty()) return
    val listState = rememberLazyListState()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = if (tvStyle) 22.sp else 19.sp,
                letterSpacing = (-0.4).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.width(12.dp))
                Text(
                    text = subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = horizontalPadding, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(if (tvStyle) 20.dp else 14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            itemsIndexed(videos, key = { _, v -> "${title}_${v.id}" }) { index, video ->
                val itemModifier = if (index == 0 && sidebarFocus != null) {
                    Modifier.focusProperties { left = sidebarFocus }
                } else {
                    Modifier
                }
                CinematicVideoCard(
                    video = video,
                    onClick = { onVideoClick(video) },
                    modifier = itemModifier,
                    cardWidth = cardWidth,
                    tvStyle = tvStyle,
                    focusRequester = if (index == 0) firstItemFocus else null,
                    onFocused = { onVideoFocused?.invoke(video) },
                )
            }
        }
    }
}

/** Subscribed / recommended channel avatar tile with TV focus ring. */
@Composable
fun CinematicChannelChip(
    channel: ChannelRef,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
) {
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused && !reduced) 1.07f else 1f,
        if (reduced) snap() else spring(dampingRatio = 0.8f, stiffness = 480f),
        label = "channelChipScale",
    )
    Column(
        modifier = modifier
            .width(92.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.95f, focusedScale = 1f, focusTone = false, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(66.dp)
                .clip(CircleShape)
                .border(
                    width = when {
                        focused -> 3.dp
                        selected -> 2.5.dp
                        else -> 1.dp
                    },
                    color = when {
                        focused -> Color.White
                        selected -> CinematicColors.AccentRed
                        else -> Color.White.copy(alpha = 0.14f)
                    },
                    shape = CircleShape,
                )
                .padding(3.dp),
            contentAlignment = Alignment.Center,
        ) {
            ChannelAvatar(channel.avatar, channel.name, size = 60)
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = channel.name,
            color = if (focused || selected) Color.White else CinematicColors.TextSecondary,
            fontSize = 12.5.sp,
            fontWeight = if (focused || selected) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Pulsing dark cinematic loading skeleton for hero banner. */
@Composable
fun CinematicHeroSkeleton(modifier: Modifier = Modifier) {
    val pulse = rememberSkeletonAlpha()
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(CinematicColors.SurfacePrimary),
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .background(CinematicColors.SurfaceSecondary.copy(alpha = pulse)),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 48.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(Modifier.width(110.dp).height(22.dp).clip(RoundedCornerShape(6.dp)).background(CinematicColors.CardElevated.copy(alpha = pulse)))
            Box(Modifier.width(420.dp).height(38.dp).clip(RoundedCornerShape(8.dp)).background(CinematicColors.CardElevated.copy(alpha = pulse)))
            Box(Modifier.width(280.dp).height(18.dp).clip(RoundedCornerShape(6.dp)).background(CinematicColors.CardElevated.copy(alpha = pulse)))
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.width(126.dp).height(48.dp).clip(RoundedCornerShape(10.dp)).background(CinematicColors.CardElevated.copy(alpha = pulse)))
                Box(Modifier.width(148.dp).height(48.dp).clip(RoundedCornerShape(10.dp)).background(CinematicColors.CardElevated.copy(alpha = pulse)))
            }
        }
    }
}

/** Pulsing dark cinematic loading skeleton shelf. */
@Composable
fun CinematicShelfSkeleton(
    cardWidth: Dp = 264.dp,
    horizontalPadding: Dp = 44.dp,
    count: Int = 5,
) {
    val pulse = rememberSkeletonAlpha()
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Box(
            Modifier
                .padding(horizontal = horizontalPadding)
                .width(190.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(CinematicColors.CardElevated.copy(alpha = pulse)),
        )
        Spacer(Modifier.height(14.dp))
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            repeat(count) {
                Column(Modifier.width(cardWidth)) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(14.dp))
                            .background(CinematicColors.SurfaceSecondary.copy(alpha = pulse)),
                    )
                    Spacer(Modifier.height(10.dp))
                    Box(Modifier.fillMaxWidth(0.85f).height(16.dp).clip(RoundedCornerShape(5.dp)).background(CinematicColors.CardElevated.copy(alpha = pulse)))
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth(0.55f).height(12.dp).clip(RoundedCornerShape(5.dp)).background(CinematicColors.SurfaceSecondary.copy(alpha = pulse)))
                }
            }
        }
    }
}

@Composable
private fun rememberSkeletonAlpha(): Float {
    val reduced = rememberReducedMotion()
    if (reduced) return 0.7f
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(tween(900), RepeatMode.Reverse),
        label = "skeletonPulse",
    )
    return alpha
}

/** Compact error strip with Retry action. */
@Composable
fun CinematicErrorBanner(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(CinematicColors.SurfaceSecondary)
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(14.dp))
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(Icons.Rounded.CloudOff, contentDescription = null, tint = CinematicColors.AccentRed, modifier = Modifier.size(24.dp))
        Text(
            text = message,
            color = CinematicColors.TextSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        CinematicSecondaryButton(
            text = stringResource(R.string.cinematic_retry),
            icon = Icons.Rounded.Refresh,
            onClick = onRetry,
        )
    }
}
