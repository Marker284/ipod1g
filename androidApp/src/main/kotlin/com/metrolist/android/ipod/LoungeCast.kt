package com.metrolist.android.ipod

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import android.util.Log
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.net.URI
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** A YouTube receiver found over DIAL (TVs, and the station running ytm-alice's cast receiver). */
data class DialDevice(
    val name: String,
    val appUrl: String,
    val uuid: String,
)

data class LoungeState(
    val connected: Boolean = false,
    val connecting: Boolean = false,
    val videoId: String? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playing: Boolean = false,
    /** Receiver is fetching the track (YouTube state 3). */
    val buffering: Boolean = false,
    /** Receiver reported it could not play the track. */
    val failed: Boolean = false,
    val volume: Int = 50,
    val error: String? = null,
)

/**
 * Sender side of the YouTube Lounge protocol, the one the official YouTube Music app uses for
 * "cast to TV": DIAL discovery, pairing through the receiver, then a /bc/bind session as a remote.
 */
class LoungeCast(
    private val context: Context,
) {
    private val http =
        OkHttpClient
            .Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(LoungeState())
    val state: StateFlow<LoungeState> = _state.asStateFlow()

    var device: DialDevice? = null
        private set

    private val remoteId = UUID.randomUUID().toString()
    private var loungeToken = ""
    private var sid = ""
    private var gsid = ""
    private var rid = 1
    private var aid = 0
    private var ofs = 0
    private var listId = ""
    private val sendLock = Mutex()
    private var session: Job? = null

    // region discovery

    suspend fun discover(timeoutMs: Long = 4_000): List<DialDevice> =
        withContext(Dispatchers.IO) {
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            val lock = wifi?.createMulticastLock("ipod-dial")?.apply { setReferenceCounted(false) }
            lock?.acquire()
            val locations = linkedSetOf<String>()
            try {
                val wlan = wifiInterface()
                Log.d(TAG, "discover on ${wlan?.name ?: "default route"}")
                MulticastSocket().use { socket ->
                    // With mobile data on, the default multicast route may not be Wi-Fi.
                    wlan?.let { socket.networkInterface = it }
                    socket.soTimeout = 500
                    val msg =
                        "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n" +
                            "MX: 2\r\nST: $DIAL_URN\r\n\r\n"
                    val bytes = msg.toByteArray()
                    val group = InetAddress.getByName("239.255.255.250")
                    repeat(2) { socket.send(DatagramPacket(bytes, bytes.size, group, 1900)) }
                    val deadline = System.currentTimeMillis() + timeoutMs
                    val buf = ByteArray(2048)
                    while (System.currentTimeMillis() < deadline) {
                        val packet = DatagramPacket(buf, buf.size)
                        try {
                            socket.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        String(packet.data, 0, packet.length)
                            .lineSequence()
                            .firstOrNull { it.startsWith("LOCATION:", ignoreCase = true) }
                            ?.substringAfter(':')
                            ?.trim()
                            ?.let(locations::add)
                    }
                }
            } finally {
                lock?.release()
            }
            Log.d(TAG, "ssdp replies: $locations")
            locations.mapNotNull { describe(it) }.distinctBy { it.uuid }.also { Log.d(TAG, "dial devices: $it") }
        }

    private fun wifiInterface(): NetworkInterface? =
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList().firstOrNull { nif ->
                nif.isUp && !nif.isLoopback && nif.supportsMulticast() &&
                    nif.name.startsWith("wlan") && nif.inetAddresses.toList().any { it is Inet4Address }
            }
        }.getOrNull()

    private fun describe(location: String): DialDevice? =
        runCatching {
            val resp = localHttp(location, "GET")
            val appUrl = resp.headers["application-url"] ?: return null
            val xml = resp.body
            val name = Regex("<friendlyName>(.*?)</friendlyName>").find(xml)?.groupValues?.get(1) ?: return null
            val udn = Regex("<UDN>(.*?)</UDN>").find(xml)?.groupValues?.get(1) ?: location
            DialDevice(unescapeXml(name), appUrl.trimEnd('/'), udn)
        }.onFailure { Log.w(TAG, "describe $location failed", it) }.getOrNull()

    private class LocalResponse(
        val status: Int,
        val headers: Map<String, String>,
        val body: String,
    )

    /**
     * DIAL receivers speak plain HTTP on the LAN, which the app's security policy forbids for OkHttp.
     * Like Metrolist's DLNA session, talk to them over a raw socket, and only to local addresses.
     */
    private fun localHttp(
        url: String,
        method: String,
        body: String = "",
    ): LocalResponse {
        val uri = URI(url)
        val address = InetAddress.getByName(uri.host)
        require(address.isSiteLocalAddress || address.isLinkLocalAddress) { "Not a local address: ${uri.host}" }
        val port = if (uri.port >= 0) uri.port else 80
        val target = (uri.rawPath?.ifEmpty { "/" } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")
        Socket().use { socket ->
            socket.connect(InetSocketAddress(address, port), 5_000)
            socket.soTimeout = 5_000
            val payload = body.toByteArray()
            val out = socket.getOutputStream()
            out.write(
                buildString {
                    append("$method $target HTTP/1.1\r\n")
                    append("Host: ${uri.host}:$port\r\n")
                    append("Connection: close\r\n")
                    if (method == "POST") {
                        append("Content-Type: text/plain; charset=utf-8\r\n")
                        append("Content-Length: ${payload.size}\r\n")
                    }
                    append("\r\n")
                }.toByteArray(Charsets.US_ASCII),
            )
            out.write(payload)
            out.flush()
            val raw = socket.getInputStream().readBytes().toString(Charsets.UTF_8)
            val headerEnd = raw.indexOf("\r\n\r\n").takeIf { it >= 0 } ?: raw.length
            val lines = raw.substring(0, headerEnd).split("\r\n")
            val status = lines.firstOrNull()?.split(' ')?.getOrNull(1)?.toIntOrNull() ?: error("Bad HTTP response")
            val headers =
                lines.drop(1).mapNotNull { line ->
                    val i = line.indexOf(':')
                    if (i > 0) line.substring(0, i).trim().lowercase() to line.substring(i + 1).trim() else null
                }.toMap()
            return LocalResponse(status, headers, raw.substring(minOf(raw.length, headerEnd + 4)))
        }
    }

    private fun unescapeXml(s: String) =
        s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")

    // endregion

    // region session

    /** Pairs with [target] and starts playing [videoIds] from [index] at [startMs] there. */
    fun connect(
        target: DialDevice,
        videoIds: List<String>,
        index: Int,
        startMs: Long,
    ) {
        disconnect()
        device = target
        _state.value = LoungeState(connecting = true)
        session =
            scope.launch {
                try {
                    pair(target)
                    bind()
                    listId = "PLipod" + UUID.randomUUID().toString().replace("-", "").take(16)
                    _state.value = _state.value.copy(connected = true, connecting = false)
                    launch { poll() }
                    setPlaylist(videoIds, index, startMs)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "connect failed", e)
                    _state.value = LoungeState(error = e.message ?: e::class.simpleName)
                    device = null
                }
            }
    }

    fun disconnect() {
        val wasConnected = sid.isNotEmpty()
        session?.cancel()
        session = null
        if (wasConnected) scope.launch { runCatching { send("stopVideo") } }
        sid = ""
        gsid = ""
        device = null
        _state.value = LoungeState()
    }

    private suspend fun pair(target: DialDevice) {
        val code = UUID.randomUUID().toString()
        val launch = localHttp("${target.appUrl}/YouTube", "POST", "pairingCode=$code&theme=m&v=2")
        if (launch.status !in 200..299) error("DIAL launch HTTP ${launch.status}")
        // The receiver registers the code with YouTube; ask for the screen it now belongs to.
        repeat(10) {
            val form = FormBody.Builder().add("pairing_code", code).build()
            val req = Request.Builder().url("$LOUNGE/pairing/get_screen").post(form).build()
            http.newCall(req).execute().use { resp ->
                if (resp.code == 200) {
                    val screen = JSONObject(resp.body.string()).getJSONObject("screen")
                    loungeToken = screen.getString("loungeToken")
                    return
                }
            }
            delay(1000)
        }
        error("Pairing timed out")
    }

    private fun baseParams(kind: String): String {
        val p =
            linkedMapOf(
                "device" to "REMOTE_CONTROL",
                "id" to remoteId,
                "name" to "iPod",
                "app" to "youtube-desktop",
                "theme" to "m",
                "mdx-version" to "3",
                "loungeIdToken" to loungeToken,
                "VER" to "8",
                "v" to "2",
                "t" to "1",
                "zx" to UUID.randomUUID().toString().take(12),
            )
        when (kind) {
            "init" -> {
                p["RID"] = (rid++).toString()
                p["CVER"] = "1"
            }
            "send" -> {
                p["SID"] = sid
                p["gsessionid"] = gsid
                p["RID"] = (rid++).toString()
                p["AID"] = aid.toString()
            }
            "rpc" -> {
                p["SID"] = sid
                p["gsessionid"] = gsid
                p["RID"] = "rpc"
                p["CI"] = "0"
                p["AID"] = aid.toString()
                p["TYPE"] = "xmlhttp"
            }
        }
        return p.entries.joinToString("&") { (k, v) -> "$k=" + java.net.URLEncoder.encode(v, "UTF-8") }
    }

    private fun bind() {
        rid = 1
        aid = 0
        ofs = 0
        val req =
            Request
                .Builder()
                .url("$LOUNGE/bc/bind?" + baseParams("init"))
                .post(FormBody.Builder().add("count", "0").build())
                .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code != 200) error("bind HTTP ${resp.code}")
            handle(parseChunks(resp.body.string()))
        }
        if (sid.isEmpty() || gsid.isEmpty()) error("bind: no session")
    }

    private suspend fun poll() {
        while (currentCoroutineContextActive()) {
            val req = Request.Builder().url("$LOUNGE/bc/bind?" + baseParams("rpc")).build()
            try {
                http.newCall(req).execute().use { resp ->
                    if (resp.code != 200) error("rpc HTTP ${resp.code}")
                    val reader = resp.body.charStream().buffered()
                    while (true) {
                        val len = reader.readLine()?.trim()?.toIntOrNull() ?: break
                        val chunk = CharArray(len)
                        var read = 0
                        while (read < len) {
                            val n = reader.read(chunk, read, len - read)
                            if (n < 0) break
                            read += n
                        }
                        handle(parseChunks("$len\n" + String(chunk, 0, read)))
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (_state.value.connected) delay(1000) else return
                // Sessions expire; rebind and carry on.
                runCatching { bind() }.onFailure {
                    _state.value = LoungeState(error = it.message)
                    return
                }
            }
        }
    }

    private suspend fun currentCoroutineContextActive() = kotlin.coroutines.coroutineContext.isActive

    /** Bind responses are "<length>\n<json>" frames, each a list of [aid, [name, args...]]. */
    private fun parseChunks(body: String): List<Pair<Int, JSONArray>> {
        val out = mutableListOf<Pair<Int, JSONArray>>()
        var i = 0
        while (i < body.length) {
            val nl = body.indexOf('\n', i)
            if (nl < 0) break
            val len = body.substring(i, nl).trim().toIntOrNull() ?: break
            val end = minOf(body.length, nl + 1 + len)
            runCatching {
                val arr = JSONArray(body.substring(nl + 1, end))
                for (k in 0 until arr.length()) {
                    val item = arr.getJSONArray(k)
                    out += item.getInt(0) to item.getJSONArray(1)
                }
            }
            i = end
        }
        return out
    }

    private fun handle(messages: List<Pair<Int, JSONArray>>) {
        for ((id, msg) in messages) {
            if (id > aid) aid = id
            val args = msg.optJSONObject(1)
            when (msg.optString(0)) {
                "c" -> sid = msg.optString(1)
                "S" -> gsid = msg.optString(1)
                "nowPlaying", "onStateChange" -> if (args != null) applyPlayback(args)
                "onVolumeChanged" -> args?.optString("volume")?.toIntOrNull()?.let { _state.value = _state.value.copy(volume = it) }
                "loungeScreenDisconnected", "noop_disconnected" -> _state.value = LoungeState(error = "Disconnected")
            }
        }
    }

    private fun applyPlayback(o: JSONObject) {
        val s = _state.value
        _state.value =
            s.copy(
                videoId = o.optString("videoId").ifEmpty { s.videoId },
                positionMs = (o.optString("currentTime").toDoubleOrNull()?.times(1000))?.toLong() ?: s.positionMs,
                durationMs = (o.optString("duration").toDoubleOrNull()?.times(1000))?.toLong() ?: s.durationMs,
                // YouTube states: 1 playing, 2 paused, 3 buffering; ytm-alice reports a failed stream as 4/0.
                playing = o.optString("state").let { if (it.isEmpty()) s.playing else it == "1" },
                buffering = o.optString("state").let { if (it.isEmpty()) s.buffering else it == "3" },
                failed = o.optString("state").let { if (it.isEmpty()) s.failed else it == "4" || it == "0" && (o.optString("currentTime").toDoubleOrNull() ?: 0.0) < 1.0 },
            )
        positionStamp = System.currentTimeMillis()
    }

    private var positionStamp = 0L

    /** Position extrapolated from the last report while playing. */
    fun currentPositionMs(): Long {
        val s = _state.value
        val pos = if (s.playing) s.positionMs + (System.currentTimeMillis() - positionStamp) else s.positionMs
        return if (s.durationMs > 0) pos.coerceAtMost(s.durationMs) else pos
    }

    private suspend fun send(
        command: String,
        args: Map<String, String> = emptyMap(),
    ) = sendLock.withLock {
        if (sid.isEmpty()) return@withLock
        val form =
            FormBody
                .Builder()
                .add("count", "1")
                .add("ofs", (ofs++).toString())
                .add("req0__sc", command)
        args.forEach { (k, v) -> form.add("req0_$k", v) }
        val req = Request.Builder().url("$LOUNGE/bc/bind?" + baseParams("send")).post(form.build()).build()
        withContext(Dispatchers.IO) { http.newCall(req).execute().close() }
    }

    private fun fire(
        command: String,
        args: Map<String, String> = emptyMap(),
    ) {
        scope.launch { runCatching { send(command, args) } }
    }

    /** Replaces the receiver's queue, e.g. when a song is picked while casting. */
    fun playQueue(
        ids: List<String>,
        index: Int,
    ) {
        scope.launch { runCatching { setPlaylist(ids, index, 0) } }
    }

    private suspend fun setPlaylist(
        ids: List<String>,
        index: Int,
        startMs: Long,
    ) = send(
        "setPlaylist",
        mapOf(
            "listId" to listId,
            "videoId" to ids[index],
            "videoIds" to ids.joinToString(","),
            "currentIndex" to index.toString(),
            "currentTime" to "%.3f".format(java.util.Locale.ROOT, startMs / 1000.0),
            "audioOnly" to "false",
        ),
    )

    fun play() = fire("play").also { _state.value = _state.value.copy(playing = true) }

    fun pause() = fire("pause").also { _state.value = _state.value.copy(playing = false) }

    fun next() = fire("next")

    fun previous() = fire("previous")

    fun seekTo(ms: Long) {
        fire("seekTo", mapOf("newTime" to "%.3f".format(java.util.Locale.ROOT, ms / 1000.0)))
        _state.value = _state.value.copy(positionMs = ms)
        positionStamp = System.currentTimeMillis()
    }

    fun setVolume(volume: Int) {
        val v = volume.coerceIn(0, 100)
        fire("setVolume", mapOf("volume" to v.toString()))
        _state.value = _state.value.copy(volume = v)
    }

    fun release() = scope.cancel()

    // endregion

    companion object {
        private const val TAG = "IpodCast"
        private const val LOUNGE = "https://www.youtube.com/api/lounge"
        private const val DIAL_URN = "urn:dial-multiscreen-org:service:dial:1"
    }
}
