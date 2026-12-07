package com.decio.skipii

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SlowMotionVideo
import androidx.compose.material.icons.outlined.Subscriptions
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SlowMotionVideo
import androidx.compose.material.icons.rounded.Subscriptions
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * Primary navigation destinations for the Android TV cinematic experience.
 */
enum class TvDestination(
    @StringRes val labelRes: Int,
    val icon: ImageVector,
    val selectedIcon: ImageVector,
) {
    Home(R.string.cinematic_nav_home, Icons.Outlined.Home, Icons.Rounded.Home),
    Explore(R.string.cinematic_nav_explore, Icons.Outlined.Explore, Icons.Rounded.Explore),
    Search(R.string.cinematic_nav_search, Icons.Outlined.Search, Icons.Rounded.Search),
    Subscriptions(R.string.cinematic_nav_subscriptions, Icons.Outlined.Subscriptions, Icons.Rounded.Subscriptions),
    Shorts(R.string.cinematic_nav_shorts, Icons.Outlined.SlowMotionVideo, Icons.Rounded.SlowMotionVideo),
    Library(R.string.cinematic_nav_library, Icons.Outlined.VideoLibrary, Icons.Rounded.VideoLibrary),
    Settings(R.string.cinematic_nav_settings, Icons.Outlined.Settings, Icons.Rounded.Settings);

    companion object {
        fun visibleEntries(): List<TvDestination> =
            entries.filter { it != Shorts || ShortsSetting.enabled }
    }
}

/**
 * Coordinates focus between the collapsible TV navigation sidebar, active screen content,
 * and modal overlays (Video Details, Player, Channel, Playlist) so D-pad focus never gets lost.
 */
@Stable
class TvFocusCoordinator {
    val sidebarFocus = FocusRequester()
    val contentFocus = FocusRequester()
    var sidebarExpanded by mutableStateOf(false)
    var lastFocusedVideoId by mutableStateOf<String?>(null)

    fun moveToSidebar() {
        runCatching { sidebarFocus.requestFocus() }
    }

    fun moveToContent() {
        runCatching { contentFocus.requestFocus() }
    }
}
