package app.jciptv

import android.app.Application
import android.app.PictureInPictureParams
import android.app.UiModeManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Rational
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.work.*
import app.jciptv.core.*
import app.jciptv.ui.*
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.disk.directory
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class JcApplication : Application() {
    val state by lazy {
        AppState(AndroidPlatform(this)).also { app ->
            SingletonImageLoader.setSafe { c ->
                ImageLoader.Builder(c).components { add(OkHttpNetworkFetcherFactory(callFactory = { app.net.client })) }
                    .memoryCache { MemoryCache.Builder().maxSizePercent(c, if (app.platform.isTv) .15 else .2).build() }
                    .diskCache { DiskCache.Builder().directory(cacheDir.resolve("pictures")).maxSizeBytes(120L * 1024 * 1024).build() }.build()
            }
        }
    }
    override fun onCreate() {
        super.onCreate()
        val job = PeriodicWorkRequestBuilder<RefreshWorker>(6, TimeUnit.HOURS).setInitialDelay(1, TimeUnit.HOURS)
            .setConstraints(Constraints(requiredNetworkType = NetworkType.CONNECTED, requiresBatteryNotLow = true)).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("refresh", ExistingPeriodicWorkPolicy.KEEP, job)
    }
}

/** Keeps the playlist fresh while the app is closed, so it's ready when you open it. */
class RefreshWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result = withContext(Dispatchers.Main) {
        val app = (applicationContext as JcApplication).state
        snapshotFlow { app.ready }.first { it }
        app.autoRefresh()
        snapshotFlow { app.sync }.first { it == null }
        Result.success()
    }
}

class RemindWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result { val c = applicationContext
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(android.app.NotificationChannel("matches", "Match reminders", android.app.NotificationManager.IMPORTANCE_HIGH))
        val open = android.app.PendingIntent.getActivity(c, 0, android.content.Intent(c, MainActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE)
        nm.notify(id.hashCode(), androidx.core.app.NotificationCompat.Builder(c, "matches").setSmallIcon(R.drawable.icon_front).setContentTitle(inputData.getString("title")).setContentText(inputData.getString("text")).setContentIntent(open).setAutoCancel(true).setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH).build())
        return Result.success()
    }
}

class AndroidPlatform(private val c: Context) : Platform {
    private val pm = c.packageManager
    override val isTv = (c.getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
        pm.hasSystemFeature("amazon.hardware.fire_tv") || pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    override val vault = KeystoreVault()
    override val files = c.filesDir!!
    override val display = FontFamily(Font(R.font.bricolage_600, FontWeight.SemiBold), Font(R.font.bricolage_800, FontWeight.ExtraBold))
    override val body = FontFamily(Font(R.font.figtree_400, FontWeight.Normal), Font(R.font.figtree_600, FontWeight.SemiBold), Font(R.font.figtree_700, FontWeight.Bold))

    // ---- VPN: asked of Android directly. Its notices only say when to ask, as older versions don't mention VPNs in them ----
    private val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private fun isVpn(n: Network?) = cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    override fun vpnNow() = isVpn(cm.activeNetwork)
    override val vpn = MutableStateFlow(VpnState(false))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var asking: Job? = null
    init {
        val heard = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(n: Network, k: NetworkCapabilities) = look()
            override fun onLost(n: Network) = look()
        }
        cm.registerDefaultNetworkCallback(heard)
        look()
    }
    /** Also called every couple of seconds while JCIPTV is on screen. */
    @Synchronized fun look() {
        val on = vpnNow(); val was = vpn.value
        @Suppress("DEPRECATION") val aside = !on && cm.allNetworks.any { isVpn(it) }
        if (on == was.on) { if (aside != was.aside) vpn.value = was.copy(aside = aside); return }
        asking?.cancel(); vpn.value = VpnState(on, aside = aside)
        if (on) asking = scope.launch { SurfsharkCheck.ask()?.let { s -> if (vpn.value.on) vpn.value = s } }
    }
    /** True while the user has gone to Surfshark from here and is expected back. */
    var visiting = false

