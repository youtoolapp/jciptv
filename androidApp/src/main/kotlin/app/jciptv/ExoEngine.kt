package app.jciptv

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import app.jciptv.core.BlockedByVpnGuard
import app.jciptv.core.Net
import app.jciptv.ui.PlayState
import app.jciptv.ui.PlayerEngine
import app.jciptv.ui.Track
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.Locale

/** ExoPlayer, with FFmpeg standing by for Dolby and DTS sound that some phones and sticks can't play themselves. */
@OptIn(UnstableApi::class)
class ExoEngine(c: Context, net: Net) : PlayerEngine {
    override val state = MutableStateFlow(PlayState())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player = ExoPlayer.Builder(c, DefaultRenderersFactory(c).setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON).setEnableDecoderFallback(true))
        .setMediaSourceFactory(DefaultMediaSourceFactory(DefaultDataSource.Factory(c, OkHttpDataSource.Factory(net.client).setUserAgent(net.videoName()))).setLoadErrorHandlingPolicy(Retries))
        // Starts quickly, then builds a cushion. The size cap matters on sticks with little memory.
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 40_000, 1_000, 2_500).setTargetBufferBytes(32 * 1024 * 1024).setPrioritizeTimeOverSizeThresholds(false).build())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true).build()

    init {
        player.addListener(object : Player.Listener { override fun onEvents(p: Player, e: Player.Events) = publish() })
        scope.launch { while (isActive) { if (player.isPlaying) publish(); delay(500) } }
    }

    private fun publish() {
        val dur = player.duration.takeIf { it != C.TIME_UNSET } ?: 0
        state.value = PlayState(player.isPlaying, player.playbackState == Player.STATE_BUFFERING && player.playWhenReady, player.playerError?.let(::explain), player.playbackState == Player.STATE_ENDED,
            player.currentPosition, dur, player.videoSize.width, player.videoSize.height)
    }
    private fun explain(e: PlaybackException): String {
        val causes = generateSequence(e as Throwable?) { it.cause }
        (causes.firstOrNull { it is HttpDataSource.InvalidResponseCodeException } as? HttpDataSource.InvalidResponseCodeException)?.let {
            return Net.refusal(it.responseCode)
        }
        if (causes.any { it is BlockedByVpnGuard }) return "Paused because your VPN is off."
        return when (e.errorCode) {
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> "This device can't play this video's format."
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "Couldn't reach your provider."
            // The code says exactly which step failed, which is what anyone helping will need.
            else -> "This video couldn't be played (${e.errorCodeName.removePrefix("ERROR_CODE_").lowercase().replace('_', ' ')})."
        }
    }

    override fun load(url: String, startMs: Long, live: Boolean) {
        val item = MediaItem.Builder().setUri(url).apply { if (".m3u8" in url) setMimeType(MimeTypes.APPLICATION_M3U8) }.build()
        player.setMediaItem(item, if (live) C.TIME_UNSET else startMs)
        player.prepare(); player.play()
        state.value = PlayState(buffering = true, pos = startMs)
    }
    override fun play() = player.play()
    override fun pause() = player.pause()
    override fun seekTo(ms: Long) = player.seekTo(ms)
    override fun stop() { player.stop(); player.clearMediaItems() }
    override fun release() { scope.cancel(); player.release() }
    override fun speed(x: Float) = player.setPlaybackSpeed(x)

    override fun tracks(): List<Track> = player.currentTracks.groups.withIndex().filter { it.value.type == C.TRACK_TYPE_AUDIO || it.value.type == C.TRACK_TYPE_TEXT }.flatMap { (g, group) ->
        (0 until group.length).filter { group.isTrackSupported(it) }.map { i ->
            val f = group.getTrackFormat(i); val audio = group.type == C.TRACK_TYPE_AUDIO
            val lang = f.language?.takeIf { it != "und" }?.let { Locale.forLanguageTag(it).displayLanguage }
            val detail = if (audio && f.channelCount > 2) "${f.channelCount - 1}.1" else null
            Track("$g:$i", audio, listOfNotNull(lang ?: f.label ?: "Track ${g + 1}", f.label.takeIf { lang != null }, detail).joinToString(", "), group.isTrackSelected(i))
        }
    }
    override fun select(audio: Boolean, id: String?) {
        val type = if (audio) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        val b = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, id == null)
        if (id != null) { val (g, i) = id.split(':').map { it.toInt() }; player.currentTracks.groups.getOrNull(g)?.let { b.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, i)) } }
        player.trackSelectionParameters = b.build()
    }

    @Composable override fun Video(modifier: Modifier, fill: Boolean) = AndroidView({ c ->
        PlayerView(c).apply { useController = false; isFocusable = false; descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS; keepScreenOn = true; player = this@ExoEngine.player; setShutterBackgroundColor(android.graphics.Color.BLACK) }
    }, modifier, onRelease = { it.player = null }, update = { it.resizeMode = if (fill) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT })
}

/** A refusal won't change by asking again, and asking repeatedly can get an account blocked. Dropped connections get one quick retry on live, a few on films. */
@OptIn(UnstableApi::class)
private object Retries : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val causes = generateSequence(info.exception as Throwable?) { it.cause }
        val code = (causes.firstOrNull { it is HttpDataSource.InvalidResponseCodeException } as? HttpDataSource.InvalidResponseCodeException)?.responseCode
        return if (code != null && code in 400..499 && code != 408 || causes.any { it is BlockedByVpnGuard }) C.TIME_UNSET else super.getRetryDelayMsFor(info)
    }
    override fun getMinimumLoadableRetryCount(type: Int) = if (type == C.DATA_TYPE_MEDIA_PROGRESSIVE_LIVE || type == C.DATA_TYPE_MANIFEST) 1 else 3
}
