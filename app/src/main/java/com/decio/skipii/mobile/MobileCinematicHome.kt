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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Touch-friendly cinematic Featured Hero Card for the Android Mobile Home screen.
 * Displays full-bleed artwork, gradient scrim, LIVE/FEATURED badge, bold title,
 * channel metadata, and thumb-friendly Play + Add to Queue buttons.
 */
@Composable
fun MobileHeroCard(
    video: VideoItem,
    onPlay: () -> Unit,
    onQueue: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val menu = LocalVideoMenu.current
    val isQueued = LocalQueueIndex.current.containsKey(video.id)
    val hasProgress = ResumeStore.progress(video.id) != null
    val shape = RoundedCornerShape(22.dp)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .aspectRatio(16f / 11f)
            .prefetchOnPress(video.id)
            .pressable(pressedScale = 0.98f, onLongClick = { menu(video) }, onClick = onPlay)
            .clip(shape)
            .background(CinematicColors.SurfacePrimary)
            .border(1.dp, Color.White.copy(alpha = 0.1f), shape)
            .testTag("mobile_hero_card"),
    ) {
        CinematicArtwork(
            video = video,
            contentDescription = video.title,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x2008090D),
                        0.42f to Color(0x6008090D),
                        0.75f to Color(0xD608090D),
                        1f to Color(0xFA08090D),
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(CinematicColors.AccentRed)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = stringResource(if (video.live) R.string.cinematic_live_badge else R.string.cinematic_featured),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Black,
                        letterSpacing = 0.8.sp,
                    )
                }
                if (!video.live && video.durationSec > 0) {
                    Text(
                        text = formatDuration(video.durationSec * 1000L),
                        color = CinematicColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }

            Text(
                text = video.title,
                color = Color.White,
                fontFamily = RoundedHeavy,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 20.sp,
                lineHeight = 24.sp,
                letterSpacing = (-0.4).sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val meta = metaLine(video)
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    color = CinematicColors.TextSecondary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(2.dp))

            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CinematicPrimaryButton(
                    text = stringResource(if (hasProgress) R.string.cinematic_resume else R.string.cinematic_play),
                    icon = Icons.Rounded.PlayArrow,
                    onClick = onPlay,
                    modifier = Modifier.weight(1f),
                    testTag = "mobile_hero_play",
                )
                CinematicSecondaryButton(
                    text = stringResource(if (isQueued) R.string.cinematic_in_queue else R.string.cinematic_add_to_queue),
                    icon = if (isQueued) Icons.Rounded.Check else Icons.AutoMirrored.Rounded.PlaylistAdd,
                    active = isQueued,
                    onClick = onQueue,
                    testTag = "mobile_hero_queue",
                )
            }
        }
    }
}

/**
 * Horizontal Explore category pills on Mobile Home for one-tap category discovery.
 */
@Composable
fun MobileExploreStrip(
    onPickCategory: (ExploreCategory) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        items(ExploreCategory.entries, key = { it.name }) { category ->
            CinematicCategoryChip(
                label = stringResource(category.labelRes),
                selected = false,
                onClick = { onPickCategory(category) },
                testTag = "mobile_home_cat_${category.name.lowercase()}",
            )
        }
    }
}

/**
 * Horizontal Continue Watching shelf for Mobile Home (only shown when real unfinished videos exist).
 */
@Composable
fun MobileContinueWatchingShelf(
    videos: List<VideoItem>,
    onOpen: (VideoItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (videos.isEmpty()) return
    CinematicShelf(
        title = stringResource(R.string.cinematic_shelf_continue),
        videos = videos,
        onVideoClick = onOpen,
        cardWidth = 216.dp,
        horizontalPadding = 14.dp,
        tvStyle = false,
        modifier = modifier.padding(top = 6.dp),
    )
}

/**
 * Compact dark cinematic Sign-In banner for signed-out mobile Home above real Trending videos.
 */
@Composable
fun MobileSignInBanner(
    onSignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(18.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 8.dp)
            .clip(shape)
            .background(c.surfaceContainer)
            .border(1.dp, Color.White.copy(alpha = 0.08f), shape)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.cinematic_sign_in_prompt_title),
                color = c.onSurface,
                fontWeight = FontWeight.Bold,
                fontSize = 14.5.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.ui_home_signed_out_body),
                color = c.onSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        CinematicPrimaryButton(
            text = stringResource(R.string.cinematic_signed_out),
            icon = Icons.Rounded.AccountCircle,
            accent = true,
            onClick = onSignIn,
            testTag = "mobile_home_signin",
        )
    }
}
