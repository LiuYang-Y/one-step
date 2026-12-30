package com.qingke.desk.cast

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.view.Surface
import androidx.compose.runtime.Immutable
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Immutable
internal data class TopCastState(
    val running: Boolean = false,
    val deviceName: String = "",
    val localIp: String? = null,
    val httpPort: Int = TopCastDlnaServer.PREFERRED_HTTP_PORT,
    val mediaUri: String? = null,
    val mediaTitle: String = "",
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val videoWidth: Int = 1920,
    val videoHeight: Int = 1080,
    val playbackSpeed: Float = 1f,
    val muted: Boolean = false,
    val ignoreAudioFocus: Boolean = true,
    val networkWarning: String? = null,
    val error: String? = null,
) {
    val hasActiveMedia: Boolean get() = !mediaUri.isNullOrBlank()

    fun formatOptionsSummary(enabled: Boolean): String = when {
        !enabled -> "已关闭（开启后在主屏视频 App 点「TV 投屏」即可直接投放到顶屏硬解播放）"
        networkWarning != null -> "$deviceName · $networkWarning"
        running && localIp != null -> "广播中：$deviceName（$localIp:$httpPort）"
        else -> "准备中：$deviceName"
    }
}

/**
 * One Step 顶屏 DLNA 投屏接收与 Media3 ExoPlayer 硬件解码总控。
 *
 * 针对「同机主屏 App 投放到顶屏」场景的关键加固：
 * - 允许 HTTP <-> HTTPS 跨协议 302 重定向并附带通用兼容 User-Agent；
 * - 支持 MP4 / HLS (m3u8) / DASH (mpd) / FLV / MKV；
 * - 支持独立控制音频焦点（默认不抢/不被主屏刷视频语音打断，可随时静音）；
 * - 播放状态变更主动推送 GENA NOTIFY 事件给发射端 App。
 */