    override fun openSurfshark(): Boolean {
        val i = listOf("com.surfshark.vpnclient.android", "com.surfshark.vpnclient.android.amazon").firstNotNullOfOrNull { pm.getLeanbackLaunchIntentForPackage(it) ?: pm.getLaunchIntentForPackage(it) } ?: return false
        visiting = true; c.startActivity(i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); return true
    }
    override val version = BuildConfig.VERSION_NAME
    override val updateKind = "android"
    override val downloads = c.cacheDir!!
    /** Android asks you to confirm, and refuses anything not signed with the same key as this copy. */
    override fun install(file: java.io.File) {
        val uri = androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.files", file)
        visiting = true
        c.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
    /** Set by the screen, which is what may ask you to allow notifications. */
    var askToNotify: () -> Unit = {}
    override fun remind(key: String, at: Long, title: String, text: String) {
        if (isTv) return   // TVs keep notifications out of sight
        askToNotify()
        WorkManager.getInstance(c).enqueueUniqueWork("remind-$key", ExistingWorkPolicy.REPLACE, OneTimeWorkRequestBuilder<RemindWorker>().setInitialDelay((at - nowSec()).coerceAtLeast(0), TimeUnit.SECONDS).setInputData(workDataOf("title" to title, "text" to text)).build())
    }
    override fun unremind(key: String) { WorkManager.getInstance(c).cancelUniqueWork("remind-$key") }
    override val playerName = "JCIPTV/${BuildConfig.VERSION_NAME} (Linux; Android ${android.os.Build.VERSION.RELEASE}) ${androidx.media3.common.MediaLibraryInfo.VERSION_SLASHY}"
    override fun player(net: Net): PlayerEngine = ExoEngine(c, net)
    override val journal by lazy { Journal(c.filesDir.resolve("playback.log")) }
    private val clip get() = c.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    override fun copy(text: String) = clip.setPrimaryClip(ClipData.newPlainText("JCIPTV setup", text))
    override fun pasted() = clip.primaryClip?.getItemAt(0)?.coerceToText(c)?.toString().orEmpty()
}

/** The key never leaves the device's secure storage, so a copied database is useless without the device. */
class KeystoreVault : Vault {
    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey("login", null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance("AES", "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder("login", KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT).setBlockModes("GCM").setEncryptionPaddings("NoPadding").build())
        }.generateKey()
    }
    override fun lock(plain: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    }
    override fun unlock(secret: String): String = try {
        val b = Base64.decode(secret, Base64.NO_WRAP)
        String(Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }.doFinal(b, 12, b.size - 12))
    } catch (e: java.security.GeneralSecurityException) { "" }
}

class MainActivity : ComponentActivity() {
    private val app get() = (application as JcApplication).state
    private val canPip by lazy { Build.VERSION.SDK_INT >= 26 && !app.platform.isTv && packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val app = app // created here, before any drawing starts
        enableEdgeToEdge(androidx.activity.SystemBarStyle.dark(0), androidx.activity.SystemBarStyle.dark(0))
        app.close = { finishAndRemoveTask() }
        val notify = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {}
        (app.platform as AndroidPlatform).askToNotify = { if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) runOnUiThread { runCatching { notify.launch(android.Manifest.permission.POST_NOTIFICATIONS) } } }
        setContent { JcApp(app) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() { if (!app.back()) moveTaskToBack(true) } })
        lifecycleScope.launch { repeatOnLifecycle(Lifecycle.State.STARTED) { while (true) { (app.platform as AndroidPlatform).look(); delay(2000) } } }
        lifecycleScope.launch {
            snapshotFlow { app.playing != null }.collect { on ->
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                if (on) bars.hide(WindowInsetsCompat.Type.systemBars()) else bars.show(WindowInsetsCompat.Type.systemBars())
                if (!app.platform.isTv) requestedOrientation = if (on) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }
    }

    /** Left alone, the first Back press on a remote would only drop the highlight. */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        if (e.keyCode != KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(e)
        if (e.action == KeyEvent.ACTION_UP && !e.isCanceled) onBackPressedDispatcher.onBackPressed()
        return true
    }

    /** Pressing Home while watching on a phone keeps the picture in a corner. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (canPip && app.playing != null && Build.VERSION.SDK_INT >= 26) runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()) }
    }
    override fun onPictureInPictureModeChanged(on: Boolean, config: Configuration) { super.onPictureInPictureModeChanged(on, config); app.small = on }
    override fun onStart() { super.onStart(); (app.platform as AndroidPlatform).visiting = false }
    override fun onStop() {
        super.onStop(); app.small = false; app.playing = null
        // On a TV, leave nothing behind for the icon to trip over: the next press opens a fresh screen. AppState keeps your place.
        if (app.platform.isTv && app.account != null && !isChangingConfigurations && !(app.platform as AndroidPlatform).visiting) finishAndRemoveTask()
    }
}
