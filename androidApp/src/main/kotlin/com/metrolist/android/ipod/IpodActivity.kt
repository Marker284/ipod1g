package com.metrolist.android.ipod

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.metrolist.android.BuildConfig
import com.metrolist.android.R
import com.metrolist.android.locale.AppLocale
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.viewmodels.LibraryViewModel
import com.metrolist.innertubex.extraction.TokenProvider
import com.metrolist.shared.cast.CastConnectionStatus
import com.metrolist.shared.db.MusicDatabase
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.state.applyContentRegion
import com.metrolist.shared.youtube.playback.AndroidTokenProvider
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import org.koin.android.ext.android.get
import org.koin.androidx.viewmodel.ext.android.viewModel

class IpodActivity : ComponentActivity() {
    private val libraryViewModel: LibraryViewModel by viewModel()
    private lateinit var clicker: IpodClicker
    private lateinit var lounge: LoungeCast
    private lateinit var controller: IpodController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }

        // MainActivity's UI normally does these; launching straight into the iPod would skip them,
        // leaving requests without the user's content region and the first track waiting on a cold PoToken.
        GlobalYouTube.applyContentRegion(
            contentCountry = Settings.shared.contentCountry,
            contentLanguage = Settings.shared.contentLanguage,
            systemLocale = AppLocale.systemLocale(this),
        )
        lifecycleScope.launch { (get<TokenProvider>() as? AndroidTokenProvider)?.prewarm() }

        val player = get<PlayerConnection>()
        player.ensureConnected()
        clicker = IpodClicker(this)
        lounge = LoungeCast(this)
        controller =
            IpodController(
                context = this,
                player = player,
                database = get<MusicDatabase>(),
                // Animatable needs a frame clock; AndroidUiDispatcher.Main carries Compose's.
                scope = lifecycleScope + AndroidUiDispatcher.Main,
                clicker = clicker,
                haptics = IpodHaptics(this),
                lounge = lounge,
                onLibraryRefresh = { libraryViewModel.refresh(force = true) },
            )
        libraryViewModel.setActive(true)
        libraryViewModel.refresh(force = false)

        applyDebugIntent(intent)
        val chicago = ResourcesCompat.getFont(this, R.font.ipod_chicago) ?: Typeface.DEFAULT_BOLD
        setContent { IpodDevice(controller, chicago) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        applyDebugIntent(intent)
    }

    /**
     * Debug builds only: `--ez demo true` shows the made-up library, `--es nav "1,0"` opens menu items by index,
     * `--ei hl N` highlights a row, `--es np volume|scrub|progress` opens Now Playing, `--ez light true` lights it.
     */
    private fun applyDebugIntent(intent: Intent?) {
        if (!BuildConfig.DEBUG || intent == null) return
        if (intent.hasExtra("demo")) controller.demo = intent.getBooleanExtra("demo", false)
        val nav = intent.getStringExtra("nav")
        val np = intent.getStringExtra("np")
        val light = intent.getBooleanExtra("light", false)
        val highlight = intent.getIntExtra("hl", -1).takeIf { it >= 0 }
        if (nav == null && np == null && !light) return
        lifecycleScope.launch(AndroidUiDispatcher.Main) {
            if (nav != null) controller.debugOpen(nav.split(',').mapNotNull { it.trim().toIntOrNull() }, highlight)
            np?.let { controller.debugNowPlaying(NowPlayingMode.valueOf(it.uppercase())) }
            if (light) controller.toggleBacklight()
        }
    }

    override fun onDestroy() {
        clicker.release()
        lounge.disconnect()
        lounge.release()
        super.onDestroy()
    }
}

private val CaseWhite = Color(0xFFFDFDFC)
private val CaseShade = Color(0xFFE4E4E1)

@Composable
private fun IpodDevice(
    controller: IpodController,
    chicago: Typeface,
) {
    Box(
        Modifier
            .fillMaxSize()
            // The phone itself is the case: white acrylic edge to edge, no frame around it.
            .background(
                Brush.linearGradient(
                    listOf(CaseShade, CaseWhite),
                    start = Offset(0f, Float.POSITIVE_INFINITY),
                    end = Offset(Float.POSITIVE_INFINITY, 0f),
                ),
            ),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 28.dp)) {
            val lcdWidth = minOf(maxWidth, maxHeight * controller.screenSize.heightFraction * IpodLcd.W / IpodLcd.H)
            Column(
                Modifier.fillMaxSize(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.weight(0.25f))
                Lcd(controller, chicago, Modifier.width(lcdWidth))
                // The wheel takes whatever room the chosen screen size leaves.
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    val wheel = minOf(maxWidth * 0.9f, maxHeight * 0.92f)
                    ClickWheel(controller, Modifier.size(wheel))
                }
            }
        }
    }
}

