package app.jciptv

import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import app.jciptv.core.*
import app.jciptv.ui.*
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.awt.Dimension
import java.awt.Point
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.image.BufferedImage
import java.io.File
import java.io.RandomAccessFile
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Base64

class WindowsPlatform : Platform {
    override val isTv = false
    override val mouse = true
    override val vault = object : Vault {
        // Tied to this Windows account: copied to another PC or user, it can't be read.
        override fun lock(plain: String): String = Base64.getEncoder().encodeToString(Crypt32Util.cryptProtectData(plain.toByteArray()))
        override fun unlock(secret: String) = runCatching { String(Crypt32Util.cryptUnprotectData(Base64.getDecoder().decode(secret))) }.getOrDefault("")
    }
    override val files = File(System.getProperty("jciptv.data") ?: "${System.getenv("LOCALAPPDATA")}\\JCIPTV").apply { mkdirs() }
    override val display = FontFamily(Font("font/bricolage_600.ttf", FontWeight.SemiBold), Font("font/bricolage_800.ttf", FontWeight.ExtraBold))
    override val body = FontFamily(Font("font/figtree_400.ttf", FontWeight.Normal), Font("font/figtree_600.ttf", FontWeight.SemiBold), Font("font/figtree_700.ttf", FontWeight.Bold))
    override val version = System.getProperty("jciptv.version") ?: "0"
    override val updateKind = "windows"
    /** Installs over this copy without questions, then opens the new one. */
    override fun install(file: File) { ProcessBuilder(file.path, "/SILENT", "/UPDATE=yes").start() }
    override val full = mutableStateOf(false)
    override val noCursor by lazy { PointerIcon(Toolkit.getDefaultToolkit().createCustomCursor(BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB), Point(0, 0), "none")) }

    // ---- VPN: look at which adapter internet traffic would really leave by. Merely having a tunnel (Tailscale, say) isn't enough. ----
    override fun vpnNow() = try {
        // Picks a route without sending anything.
        val from = DatagramSocket().use { it.connect(InetAddress.getByAddress(byteArrayOf(1, 1, 1, 1)), 53); it.localAddress }
        NetworkInterface.getByInetAddress(from)?.let { n -> isTunnel(n.displayName.orEmpty(), n.hardwareAddress?.isNotEmpty() == true) } ?: false
    } catch (e: Exception) { false }
    override val vpn = MutableStateFlow(VpnState(vpnNow()))
    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            if (vpn.value.on) launch { ask() }
            while (isActive) { delay(700); val on = vpnNow(); if (on != vpn.value.on) { vpn.value = VpnState(on); if (on) launch { ask() } } }
        }
    }
    private fun ask() { SurfsharkCheck.ask()?.let { if (vpn.value.on) vpn.value = it } }

    override fun openSurfshark(): Boolean {
        val exe = listOf("ProgramFiles", "ProgramFiles(x86)").mapNotNull { System.getenv(it) }.map { File(it, "Surfshark\\Surfshark.exe") }.firstOrNull { it.exists() } ?: return false
        return runCatching { java.awt.Desktop.getDesktop().open(exe) }.isSuccess
    }
    override val playerName = "VLC/3.0.24 LibVLC/3.0.24"   // VLC's own, as it does the playing
    override fun player(net: Net): PlayerEngine = VlcEngine(net, journal)
    override val journal by lazy { Journal(File(files, "playback.log")) }
    private val clip get() = Toolkit.getDefaultToolkit().systemClipboard
    override fun copy(text: String) = clip.setContents(StringSelection(text), null)
    override fun pasted() = runCatching { clip.getData(DataFlavor.stringFlavor) as String }.getOrDefault("")

    companion object {
        private val names = Regex("surfshark|wireguard|wintun|openvpn|tap-|\\btap\\b|\\btun\\b|tunnel|vpn|wan miniport|ppp", RegexOption.IGNORE_CASE)
        private val mobile = Regex("mobile|wwan|cellular|lte|5g", RegexOption.IGNORE_CASE)
        fun isTunnel(name: String, hasHardwareAddress: Boolean) = names.containsMatchIn(name) || !hasHardwareAddress && !mobile.containsMatchIn(name)
    }
}

fun main() {
    val platform = WindowsPlatform()
    val lock = RandomAccessFile(File(platform.files, "open.lock"), "rw").channel.tryLock()
    if (lock == null) { javax.swing.JOptionPane.showMessageDialog(null, "JCIPTV is already open."); return }
    val app = runBlocking(Dispatchers.Main) { AppState(platform) }
    // Loading VLC takes a few seconds the first time, so begin before anyone picks a channel.
    Thread({ runCatching { Vlc.factory } }, "vlc-start").apply { isDaemon = true; start() }
    if (app.lib.flag("openVpn") && !platform.vpnNow()) platform.openSurfshark()
    SingletonImageLoader.setSafe { c ->
        ImageLoader.Builder(c).components { add(OkHttpNetworkFetcherFactory(callFactory = { app.net.client })) }
            .diskCache { DiskCache.Builder().directory(File(platform.files, "pictures")).maxSizeBytes(300L * 1024 * 1024).build() }.build()
    }
    val icon = WindowsPlatform::class.java.getResourceAsStream("/icon.png")!!.use { BitmapPainter(org.jetbrains.skia.Image.makeFromEncoded(it.readBytes()).toComposeImageBitmap()) }

    application {
        val st = rememberWindowState(size = DpSize(1280.dp, 800.dp), position = WindowPosition(Alignment.Center))
        var before by remember { mutableStateOf(WindowPlacement.Floating) }
        val full = platform.full
        app.close = ::exitApplication
        LaunchedEffect(full.value) { if (full.value) { before = st.placement; st.placement = WindowPlacement.Fullscreen } else if (st.placement == WindowPlacement.Fullscreen) st.placement = before }
        val watching = app.playing != null
        LaunchedEffect(watching) {
            if (!watching) full.value = false
            // No sleeping or screen saver while something is on.
            Kernel32.INSTANCE.SetThreadExecutionState(WinBase.ES_CONTINUOUS or if (watching) WinBase.ES_DISPLAY_REQUIRED or WinBase.ES_SYSTEM_REQUIRED else 0)
        }
        Window(::exitApplication, st, title = "JCIPTV", icon = icon, onPreviewKeyEvent = { k ->
            if (k.type != KeyEventType.KeyDown) false else when (k.key) {
                Key.Escape -> { if (full.value && app.menu == null) full.value = false else app.back(); true }
                Key.F11, Key.F -> if (app.playing != null && app.prompt == null) { full.value = !full.value; true } else false
                else -> false
            }
        }) {
            LaunchedEffect(Unit) { window.minimumSize = Dimension(480, 480) }
            JcApp(app)
        }
    }
}
