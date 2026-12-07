package com.decio.skipii

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val TvSidebarCollapsedWidth = 76.dp
internal val TvSidebarExpandedWidth = 236.dp

/**
 * Collapsible left vertical navigation sidebar for Android TV.
 * Collapsed to crisp icons by default; smoothly expands to show labels when any sidebar item receives D-pad focus.
 * Pressing D-pad Right returns focus to the active screen content without trapping focus.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvSidebar(
    selected: TvDestination,
    destinations: List<TvDestination>,
    focusCoordinator: TvFocusCoordinator,
    onSelect: (TvDestination) -> Unit,
    onAccountClick: () -> Unit,
    onPairPhone: () -> Unit = {},
    pairedCount: Int = 0,
    modifier: Modifier = Modifier,
) {
    val reduced = rememberReducedMotion()
    var hasFocus by remember { mutableStateOf(false) }
    val expanded = hasFocus
    val railWidth by animateDpAsState(
        targetValue = if (expanded) TvSidebarExpandedWidth else TvSidebarCollapsedWidth,
        animationSpec = if (reduced) snap() else spring(dampingRatio = 0.84f, stiffness = 420f),
        label = "tvSidebarWidth",
    )
    val itemRequesters = remember(destinations) { destinations.associateWith { FocusRequester() } }

    Box(
        modifier = modifier
            .fillMaxHeight()
            .width(railWidth)
            .background(
                Brush.horizontalGradient(
                    0f to Color(0xFA08090D),
                    0.82f to Color(0xEB0E1017),
                    1f to if (expanded) Color(0xD608090D) else Color(0xB808090D),
                ),
            )
            .onFocusChanged { state ->
                hasFocus = state.hasFocus
                focusCoordinator.sidebarExpanded = state.hasFocus
            }
            .focusRequester(focusCoordinator.sidebarFocus)
            .focusProperties {
                enter = { itemRequesters[selected] ?: FocusRequester.Default }
                exit = { direction ->
                    if (direction == FocusDirection.Right) focusCoordinator.contentFocus
                    else FocusRequester.Default
                }
            }
            .focusGroup()
            .padding(vertical = 26.dp, horizontal = 12.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxHeight(),
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
            // Skipii cinematic brand header
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 40.dp, height = 30.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(CinematicColors.AccentRed),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FastForward,
                        contentDescription = stringResource(R.string.app_name),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(tween(160)),
                    exit = fadeOut(tween(90)),
                ) {
                    Text(
                        text = stringResource(R.string.app_name),
                        color = Color.White,
                        fontFamily = RoundedHeavy,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 22.sp,
                        letterSpacing = (-0.6).sp,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 12.dp),
                    )
                }
            }

            // Primary navigation destinations
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                destinations.forEach { dest ->
                    TvSidebarItem(
                        destination = dest,
                        selected = dest == selected,
                        expanded = expanded,
                        focusRequester = itemRequesters.getValue(dest),
                        contentFocus = focusCoordinator.contentFocus,
                        onClick = {
                            onSelect(dest)
                            focusCoordinator.moveToContent()
                        },
                    )
                }
            }

            // Phone remote pairing + Account / Guest badge at bottom of rail
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TvSidebarPairButton(
                    expanded = expanded,
                    pairedCount = pairedCount,
                    contentFocus = focusCoordinator.contentFocus,
                    onClick = onPairPhone,
                )
                TvSidebarAccountFooter(
                    expanded = expanded,
                    contentFocus = focusCoordinator.contentFocus,
                    onClick = onAccountClick,
                )
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvSidebarItem(
    destination: TvDestination,
    selected: Boolean,
    expanded: Boolean,
    focusRequester: FocusRequester,
    contentFocus: FocusRequester,
    onClick: () -> Unit,
) {
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        targetValue = when {
            focused -> Color.White
            selected -> CinematicColors.CardElevated
            else -> Color.Transparent
        },
        animationSpec = if (reduced) snap() else tween(130),
        label = "sidebarItemBg",
    )
    val contentColor by animateColorAsState(
        targetValue = when {
            focused -> CinematicColors.Background
            selected -> Color.White
            else -> CinematicColors.TextSecondary
        },
        animationSpec = if (reduced) snap() else tween(130),
        label = "sidebarItemFg",
    )
    val label = stringResource(destination.labelRes)
    val shape = RoundedCornerShape(12.dp)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .focusRequester(focusRequester)
            .focusProperties { right = contentFocus }
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.03f, focusTone = false, onClick = onClick)
            .clip(shape)
            .background(bg)
            .then(
                if (focused) Modifier.border(2.dp, Color.White, shape) else Modifier,
            )
            .padding(horizontal = 12.dp)
            .testTag("tv_nav_${destination.name.lowercase()}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Active accent bar when selected (and not currently inverted by focus)
        Box(
            modifier = Modifier
                .width(3.dp)
                .height(20.dp)
                .clip(CircleShape)
                .background(
                    when {
                        selected && !focused -> CinematicColors.AccentRed
                        selected && focused -> CinematicColors.AccentRed
                        else -> Color.Transparent
                    },
                ),
        )
        Spacer(Modifier.width(8.dp))
        Icon(
            imageVector = if (selected || focused) destination.selectedIcon else destination.icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(22.dp),
        )
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(80)),
        ) {
            Text(
                text = label,
                color = contentColor,
                fontSize = 15.sp,
                fontWeight = if (selected || focused) FontWeight.ExtraBold else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp),
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvSidebarAccountFooter(
    expanded: Boolean,
    contentFocus: FocusRequester,
    onClick: () -> Unit,
) {
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        if (focused) Color.White else CinematicColors.SurfaceSecondary.copy(alpha = 0.7f),
        if (reduced) snap() else tween(130),
        label = "sidebarAccountBg",
    )
    val fg = if (focused) CinematicColors.Background else Color.White
    val profile = Account.profile
    val name = when {
        profile != null -> profile.name.takeIf { it.isNotBlank() } ?: stringResource(R.string.cinematic_nav_settings)
        People.isGuest -> stringResource(R.string.cinematic_guest_mode)
        else -> stringResource(R.string.cinematic_signed_out)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .focusProperties { right = contentFocus }
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.03f, focusTone = false, onClick = onClick)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .padding(horizontal = 10.dp)
            .testTag("tv_nav_account"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (profile != null && !profile.avatar.isNullOrBlank()) {
            ChannelAvatar(profile.avatar, name, size = 28)
        } else {
            Icon(
                imageVector = Icons.Rounded.AccountCircle,
                contentDescription = name,
                tint = fg,
                modifier = Modifier.size(28.dp),
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(80)),
        ) {
            Text(
                text = name,
                color = fg,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvSidebarPairButton(
    expanded: Boolean,
    pairedCount: Int,
    contentFocus: FocusRequester,
    onClick: () -> Unit,
) {
    val reduced = rememberReducedMotion()
    var focused by remember { mutableStateOf(false) }
    val bg by animateColorAsState(
        if (focused) Color.White else CinematicColors.SurfaceSecondary.copy(alpha = 0.7f),
        if (reduced) snap() else tween(130),
        label = "sidebarPairBg",
    )
    val fg = if (focused) CinematicColors.Background else Color.White
    val label = stringResource(R.string.tv_cast_sidebar_label)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(48.dp)
            .focusProperties { right = contentFocus }
            .onFocusChanged { focused = it.isFocused }
            .pressable(pressedScale = 0.96f, focusedScale = 1.03f, focusTone = false, onClick = onClick)
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .padding(horizontal = 12.dp)
            .testTag("tv_nav_pair_phone"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (pairedCount > 0) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
            contentDescription = label,
            tint = if (pairedCount > 0 && !focused) CinematicColors.AccentRed else fg,
            modifier = Modifier.size(22.dp),
        )
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(80)),
        ) {
            Text(
                text = label,
                color = fg,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp),
            )
        }
    }
}