@Composable
private fun Lcd(
    controller: IpodController,
    chicago: Typeface,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val lcd = remember { IpodLcd(chicago) }
    val player = controller.player

    val song by player.currentSong.collectAsState()
    val isPlaying by player.isPlaying.collectAsState()
    val duration by player.duration.collectAsState()
    val queue by player.queueSongs.collectAsState()
    val index by player.currentMediaItemIndex.collectAsState()
    val queueLoading by player.isQueueLoading.collectAsState()
    val shuffle by player.shuffleModeEnabled.collectAsState()
    val repeat by player.repeatMode.collectAsState()
    val reportedPosition by player.currentPosition.collectAsState()
    val loungeState by controller.lounge.state.collectAsState()
    val castState by player.castState.collectAsState()
    val remote = loungeState.connected || loungeState.connecting
    // Until the receiver reports a track, show the one we asked it to play.
    val reportedIndex = controller.loungeSongs.indexOfFirst { it.id == loungeState.videoId }
    val remoteIndex = if (remote) (if (reportedIndex >= 0) reportedIndex else controller.loungeIndex) else -1
    val remoteSong = if (remote) controller.loungeSongs.getOrNull(remoteIndex) else null
    val deviceName = controller.lounge.device?.name.orEmpty()
    val remoteStatus =
        when {
            loungeState.connecting -> "Connecting to $deviceName"
            loungeState.failed -> "Can't play on $deviceName"
            loungeState.buffering || loungeState.videoId == null -> "Loading on $deviceName"
            else -> "On $deviceName"
        }

    var battery by remember { mutableStateOf(1f to false) }
    DisposableEffect(Unit) {
        val receiver =
            object : BroadcastReceiver() {
                override fun onReceive(
                    c: Context,
                    i: Intent,
                ) {
                    val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, 100)
                    val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                    battery = level.toFloat() / scale to
                        (status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL)
                }
            }
        context.registerReceiver(receiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        onDispose { context.unregisterReceiver(receiver) }
    }

    // Redraw only while something on screen moves: idle menus draw no frames at all.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var position by remember { mutableLongStateOf(0L) }
    val page = controller.current
    val spinning =
        (page as? MenuPage)?.loading == true ||
            (page is NowPlayingPage && (queueLoading && duration <= 0 || loungeState.connecting || loungeState.buffering))
    fun readPosition() =
        if (controller.lounge.state.value.connected) controller.lounge.currentPositionMs() else player.currentPositionMs()
    val nowPlayingLive = page is NowPlayingPage && (isPlaying || loungeState.playing)
    val interval =
        when {
            spinning -> 110L
            nowPlayingLive -> SECOND_ALIGNED
            page is ClockPage -> 1000L
            loungeState.connecting || castState.status == CastConnectionStatus.CONNECTING -> 500L
            battery.second -> 600L
            else -> 0L
        }
    // Restarts on play/pause, track change and seeks so the readout never waits for the next tick.
    LaunchedEffect(interval, page, isPlaying, song?.id, loungeState.videoId, reportedPosition / 1000) {
        now = System.currentTimeMillis()
        position = readPosition()
        if (interval == 0L) return@LaunchedEffect
        while (true) {
            val wait =
                if (interval == SECOND_ALIGNED) {
                    // Wake just after the playback position crosses into the next second.
                    (1000 - position % 1000 + 15).coerceIn(50, 1000)
                } else {
                    interval - System.currentTimeMillis() % interval
                }
            delay(wait)
            now = System.currentTimeMillis()
            position = readPosition()
        }
    }

    Box(
        modifier
            .shadow(6.dp, RoundedCornerShape(10.dp))
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF2E2E2E))
            .padding(8.dp)
            .clip(RoundedCornerShape(4.dp)),
    ) {
        Canvas(Modifier.fillMaxWidth().aspectRatio(IpodLcd.W / IpodLcd.H)) {
            val previous = controller.previousPage
            val items = if (page is MenuPage) controller.visibleItems(page) else emptyList()
            val prevItems = if (previous is MenuPage) controller.visibleItems(previous) else emptyList()
            drawIntoCanvas { canvas ->
                lcd.render(
                    canvas.nativeCanvas,
                    size.width,
                    LcdFrame(
                        page = page,
                        previous = previous,
                        slide = controller.slide.value,
                        items = items,
                        previousItems = prevItems,
                        backlit = controller.backlight.value,
                        isPlaying = if (remote) loungeState.playing else isPlaying,
                        hasSong = if (remote) remoteSong != null else song != null,
                        battery = battery.first,
                        charging = battery.second,
                        songTitle = (if (remote) remoteSong else song)?.title.orEmpty(),
                        songArtist = (if (remote) remoteSong else song)?.artists?.joinToString { it.name }.orEmpty(),
                        songAlbum = if (remote) remoteStatus else song?.album?.name.orEmpty(),
                        queueIndex = (if (remote) remoteIndex else index).coerceAtLeast(0),
                        queueSize = if (remote) controller.loungeSongs.size else queue.size,
                        shuffle = shuffle,
                        repeat = repeat,
                        positionMs = position,
                        durationMs = if (remote) loungeState.durationMs else duration.takeIf { it > 0 } ?: ((song?.duration ?: 0L) * 1000),
                        mode = controller.nowPlayingMode,
                        volumeShift = controller.volumeShift.value,
                        scrubMs = controller.scrubPosition,
                        volume = controller.volumeLevel,
                        volumeMax = controller.volumeMax,
                        loadingQueue = if (remote) loungeState.connecting || loungeState.buffering else queueLoading,
                        castIcon =
                            when {
                                loungeState.connected || castState.isConnected -> 2
                                loungeState.connecting || castState.status == CastConnectionStatus.CONNECTING -> 1
                                else -> 0
                            },
                        now = now,
                    ),
                )
            }
        }
    }
}

/** Marker for the Now Playing ticker that follows playback-second boundaries instead of the wall clock. */
private const val SECOND_ALIGNED = -1L
