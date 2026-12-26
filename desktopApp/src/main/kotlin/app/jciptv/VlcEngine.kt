package app.jciptv

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import app.jciptv.core.Net
import app.jciptv.ui.PlayState
import app.jciptv.ui.PlayerEngine
import app.jciptv.ui.Track
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.*
import uk.co.caprica.vlcj.binding.support.runtime.RuntimeUtil
import uk.co.caprica.vlcj.factory.MediaPlayerFactory
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.embedded.EmbeddedMediaPlayer
import uk.co.caprica.vlcj.player.embedded.videosurface.CallbackVideoSurface
import uk.co.caprica.vlcj.player.embedded.videosurface.VideoSurfaceAdapters
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormat
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.BufferFormatCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.RenderCallback
import uk.co.caprica.vlcj.player.embedded.videosurface.callback.format.RV32BufferFormat
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/** One copy of VLC for the life of the app; starting it takes a moment. */
object Vlc {
    val factory: MediaPlayerFactory by lazy {
        val dir = File(System.getProperty("compose.application.resources.dir") ?: "desktopApp/vlc/windows-x64", "vlc")
        com.sun.jna.NativeLibrary.addSearchPath(RuntimeUtil.getLibVlcLibraryName(), dir.absolutePath)
        MediaPlayerFactory(null as NativeDiscovery?, "--quiet", "--no-osd", "--no-video-title-show", "--no-metadata-network-access", "--no-sub-autodetect-file")
    }
}

/** VLC draws each frame into memory and the app paints it, so the controls can sit on top of the picture. */
class VlcEngine(net: Net, private val log: Journal = Journal()) : PlayerEngine {
    override val state = MutableStateFlow(PlayState())
    private val relay = Relay(net.client, log, net.videoName)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // VLC must not be called from its own event threads, and some calls wait a while, so everything goes through one thread.
    private val line = Executors.newSingleThreadExecutor { r -> Thread(r, "vlc").apply { isDaemon = true } }
    private var player: EmbeddedMediaPlayer? = null

    @Volatile private var active = false
    @Volatile private var opening = false; @Volatile private var filling = false; @Volatile private var paused = false
    @Volatile private var error: String? = null; @Volatile private var ended = false
    @Volatile private var rate = 1f
    private val asked = AtomicInteger()
    private var wantPos = 0L; private var lastTime = -1L; private var lastMove = 0L

    private var frame: Image? = null
    private val frames = mutableStateOf(0L)
    @Volatile private var shape = 16f / 9

    init {
        onLine {
            val p = Vlc.factory.mediaPlayers().newEmbeddedMediaPlayer(); player = p
            p.events().addMediaPlayerEventListener(object : MediaPlayerEventAdapter() {
                override fun buffering(p: MediaPlayer, cache: Float) { filling = cache < 100f; if (cache >= 100f) opening = false }
                override fun error(p: MediaPlayer) { if (active) fail() }
                // VLC also calls a stream it never managed to open "finished".
                override fun finished(p: MediaPlayer) { if (active) { if (opening) fail() else ended = true } }
            })
            p.videoSurface().set(CallbackVideoSurface(Format(), Paint(), true, VideoSurfaceAdapters.getVideoSurfaceAdapter()))
        }
        scope.launch { while (isActive) { onLine { publish() }; delay(250) } }
    }
    override suspend fun ready() { withContext(Dispatchers.IO) { runCatching { val t = System.currentTimeMillis(); Vlc.factory; (System.currentTimeMillis() - t).let { if (it > 100) log.add("waited $it ms for the video player to start") } } } }
    private fun fail() { error = relay.problem ?: "This video couldn't be played."; opening = false; log.add("failed: $error") }
    private fun onLine(block: () -> Unit) {
        runCatching { line.execute { try { block() } catch (e: Throwable) { if (active) fail(); System.err.println("Video: $e") } } }
    }

    private fun publish() {
        val p = player ?: return
        if (!active) return
        val t = p.status().time().coerceAtLeast(0); val now = System.currentTimeMillis()
        if (t != lastTime || paused) { lastTime = t; lastMove = now }
        val wait = !paused && error == null && !ended && (opening || filling || now - lastMove > 2500)
        var w = 0; var h = 0
        p.media().info()?.videoTracks()?.firstOrNull()?.let { v ->
            w = v.width(); h = v.height()
            if (w > 0 && h > 0) shape = w.toFloat() / h * (if (v.sampleAspectRatio() > 0 && v.sampleAspectRatioBase() > 0) v.sampleAspectRatio().toFloat() / v.sampleAspectRatioBase() else 1f)
        }
        state.value = PlayState(p.status().isPlaying && !wait && !paused, wait, error, ended, if (opening && t == 0L) wantPos else t, p.status().length().coerceAtLeast(0), w, h)
    }