internal class TopCastController(
    context: Context,
    initialIgnoreAudioFocus: Boolean = true,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val audioManager = appContext.getSystemService(AudioManager::class.java)

    private var player: ExoPlayer? = null
    private var attachedSurface: Surface? = null
    private var progressJob: Job? = null
    private var ignoreAudioFocus: Boolean = initialIgnoreAudioFocus
    private var lastTransportStateForGena: String = "STOPPED"
    private var lastUriForGena: String = ""

    @Volatile
    private var currentUri: String = ""

    @Volatile
    private var currentMeta: String = ""

    @Volatile
    private var snapshotCache = TopCastDlnaServer.PlaybackSnapshot()

    private val _state: MutableStateFlow<TopCastState> = MutableStateFlow(
        TopCastState(
            localIp = TopCastNetworkUtil.primaryLanIp(),
            ignoreAudioFocus = initialIgnoreAudioFocus,
        ),
    )
    val state: StateFlow<TopCastState> = _state.asStateFlow()

    private val server: TopCastDlnaServer = TopCastDlnaServer(
        context = appContext,
        scope = scope,
        delegate = object : TopCastDlnaServer.Delegate {
            override fun onSetUri(uri: String, title: String, metadata: String) {
                scope.launch { loadAndPlay(uri, title, metadata) }
            }

            override fun onPlay(speed: Float) {
                scope.launch {
                    val p = ensurePlayer()
                    p.playbackParameters = PlaybackParameters(speed)
                    p.play()
                    _state.update { it.copy(playbackSpeed = speed, error = null) }
                    syncStateFromPlayer(p, pushGenaIfChanged = true)
                }
            }

            override fun onPause() {
                scope.launch {
                    player?.pause()
                    player?.let { syncStateFromPlayer(it, pushGenaIfChanged = true) }
                }
            }

            override fun onStop() {
                scope.launch { stopPlayback() }
            }

            override fun onSeek(positionMs: Long) {
                scope.launch {
                    player?.seekTo(positionMs.coerceAtLeast(0L))
                    player?.let { syncStateFromPlayer(it, pushGenaIfChanged = false) }
                }
            }

            override fun onSetVolume(volumePercent: Int) {
                scope.launch {
                    val am = audioManager ?: return@launch
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val target = ((volumePercent / 100f) * max).roundToInt().coerceIn(0, max)
                    runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
                }
            }

            override fun onSetMute(mute: Boolean) {
                scope.launch { setMuted(mute) }
            }

            override fun getSnapshot(): TopCastDlnaServer.PlaybackSnapshot {
                val am = audioManager
                val volPct = if (am != null) {
                    val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                    val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
                    ((cur * 100f) / max).roundToInt().coerceIn(0, 100)
                } else {
                    60
                }
                return snapshotCache.copy(volumePercent = volPct)
            }

            override fun onServerStatusChanged(localIp: String?, httpPort: Int, warning: String?) {
                _state.update {
                    it.copy(
                        localIp = localIp,
                        httpPort = httpPort,
                        networkWarning = warning,
                    )
                }
            }
        },
    )

    init {
        _state.update { it.copy(deviceName = server.friendlyName) }
    }

    fun startReceiver() {
        if (_state.value.running) {
            server.refreshNetworkAndAnnounce()
            return
        }
        server.start()
        val ip = TopCastNetworkUtil.primaryLanIp()
        _state.update {
            it.copy(
                running = true,
                deviceName = server.friendlyName,
                localIp = ip,
                networkWarning = if (ip == null) "未连接 Wi-Fi（大多数视频 App 需连 Wi-Fi 才能搜索投屏）" else null,
                error = null,
            )
        }
        startProgressTicker()
    }

    fun stopReceiver(stopCurrentMedia: Boolean = true) {
        server.stop()
        if (stopCurrentMedia) {
            stopPlayback()
        }
        progressJob?.cancel()
        progressJob = null
        _state.update { it.copy(running = false) }
    }

    fun setIgnoreAudioFocus(ignore: Boolean) {
        ignoreAudioFocus = ignore
        player?.setAudioAttributes(buildAudioAttributes(), !ignore)
        _state.update { it.copy(ignoreAudioFocus = ignore) }
    }

    fun attachSurface(surface: Surface) {
        attachedSurface = surface
        player?.setVideoSurface(surface)
    }

    fun detachSurface(surface: Surface) {
        if (attachedSurface !== surface) return
        attachedSurface = null
        player?.clearVideoSurface(surface)
    }

    fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            if (p.playbackState == Player.STATE_ENDED) {
                p.seekTo(0L)
            }
            p.play()
        }
        syncStateFromPlayer(p, pushGenaIfChanged = true)
    }

    fun pausePlayback() {
        val p = player ?: return
        if (p.isPlaying) {
            p.pause()
            syncStateFromPlayer(p, pushGenaIfChanged = true)
        }
    }

    fun seekTo(positionMs: Long) {
        val p = player ?: return
        val dur = p.duration.takeIf { it > 0L }
        val clamped = if (dur != null) positionMs.coerceIn(0L, dur) else positionMs.coerceAtLeast(0L)
        p.seekTo(clamped)
        syncStateFromPlayer(p, pushGenaIfChanged = false)
    }

    fun cyclePlaybackSpeed(): Float {
        val cur = _state.value.playbackSpeed
        val next = SPEED_STEPS.firstOrNull { it > cur + 0.05f } ?: SPEED_STEPS.first()
        setSpeed(next)
        return next
    }

    fun setSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 3f)
        player?.playbackParameters = PlaybackParameters(clamped)
        _state.update { it.copy(playbackSpeed = clamped) }
    }

    fun toggleMute() {
        setMuted(!_state.value.muted)
    }

    fun setMuted(muted: Boolean) {
        player?.volume = if (muted) 0f else 1f
        _state.update { it.copy(muted = muted) }
        player?.let { syncStateFromPlayer(it, pushGenaIfChanged = false) }
    }

    fun stopPlayback() {
        currentUri = ""
        currentMeta = ""
        player?.stop()
        player?.clearMediaItems()
        snapshotCache = TopCastDlnaServer.PlaybackSnapshot()
        _state.update {
            it.copy(
                mediaUri = null,
                mediaTitle = "",
                isPlaying = false,
                isBuffering = false,
                positionMs = 0L,
                durationMs = 0L,
                error = null,
            )
        }
        if (lastTransportStateForGena != "STOPPED" || lastUriForGena.isNotEmpty()) {
            lastTransportStateForGena = "STOPPED"
            lastUriForGena = ""
            server.notifyPlaybackStateChanged(snapshotCache)
        }
    }

    fun toPlayerActions(): TopCastPlayerActions = TopCastPlayerActions(
        onAttachSurface = ::attachSurface,
        onDetachSurface = ::detachSurface,
        onTogglePlayPause = ::togglePlayPause,
        onSeekTo = ::seekTo,
        onCycleSpeed = { cyclePlaybackSpeed() },
        onToggleMute = ::toggleMute,
        onStopCast = ::stopPlayback,
    )

    fun destroy() {
        stopReceiver(stopCurrentMedia = true)
        player?.release()
        player = null
        attachedSurface = null
        scope.cancel()
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private fun ensurePlayer(): ExoPlayer {
        player?.let { return it }
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setUserAgent(COMPAT_USER_AGENT)
            .setConnectTimeoutMs(12_000)
            .setReadTimeoutMs(20_000)
        val dataSourceFactory = DefaultDataSource.Factory(appContext, httpFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(dataSourceFactory)
        return ExoPlayer.Builder(appContext)
            .setMediaSourceFactory(mediaSourceFactory)
            .build()
            .apply {
                setAudioAttributes(buildAudioAttributes(), !ignoreAudioFocus)
                volume = if (_state.value.muted) 0f else 1f
                attachedSurface?.let { setVideoSurface(it) }
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        syncStateFromPlayer(this@apply, pushGenaIfChanged = true)
                    }

                    override fun onPlaybackStateChanged(playbackState: Int) {
                        syncStateFromPlayer(this@apply, pushGenaIfChanged = true)
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        if (videoSize.width > 0 && videoSize.height > 0) {
                            _state.update {
                                it.copy(videoWidth = videoSize.width, videoHeight = videoSize.height)
                            }
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        _state.update {
                            it.copy(
                                isPlaying = false,
                                isBuffering = false,
                                error = "视频播放失败（${error.errorCodeName}）",
                            )
                        }
                        syncStateFromPlayer(this@apply, pushGenaIfChanged = true)
                    }
                })
                player = this
            }
    }

    private fun buildAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

    private fun loadAndPlay(uri: String, title: String, metadata: String) {
        val scheme = runCatching { Uri.parse(uri).scheme?.lowercase() }.getOrNull()
        if (scheme != "http" && scheme != "https") {
            _state.update { it.copy(error = "不支持的投屏协议：${scheme ?: "unknown"}") }
            return
        }
        currentUri = uri
        currentMeta = metadata
        val p = ensurePlayer()
        p.setMediaItem(MediaItem.fromUri(uri))
        p.playbackParameters = PlaybackParameters(_state.value.playbackSpeed)
        p.prepare()
        p.play()
        _state.update {
            it.copy(
                mediaUri = uri,
                mediaTitle = title,
                isBuffering = true,
                error = null,
            )
        }
        syncStateFromPlayer(p, pushGenaIfChanged = true)
    }

    private fun startProgressTicker() {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive) {
                player?.let { syncStateFromPlayer(it, pushGenaIfChanged = false) }
                delay(500L)
            }
        }
    }

    private fun syncStateFromPlayer(p: ExoPlayer, pushGenaIfChanged: Boolean) {
        val pos = p.currentPosition.coerceAtLeast(0L)
        val dur = p.duration.takeIf { it > 0L } ?: 0L
        val transport = when {
            currentUri.isBlank() -> "STOPPED"
            p.playbackState == Player.STATE_BUFFERING -> "TRANSITIONING"
            p.isPlaying -> "PLAYING"
            p.playbackState == Player.STATE_ENDED -> "STOPPED"
            else -> "PAUSED_PLAYBACK"
        }
        val nextSnap = TopCastDlnaServer.PlaybackSnapshot(
            uri = currentUri,
            metadata = currentMeta,
            transportState = transport,
            positionMs = pos,
            durationMs = dur,
            muted = p.volume <= 0.01f,
            speed = p.playbackParameters.speed,
        )
        snapshotCache = nextSnap
        _state.update {
            it.copy(
                isPlaying = p.isPlaying,
                isBuffering = p.playbackState == Player.STATE_BUFFERING,
                positionMs = pos,
                durationMs = dur,
                muted = p.volume <= 0.01f,
            )
        }
        if (pushGenaIfChanged && (transport != lastTransportStateForGena || currentUri != lastUriForGena)) {
            lastTransportStateForGena = transport
            lastUriForGena = currentUri
            server.notifyPlaybackStateChanged(nextSnap)
        }
    }

    companion object {
        val SPEED_STEPS = listOf(1.0f, 1.25f, 1.5f, 2.0f)
        private const val COMPAT_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; OneStepTopCast) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
    }
}
