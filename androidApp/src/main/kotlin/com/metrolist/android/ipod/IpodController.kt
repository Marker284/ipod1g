package com.metrolist.android.ipod

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.metrolist.android.MainActivity
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.shared.cast.CastConnectionStatus
import com.metrolist.shared.cast.CastDevice
import com.metrolist.shared.cast.CastState
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The whole iPod state machine: a stack of pages driven by the click wheel, the way firmware 1.x behaved.
 */
class IpodController(
    private val context: Context,
    val player: PlayerConnection,
    private val database: MusicDatabase,
    private val scope: CoroutineScope,
    private val clicker: IpodClicker,
    private val haptics: IpodHaptics,
    val lounge: LoungeCast,
    private val onLibraryRefresh: () -> Unit,
) {
    private val prefs = context.getSharedPreferences("ipod1g", Context.MODE_PRIVATE)
    private val audio = context.getSystemService(AudioManager::class.java)

    val stack = mutableStateListOf<IpodPage>()

    /** Horizontal slide between pages: 0 = settled; >0 = moving forward; <0 = moving back. */
    val slide = Animatable(0f)
    var previousPage by mutableStateOf<IpodPage?>(null)
        private set

    var nowPlayingMode by mutableStateOf(NowPlayingMode.PROGRESS)
        private set
    var scrubPosition by mutableLongStateOf(0L)
        private set
    private var modeJob: Job? = null

    /** 0 shows the progress bar, 1 the volume bar; Now Playing slides between them. */
    val volumeShift = Animatable(0f)
    val backlight = Animatable(0f)

    var volumeLevel by mutableIntStateOf(0)
        private set
    val volumeMax: Int = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)

    private var backlightOn = false
        set(value) {
            field = value
            scope.launch { backlight.animateTo(if (value) 1f else 0f, tween(if (value) 60 else 400)) }
        }
    private var backlightJob: Job? = null

    var clickerEnabled by mutableStateOf(prefs.getBoolean("clicker", true))
        private set
    var hapticLevel by mutableStateOf(
        IpodHaptics.Level.entries.firstOrNull { it.name == prefs.getString("haptics", null) } ?: IpodHaptics.Level.MEDIUM,
    )
        private set
    var screenSize by mutableStateOf(
        ScreenSize.entries.firstOrNull { it.name == prefs.getString("screen_size", null) } ?: ScreenSize.CLASSIC,
    )
        private set
    var backlightTimer by mutableIntStateOf(prefs.getInt("backlight", DEFAULT_BACKLIGHT))
        private set

    val current: IpodPage get() = stack.last()

    /** Debug-only README mode: menus show [IpodDemo] instead of the user's library. */
    var demo = false

    init {
        haptics.level = hapticLevel
        stack += mainMenu()
    }

    // region menus

    // Firmware 1.x layout, as shown in Apple's 2002 iPod User's Guide.
    private fun mainMenu(): MenuPage =
        MenuPage(
            "iPod",
            listOf(
                MenuItem("Playlists") { push(playlistsMenu()) },
                MenuItem("Browse") { push(browseMenu()) },
                MenuItem("Extras") { push(extrasMenu()) },
                MenuItem("Cast") { push(castMenu()) },
                MenuItem("Settings") { push(settingsMenu()) },
                MenuItem("About") { push(aboutPage()) },
            ),
        )

    // Genres and Composers are left out: YouTube Music has no such metadata to browse by.
    private fun browseMenu() =
        MenuPage(
            "Browse",
            listOf(
                MenuItem("Artists") { push(artistsMenu()) },
                MenuItem("Albums") { push(albumsMenu()) },
                MenuItem("Songs") {
                    push(songsMenu("Songs") { if (demo) IpodDemo.songs else database.dao().songsByNameAsc().first().map { it.toSongItem() } })
                },
            ),
        )

    private fun albumsMenu() =
        MenuPage("Albums", loader = {
            if (demo) {
                return@MenuPage IpodDemo.songs.mapNotNull { it.album?.name }.distinct().sorted().map { MenuItem(it) }
            }
            val dao = database.dao()
            dao.albumsByNameAsc().first().map { album ->
                MenuItem(album.album.title) {
                    push(songsMenu(album.album.title) {
                        dao.albumSongs(album.album.id).first().map { it.toSongItem() }
                            .ifEmpty { GlobalYouTubeRepository.instance.getAlbum(album.album.id)?.songs.orEmpty() }
                    })
                }
            }
        })

    /** Songs last sent to a YouTube (Lounge) receiver, to show titles for what it reports playing. */
    var loungeSongs by mutableStateOf<List<SongItem>>(emptyList())
        private set

    /** Index of the song last asked of the receiver, shown until it reports what it is playing. */
    var loungeIndex by mutableIntStateOf(0)
        private set
    private val dialDevices = MutableStateFlow<List<DialDevice>>(emptyList())
    val casting: Boolean get() = lounge.state.value.connected || lounge.state.value.connecting

    private var castPage: MenuPage? = null
    private var castSearchJob: Job? = null

    private fun castMenu(): MenuPage {
        val page = MenuPage("Cast", listOf())
        castPage = page
        player.startCastDiscovery()
        castSearchJob?.cancel()
        castSearchJob =
            scope.launch {
                val searching = MutableStateFlow(true)
                launch {
                    delay(CAST_SEARCH_MS)
                    searching.value = false
                }
                launch { dialDevices.value = lounge.discover() }
                combine(player.castDevices, player.castState, dialDevices, lounge.state, searching) { devices, state, dial, ls, busy ->
                    castItems(devices, state, dial, ls) + if (busy) listOf(MenuItem("Searching...", arrow = false)) else emptyList()
                }.collect { items ->
                    page.items = items
                    page.selected = page.selected.coerceIn(0, items.lastIndex.coerceAtLeast(0))
                }
            }
        return page
    }

    private fun castItems(
        devices: List<CastDevice>,
        state: CastState,
        dial: List<DialDevice>,
        ls: LoungeState,
    ): List<MenuItem> {
        val active = state.device?.id.takeIf { state.status != CastConnectionStatus.DISCONNECTED }
        val loungeActive = lounge.device?.uuid.takeIf { ls.connected || ls.connecting }
        val local =
            MenuItem("This iPod", arrow = false, detail = { if (active == null && loungeActive == null) "\u2713" else "" }) {
                if (loungeActive != null) lounge.disconnect()
                if (active != null) player.disconnectCast()
            }
        val youtube =
            dial.sortedBy { it.name.lowercase() }.map { device ->
                MenuItem(device.name, arrow = false, detail = {
                    when {
                        device.uuid != loungeActive -> ""
                        ls.connecting -> "..."
                        else -> "\u2713"
                    }
                }) { if (device.uuid != loungeActive) castToYouTube(device) }
            }
        val cast =
            devices.sortedBy { it.name.lowercase() }.map { device ->
                MenuItem(device.name, arrow = false, detail = {
                    when {
                        device.id != active -> ""
                        state.status == CastConnectionStatus.CONNECTING -> "..."
                        else -> "\u2713"
                    }
                }) {
                    if (device.id != active) {
                        if (casting) lounge.disconnect()
                        player.castTo(device)
                    }
                }
            }
        return listOf(local) + youtube + cast
    }

    /** Hands the current queue to a YouTube receiver and pauses the phone. */
    private fun castToYouTube(device: DialDevice) {
        val queue = player.queueSongs.value
        if (queue.isEmpty()) {
            push(TextPage("Cast") { listOf("", "Play a song first,", "then choose", device.name) })
            return
        }
        if (player.castState.value.isConnected) player.disconnectCast()
        val index = player.currentMediaItemIndex.value.coerceIn(0, queue.lastIndex)
        val position = player.currentPositionMs()
        if (player.isPlaying.value) player.togglePlayPause()
        loungeSongs = queue
        loungeIndex = index
        lounge.connect(device, queue.map { it.id }, index, position)
    }

    private fun extrasMenu() =
        MenuPage(
            "Extras",
            listOf(
                MenuItem("Clock") { push(ClockPage()) },
            ),
        )

    /** "Now Playing" is appended to the main menu only while something is loaded, like on the real thing. */
    fun mainMenuItems(page: MenuPage, hasSong: Boolean): List<MenuItem> {
        val base = page.items.filterNot { it.label == NOW_PLAYING }
        return if (hasSong) base + MenuItem(NOW_PLAYING) { push(NowPlayingPage()) } else base
    }

    private fun playlistsMenu() =
        MenuPage("Playlists", loader = {
            if (demo) {
                return@MenuPage IpodDemo.playlists.map { (name, list) -> MenuItem(name) { push(songsMenu(name) { list }) } }
            }
            val dao = database.dao()
            val playlists = dao.playlistsByNameAsc().first()
            buildList {
                add(MenuItem("Liked Music") {
                    push(songsMenu("Liked Music") { likedSongs() })
                })
                playlists.forEach { p ->
                    add(MenuItem(p.playlist.name) {
                        push(songsMenu(p.playlist.name) { playlistSongs(p.playlist.id, p.playlist.browseId) })
                    })
                }
            }
        })

    /** Metrolist keeps likes in SongLikeState (synced from the account's LM playlist), not in the song table. */
    private suspend fun likedSongs(): List<SongItem> {
        if (SongLikeState.likedSongsFlow.value.isEmpty()) SongLikeState.refreshLikesFromRemote(force = true)
        return SongLikeState.likedSongsFlow.value
    }

    private suspend fun playlistSongs(id: String, browseId: String?): List<SongItem> {
        val local = database.dao().playlistSongs(id).first().map { it.toSongItem() }
        if (local.isNotEmpty() || browseId == null) return local
        val repo = GlobalYouTubeRepository.instance
        return repo.completePlaylistPage(repo.getPlaylistPlaybackPage(browseId), applyContentFilters = true).songs
    }

    private fun artistsMenu() =
        MenuPage("Artists", loader = {
            if (demo) {
                return@MenuPage IpodDemo.artists.map { name ->
                    MenuItem(name) { push(songsMenu(name) { IpodDemo.songs.filter { it.artists[0].name == name } }) }
                }
            }
            val dao = database.dao()
            dao.artistsByNameAsc().first().map { a ->
                MenuItem(a.artist.name) { push(artistMenu(a.artist.id, a.artist.name)) }
            }
        })

    private fun artistMenu(id: String, name: String) =
        MenuPage(name, loader = {
            val dao = database.dao()
            val albums = dao.albumsByNameAsc().first().filter { album -> album.artists.any { it.id == id } }
            buildList {
                add(MenuItem("All Songs") {
                    push(songsMenu(name) {
                        dao.artistSongsByNameAsc(id).first().map { it.toSongItem() }
                            .ifEmpty { GlobalYouTubeRepository.instance.getArtistSongs(id) }
                    })
                })
                albums.forEach { album ->
                    add(MenuItem(album.album.title) {
                        push(songsMenu(album.album.title) {
                            dao.albumSongs(album.album.id).first().map { it.toSongItem() }
                                .ifEmpty { GlobalYouTubeRepository.instance.getAlbum(album.album.id)?.songs.orEmpty() }
                        })
                    })
                }
            }
        })

    private fun songsMenu(title: String, load: suspend () -> List<SongItem>): MenuPage =
        MenuPage(title, loader = {
            val songs = load()
            songs.mapIndexed { index, song ->
                MenuItem(song.title, arrow = false) {
                    if (lounge.state.value.connected) {
                        loungeSongs = songs
                        loungeIndex = index
                        lounge.playQueue(songs.map { it.id }, index)
                    } else {
                        player.playQueue(songs, startIndex = index, queueTitle = title, finite = true)
                    }
                    push(NowPlayingPage())
                }
            }
        })

    private fun settingsMenu(): MenuPage =
        MenuPage(
            "Settings",
            listOf(
                MenuItem("Shuffle", arrow = false, detail = { if (player.shuffleModeEnabled.value) "Songs" else "Off" }) {
                    player.toggleShuffle()
                },
                MenuItem("Repeat", arrow = false, detail = {
                    when (player.repeatMode.value) {
                        1 -> "One"
                        2 -> "All"
                        else -> "Off"
                    }
                }) { player.setRepeatMode(nextRepeat(player.repeatMode.value)) },
                MenuItem("Backlight Timer") { push(backlightMenu()) },
                MenuItem("Clicker", arrow = false, detail = { if (clickerEnabled) "On" else "Off" }) {
                    clickerEnabled = !clickerEnabled
                    prefs.edit { putBoolean("clicker", clickerEnabled) }
                },
                MenuItem("Screen Size", arrow = false, detail = { screenSize.label }) {
                    val sizes = ScreenSize.entries
                    screenSize = sizes[(screenSize.ordinal + 1) % sizes.size]
                    prefs.edit { putString("screen_size", screenSize.name) }
                },
                MenuItem("Haptics", arrow = false, detail = { hapticLevel.label }) {
                    val levels = IpodHaptics.Level.entries
                    hapticLevel = levels[(hapticLevel.ordinal + 1) % levels.size]
                    haptics.level = hapticLevel
                    prefs.edit { putString("haptics", hapticLevel.name) }
                    haptics.press()
                },
                MenuItem("Sync Library", arrow = false) {
                    onLibraryRefresh()
                    push(TextPage("Sync") { listOf("Syncing with", "YouTube Music...", "", "Press menu") })
                },
                MenuItem("YouTube Account") {
                    context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                },
                MenuItem("Reset All Settings") { push(resetMenu()) },
            ),
        )

    private fun backlightMenu(): MenuPage {
        val options = listOf(0, 1, 2, 3, 5, -1)
        val page =
            MenuPage(
                "Backlight Timer",
                options.map { seconds ->
                    MenuItem(backlightLabel(seconds), arrow = false, detail = { if (backlightTimer == seconds) "✓" else "" }) {
                        backlightTimer = seconds
                        prefs.edit { putInt("backlight", seconds) }
                        pokeBacklight()
                        pop()
                    }
                },
            )
        page.selected = options.indexOf(backlightTimer).coerceAtLeast(0)
        return page
    }

    private fun resetMenu() =
        MenuPage(
            "Reset All",
            listOf(
                MenuItem("Cancel", arrow = false) { pop() },
                MenuItem("Reset", arrow = false) {
                    clickerEnabled = true
                    backlightTimer = DEFAULT_BACKLIGHT
                    hapticLevel = IpodHaptics.Level.MEDIUM
                    haptics.level = hapticLevel
                    screenSize = ScreenSize.CLASSIC
                    prefs.edit { clear() }
                    if (player.shuffleModeEnabled.value) player.toggleShuffle()
                    player.setRepeatMode(0)
                    while (stack.size > 1) stack.removeAt(stack.lastIndex)
                    previousPage = null
                },
            ),
        )

    private fun nextRepeat(mode: Int) =
        when (mode) {
            0 -> 1
            1 -> 2
            else -> 0
        }

    private fun backlightLabel(seconds: Int) =
        when (seconds) {
            0 -> "Off"
            -1 -> "Always On"
            1 -> "1 second"
            else -> "$seconds seconds"
        }

    private fun aboutPage() =
        TextPage("About") {
            listOf(
                "iPod",
                "Songs: ${aboutSongCount ?: "..."}",
                "Capacity: ∞",
                "Source: YouTube",
                "Version: 1.0",
            )
        }

    private var aboutSongCount by mutableStateOf<Int?>(null)

    // endregion

    // region navigation

    fun push(page: IpodPage) {
        previousPage = current
        stack += page
        if (page is MenuPage) load(page)
        if (page is TextPage && page.title == "About") {
            scope.launch { aboutSongCount = if (demo) IpodDemo.songs.size else database.dao().songsByNameAsc().first().size }
        }
        if (page is NowPlayingPage) setMode(NowPlayingMode.PROGRESS)
        animateSlide(1f)
    }

    private fun pop() {
        if (stack.size <= 1) return
        previousPage = stack.removeAt(stack.lastIndex)
        if (previousPage === castPage) {
            castSearchJob?.cancel()
            castPage = null
            player.stopCastDiscovery()
        }
        animateSlide(-1f)
    }

    private fun animateSlide(from: Float) {
        scope.launch {
            slide.snapTo(from)
            slide.animateTo(0f, tween(180, easing = LinearEasing))
        }
    }

    private fun load(page: MenuPage) {
        val loader = page.loader ?: return
        page.loading = true
        page.failed = false
        scope.launch {
            try {
                page.items = withContext(Dispatchers.IO) { loader() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                page.failed = true
            }
            page.loading = false
        }
    }

    // endregion

    // region debug navigation (README screenshots)

    /** Opens main-menu items by index, waiting for each list to load, then highlights [highlight]. */
    suspend fun debugOpen(
        path: List<Int>,
        highlight: Int?,
    ) {
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        previousPage = null
        for (index in path) {
            val page = current as? MenuPage ?: return
            while (page.loading) delay(50)
            page.selected = index
            visibleItems(page).getOrNull(index)?.onSelect?.invoke()
        }
        val page = current as? MenuPage
        if (page != null && highlight != null) {
            while (page.loading) delay(50)
            page.selected = highlight
            if (highlight >= VISIBLE_ROWS) page.top = highlight - VISIBLE_ROWS + 1
        }
        slide.snapTo(0f)
    }

    fun debugNowPlaying(mode: NowPlayingMode) {
        if (current !is NowPlayingPage) push(NowPlayingPage())
        if (mode == NowPlayingMode.SCRUB) scrubPosition = player.currentPositionMs()
        if (mode == NowPlayingMode.VOLUME) volumeLevel = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        setMode(mode)
        modeJob?.cancel()
    }

    // endregion

    // region input

    fun onWheel(ticks: Int) {
        pokeBacklight()
        when (val page = current) {
            is MenuPage -> {
                val items = visibleItems(page)
                if (items.isEmpty()) return
                val target = (page.selected + ticks).coerceIn(0, items.lastIndex)
                if (target != page.selected) {
                    page.selected = target
                    if (target < page.top) page.top = target
                    if (target >= page.top + VISIBLE_ROWS) page.top = target - VISIBLE_ROWS + 1
                    click()
                }
            }
            is NowPlayingPage -> {
                val ls = lounge.state.value
                if (nowPlayingMode == NowPlayingMode.SCRUB) {
                    val duration = (if (ls.connected) ls.durationMs else player.duration.value).coerceAtLeast(0)
                    scrubPosition = (scrubPosition + ticks * SCRUB_STEP_MS).coerceIn(0, duration)
                    if (ls.connected) lounge.seekTo(scrubPosition) else player.seekTo(scrubPosition)
                    setMode(NowPlayingMode.SCRUB)
                } else if (ls.connected) {
                    val target = (ls.volume + ticks * 5).coerceIn(0, 100)
                    lounge.setVolume(target)
                    volumeLevel = Math.round(target / 100f * volumeMax)
                    setMode(NowPlayingMode.VOLUME)
                } else if (player.castState.value.isConnected) {
                    // While casting the wheel drives the receiver's volume, in 5% steps.
                    val target = (player.castState.value.volume + ticks * 0.05f).coerceIn(0f, 1f)
                    player.setVolume(target)
                    volumeLevel = Math.round(target * volumeMax)
                    setMode(NowPlayingMode.VOLUME)
                } else {
                    val v = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                    val target = (v + ticks).coerceIn(0, volumeMax)
                    if (target != v) audio.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
                    volumeLevel = target
                    setMode(NowPlayingMode.VOLUME)
                }
                click()
            }
            else -> Unit
        }
    }

    fun onButton(button: WheelButton) {
        pokeBacklight()
        click(press = true)
        when (button) {
            WheelButton.MENU -> pop()
            WheelButton.PLAY ->
                when {
                    lounge.state.value.connected -> if (lounge.state.value.playing) lounge.pause() else lounge.play()
                    player.currentSong.value != null -> player.togglePlayPause()
                }
            WheelButton.NEXT -> if (lounge.state.value.connected) lounge.next() else player.skipToNext()
            WheelButton.PREV ->
                when {
                    lounge.state.value.connected ->
                        if (lounge.currentPositionMs() > 3_000) lounge.seekTo(0) else lounge.previous()
                    player.currentPositionMs() > 3_000 -> player.seekTo(0)
                    else -> player.skipToPrevious()
                }
            WheelButton.SELECT -> select()
        }
    }

    /** Holding |<< or >>| scans through the song, as on the original. */
    fun onScan(forward: Boolean) {
        pokeBacklight()
        if (lounge.state.value.connected) {
            val target = (lounge.currentPositionMs() + if (forward) SCAN_STEP_MS else -SCAN_STEP_MS).coerceAtLeast(0)
            lounge.seekTo(target)
            return
        }
        val pos = player.currentPositionMs()
        val duration = player.duration.value
        val target = (pos + if (forward) SCAN_STEP_MS else -SCAN_STEP_MS).coerceIn(0, duration.coerceAtLeast(0))
        player.seekTo(target)
    }

    private fun select() {
        when (val page = current) {
            is MenuPage -> visibleItems(page).getOrNull(page.selected)?.onSelect?.invoke()
            is NowPlayingPage -> {
                if (nowPlayingMode == NowPlayingMode.SCRUB) {
                    setMode(NowPlayingMode.PROGRESS)
                } else {
                    scrubPosition = if (lounge.state.value.connected) lounge.currentPositionMs() else player.currentPositionMs()
                    setMode(NowPlayingMode.SCRUB)
                }
            }
            else -> Unit
        }
    }

    fun visibleItems(page: MenuPage): List<MenuItem> =
        if (stack.firstOrNull() === page) mainMenuItems(page, player.currentSong.value != null || lounge.state.value.connected) else page.items

    private fun setMode(mode: NowPlayingMode) {
        if (mode != nowPlayingMode) {
            val target = if (mode == NowPlayingMode.VOLUME) 1f else 0f
            scope.launch { volumeShift.animateTo(target, tween(300)) }
        }
        nowPlayingMode = mode
        modeJob?.cancel()
        if (mode != NowPlayingMode.PROGRESS) {
            modeJob =
                scope.launch {
                    delay(MODE_TIMEOUT_MS)
                    nowPlayingMode = NowPlayingMode.PROGRESS
                    volumeShift.animateTo(0f, tween(300))
                }
        }
    }

    private fun click(press: Boolean = false) {
        if (clickerEnabled) clicker.click()
        if (press) haptics.press() else haptics.tick()
    }

    // endregion

    // region backlight

    fun toggleBacklight() {
        if (backlightOn) {
            backlightJob?.cancel()
            backlightOn = false
        } else {
            lightUp(force = true)
        }
    }

    fun pokeBacklight() {
        if (backlightTimer != 0) lightUp(force = false)
    }

    private fun lightUp(force: Boolean) {
        backlightOn = true
        backlightJob?.cancel()
        val seconds = if (force && backlightTimer == 0) 5 else backlightTimer
        if (seconds > 0) {
            backlightJob =
                scope.launch {
                    delay(seconds * 1000L)
                    backlightOn = false
                }
        }
    }

    // endregion

    companion object {
        const val VISIBLE_ROWS = 6
        private const val DEFAULT_BACKLIGHT = 5
        private const val CAST_SEARCH_MS = 8_000L
        const val NOW_PLAYING = "Now Playing"
        private const val SCRUB_STEP_MS = 5_000L
        private const val SCAN_STEP_MS = 4_000L
        private const val MODE_TIMEOUT_MS = 2_500L
    }
}