    override fun load(url: String, startMs: Long, live: Boolean) {
        active = false; val me = asked.incrementAndGet()
        state.value = PlayState(buffering = true, pos = startMs)
        onLine {
            if (me != asked.get()) return@onLine   // something else was picked meanwhile
            log.add(if (live) "opening a channel" else "opening a video"); val local = relay.start(url, live)
            opening = true; filling = false; paused = false; error = null; ended = false; wantPos = startMs; lastTime = -1; lastMove = System.currentTimeMillis()
            active = true
            val options = listOfNotNull(":network-caching=1500", if (startMs > 0) ":start-time=${startMs / 1000.0}" else null)
            if (!player!!.media().play(local, *options.toTypedArray())) fail()
            if (rate != 1f) player!!.controls().setRate(rate)
        }
    }
    override fun play() = onLine { paused = false; player?.controls()?.setPause(false); publish() }
    override fun pause() = onLine { paused = true; player?.controls()?.setPause(true); publish() }
    override fun seekTo(ms: Long) { state.value = state.value.copy(pos = ms); onLine { lastMove = System.currentTimeMillis(); player?.controls()?.setTime(ms) } }
    override fun stop() { active = false; asked.incrementAndGet(); relay.stop(); state.value = PlayState(); onLine { player?.controls()?.stop() } }
    override fun release() {
        active = false; scope.cancel(); relay.close()
        onLine { player?.let { it.controls().stop(); it.release() }; player = null; synchronized(this) { frame?.close(); frame = null } }
        line.shutdown()
    }
    override fun speed(x: Float) { rate = x; onLine { player?.controls()?.setRate(x) } }

    override fun tracks(): List<Track> = runCatching {
        line.submit<List<Track>> {
            val p = player ?: return@submit emptyList()
            val a = p.audio().track(); val s = p.subpictures().track()
            p.audio().trackDescriptions().filter { it.id() >= 0 }.map { Track("${it.id()}", true, nice(it.description()), it.id() == a) } +
                p.subpictures().trackDescriptions().filter { it.id() >= 0 }.map { Track("${it.id()}", false, nice(it.description()), it.id() == s) }
        }.get()
    }.getOrDefault(emptyList())
    /** "Track 1 - [English]" reads better as "English". */
    private fun nice(s: String): String {
        val m = Regex("^(.*?)(?: - )?\\[(.+)]$").find(s) ?: return s
        val (name, language) = m.destructured
        return if (name.isBlank() || Regex("Track \\d+").matches(name.trim())) language else "$language, ${name.trim()}"
    }
    override fun select(audio: Boolean, id: String?) = onLine { val n = id?.toInt() ?: -1; if (audio) player?.audio()?.setTrack(n) else player?.subpictures()?.setTrack(n) }

    /** How much of each frame is picture: 1080p, for one, arrives with 8 spare lines at the bottom. */
    @Volatile private var usedW = 1f; @Volatile private var usedH = 1f
    private inner class Format : BufferFormatCallback {
        override fun newFormatSize(w: Int, h: Int, shownW: Int, shownH: Int) {
            fun part(shown: Int, all: Int) = if (all > 0) (shown.toFloat() / all).takeIf { it in .5f..1f } ?: 1f else 1f
            log.add("picture ${shownW}x$shownH of ${w}x$h"); usedW = part(shownW, w); usedH = part(shownH, h)
        }
        override fun getBufferFormat(w: Int, h: Int): BufferFormat {
            // 4K is scaled down: copying whole 4K frames costs more than it shows in a window.
            val k = minOf(1f, 2560f / w, 1440f / h)
            return RV32BufferFormat((w * k).toInt() / 2 * 2, (h * k).toInt() / 2 * 2)
        }
        override fun allocatedBuffers(b: Array<ByteBuffer>) {}
    }
    private inner class Paint : RenderCallback {
        private var bytes = ByteArray(0)
        override fun lock(p: MediaPlayer) {}
        override fun unlock(p: MediaPlayer) {}
        override fun display(p: MediaPlayer, b: Array<ByteBuffer>, f: BufferFormat, shownW: Int, shownH: Int) {
            val size = f.pitches[0] * f.lines[0]; if (bytes.size != size) bytes = ByteArray(size)
            b[0].rewind(); b[0].get(bytes, 0, size)
            val img = Image.makeRaster(ImageInfo(f.width, f.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), bytes, f.pitches[0])
            synchronized(this@VlcEngine) { frame?.close(); frame = img }
            frames.value++
        }
    }

    @Composable override fun Video(modifier: Modifier, fill: Boolean) = Canvas(modifier.clipToBounds()) {
        frames.value // redraw whenever a new frame arrives
        val w = size.width; val h = size.height
        val (dw, dh) = if ((shape > w / h) != fill) w to w / shape else h * shape to h
        drawIntoCanvas { c ->
            synchronized(this@VlcEngine) {
                frame?.let { c.nativeCanvas.drawImageRect(it, Rect.makeWH(it.width * usedW, it.height * usedH), Rect.makeXYWH((w - dw) / 2, (h - dh) / 2, dw, dh), SamplingMode.LINEAR, null, true) }
            }
        }
    }
}
