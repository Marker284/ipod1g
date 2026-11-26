package com.metrolist.android.ipod

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** One row of an iPod menu. [detail] is the right-aligned value used by Settings rows ("On", "Off"). */
class MenuItem(
    val label: String,
    val arrow: Boolean = true,
    val detail: (() -> String)? = null,
    val onSelect: () -> Unit = {},
)

sealed class IpodPage(
    val title: String,
)

class MenuPage(
    title: String,
    initialItems: List<MenuItem>? = null,
    val loader: (suspend () -> List<MenuItem>)? = null,
    /** Message shown when a loaded list turns out empty (the 1G simply showed an empty list). */
    val emptyText: String? = null,
) : IpodPage(title) {
    var items by mutableStateOf(initialItems ?: emptyList())
    var loading by mutableStateOf(initialItems == null && loader != null)
    var failed by mutableStateOf(false)
    var selected by mutableIntStateOf(0)
    var top by mutableIntStateOf(0)
}

class NowPlayingPage : IpodPage("Now Playing")

class TextPage(
    title: String,
    val lines: () -> List<String>,
) : IpodPage(title)

class ClockPage : IpodPage("Clock")

enum class NowPlayingMode { PROGRESS, VOLUME, SCRUB }

enum class WheelButton { MENU, PREV, NEXT, PLAY, SELECT }

/** How much of the phone's height the LCD takes; the wheel gets the rest. */
enum class ScreenSize(
    val label: String,
    val heightFraction: Float,
) {
    CLASSIC("Classic", 0.36f),
    LARGE("Large", 0.44f),
    XLARGE("X-Large", 0.52f),
    HUGE("Huge", 0.6f),
}
