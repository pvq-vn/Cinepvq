package com.pvq.cinepvq.data.player

import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.pvq.cinepvq.data.movie.MovieRepository
import com.pvq.cinepvq.data.settings.SettingsRepository
import com.pvq.cinepvq.data.user.UserSyncRepository
import com.pvq.cinepvq.domain.model.EpisodeItem
import com.pvq.cinepvq.domain.model.EpisodeServer
import com.pvq.cinepvq.domain.model.MovieDetail
import com.pvq.cinepvq.domain.model.StreamSource
import com.pvq.cinepvq.domain.model.StreamType
import com.pvq.cinepvq.features.player.VideoResolution
import com.pvq.cinepvq.features.player.VideoTrackInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Single source of truth for all playback operations and presentation states in Cinepvq.
 *
 * Manages:
 * - A single, persistent ExoPlayer instance that survives navigation and presentation transitions.
 * - Presentation state transitions: HIDDEN, FULL_PORTRAIT, FULL_LANDSCAPE, MINI_IN_APP, SYSTEM_PIP.
 * - Previous presentation state memory to restore exact orientation (portrait -> portrait, landscape -> landscape).
 * - System PiP eligibility determination.
 * - Playback continuity (no stream reloading, position resets, or player re-creation).
 */
@OptIn(UnstableApi::class)
class PlaybackManager(
    private val context: Context,
    private val movieRepository: MovieRepository,
    private val videoSourceRepository: VideoSourceRepository,
    private val userSyncRepository: UserSyncRepository,
    private val settingsRepository: SettingsRepository
) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    // ── Presentation States ──────────────────────────────────────────────────
    private val _presentationState = MutableStateFlow(PlayerPresentationState.HIDDEN)
    val presentationState: StateFlow<PlayerPresentationState> = _presentationState.asStateFlow()

    var previousPresentationState: PlayerPresentationState = PlayerPresentationState.FULL_PORTRAIT
        private set

    var pipPreviousPresentationState: PlayerPresentationState = PlayerPresentationState.FULL_PORTRAIT
        private set

    // ── Playback Metadata ────────────────────────────────────────────────────
    private val _movie = MutableStateFlow<MovieDetail?>(null)
    val movie: StateFlow<MovieDetail?> = _movie.asStateFlow()

    private val _currentEpisode = MutableStateFlow<EpisodeItem?>(null)
    val currentEpisode: StateFlow<EpisodeItem?> = _currentEpisode.asStateFlow()

    private val _availableSources = MutableStateFlow<List<StreamSource>>(emptyList())
    val availableSources: StateFlow<List<StreamSource>> = _availableSources.asStateFlow()

    private val _activeStream = MutableStateFlow<StreamSource?>(null)
    val activeStream: StateFlow<StreamSource?> = _activeStream.asStateFlow()

    private val _isLoadingStream = MutableStateFlow(false)
    val isLoadingStream: StateFlow<Boolean> = _isLoadingStream.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _watchedEpisodes = MutableStateFlow<Set<String>>(emptySet())
    val watchedEpisodes: StateFlow<Set<String>> = _watchedEpisodes.asStateFlow()

    // ── Playback Controls & Progress States ──────────────────────────────────
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _playWhenReady = MutableStateFlow(false)
    val playWhenReady: StateFlow<Boolean> = _playWhenReady.asStateFlow()

    private val _currentPositionMs = MutableStateFlow(0L)
    val currentPositionMs: StateFlow<Long> = _currentPositionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    private val _resolution = MutableStateFlow(VideoResolution.AUTO)
    val resolution: StateFlow<VideoResolution> = _resolution.asStateFlow()

    private val _availableVideoTracks = MutableStateFlow<List<VideoTrackInfo>>(emptyList())
    val availableVideoTracks: StateFlow<List<VideoTrackInfo>> = _availableVideoTracks.asStateFlow()

    private val _servers = MutableStateFlow<List<EpisodeServer>>(emptyList())
    val servers: StateFlow<List<EpisodeServer>> = _servers.asStateFlow()

    private val _selectedServerIndex = MutableStateFlow(0)
    val selectedServerIndex: StateFlow<Int> = _selectedServerIndex.asStateFlow()

    private val _currentSlugFlow = MutableStateFlow("")
    val currentSlugFlow: StateFlow<String> = _currentSlugFlow.asStateFlow()

    private val _isEmbedPlaying = MutableStateFlow(false)
    val isEmbedPlaying: StateFlow<Boolean> = _isEmbedPlaying.asStateFlow()

    val isActivelyPlaying: Boolean
        get() {
            return if (_activeStream.value?.type == StreamType.EMBED) {
                _isEmbedPlaying.value || !userPausedManually
            } else {
                _isPlaying.value
            }
        }

    private val _sniffedEmbedStreamUrl = MutableStateFlow<String?>(null)
    val sniffedEmbedStreamUrl: StateFlow<String?> = _sniffedEmbedStreamUrl.asStateFlow()

    private val _sniffedEmbedHeaders = MutableStateFlow<Map<String, String>>(emptyMap())
    val sniffedEmbedHeaders: StateFlow<Map<String, String>> = _sniffedEmbedHeaders.asStateFlow()

    private val _sniffedEmbedPositionMs = MutableStateFlow<Long>(0L)
    val sniffedEmbedPositionMs: StateFlow<Long> = _sniffedEmbedPositionMs.asStateFlow()

    fun setEmbedPlaying(playing: Boolean) {
        _isEmbedPlaying.value = playing
    }

    fun setSniffedEmbedStream(url: String, headers: Map<String, String> = emptyMap(), positionMs: Long = 0L) {
        if (url.isNotBlank()) {
            _sniffedEmbedStreamUrl.value = url
            if (headers.isNotEmpty()) {
                _sniffedEmbedHeaders.value = headers
            }
            if (positionMs > 0L) {
                _sniffedEmbedPositionMs.value = positionMs
            }
        }
    }

    fun updateEmbedPosition(positionMs: Long) {
        if (positionMs > 0L) {
            _sniffedEmbedPositionMs.value = positionMs
            _currentPositionMs.value = positionMs
        }
    }

    @OptIn(UnstableApi::class)
    fun playSniffedStream(targetPositionMs: Long? = null, url: String? = null) {
        val streamUrl = url ?: _sniffedEmbedStreamUrl.value ?: return
        val pos = targetPositionMs ?: _sniffedEmbedPositionMs.value.takeIf { it > 0L } ?: _currentPositionMs.value

        val headers = _sniffedEmbedHeaders.value.toMutableMap()
        if (!headers.containsKey("User-Agent")) {
            headers["User-Agent"] = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36"
        }
        val activeEmbedUrl = _activeStream.value?.url
        if (!activeEmbedUrl.isNullOrBlank()) {
            if (!headers.containsKey("Referer")) {
                headers["Referer"] = activeEmbedUrl
            }
            if (!headers.containsKey("Origin")) {
                try {
                    val uri = android.net.Uri.parse(activeEmbedUrl)
                    headers["Origin"] = "${uri.scheme}://${uri.host}"
                } catch (_: Exception) {}
            }
        }

        val httpDataSourceFactory = androidx.media3.datasource.DefaultHttpDataSource.Factory()
            .setUserAgent(headers["User-Agent"] ?: "Mozilla/5.0")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(15000)
            .setDefaultRequestProperties(headers)

        val mediaSourceFactory = androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context)
            .setDataSourceFactory(httpDataSourceFactory)

        val mediaItem = MediaItem.Builder()
            .setUri(streamUrl)
            .apply {
                if (streamUrl.contains(".m3u8") || streamUrl.contains("/m3u8")) {
                    setMimeType(MimeTypes.APPLICATION_M3U8)
                }
            }
            .build()

        val mediaSource = mediaSourceFactory.createMediaSource(mediaItem)
        exoPlayer.setMediaSource(mediaSource, pos)
        exoPlayer.playWhenReady = true
        exoPlayer.prepare()
    }

    var cachedEmbedWebView: WebView? = null
        private set

    fun getOrCreateEmbedWebView(context: Context, url: String): Pair<WebView, Boolean> {
        val existing = cachedEmbedWebView
        if (existing != null && existing.tag == url) {
            (existing.parent as? ViewGroup)?.removeView(existing)
            existing.visibility = android.view.View.VISIBLE
            return Pair(existing, false)
        }
        try {
            existing?.stopLoading()
            existing?.loadUrl("about:blank")
            existing?.clearHistory()
            existing?.destroy()
        } catch (_: Exception) {}

        var targetCtx = context
        while (targetCtx is android.content.ContextWrapper && targetCtx !is android.app.Activity) {
            targetCtx = targetCtx.baseContext
        }

        val newWebView = WebView(targetCtx).apply {
            tag = url
        }
        cachedEmbedWebView = newWebView
        return Pair(newWebView, true)
    }

    fun destroyCachedEmbedWebView() {
        try {
            cachedEmbedWebView?.stopLoading()
            cachedEmbedWebView?.loadUrl("about:blank")
            cachedEmbedWebView?.clearHistory()
            cachedEmbedWebView?.destroy()
        } catch (_: Exception) {}
        cachedEmbedWebView = null
    }

    var currentSlug: String = ""
        private set
    var currentEpisodeSlug: String = ""
        private set
    var currentServerName: String? = null
        private set
    var currentEmbedUrl: String? = null
        private set

    var userPausedManually = false
        private set

    private var initialResumePositionMs: Long = 0L
    private var pendingSeekPositionMs: Long? = null
    private var pendingPlayWhenReady: Boolean? = null
    private var playerInitJob: Job? = null
    private var backupResolveJob: Job? = null
    private var prefetchJob: Job? = null
    private var progressTrackingJob: Job? = null
    private var stallWatchdogJob: Job? = null
    private val failedSourceIdsForEpisode = mutableSetOf<String>()
    private val recentRebufferTimestamps = ArrayDeque<Long>()
    private var hasRenderedFirstFrameForStream = false
    @Volatile
    private var isAutoSwitchSourceEnabled = false

    // ── Single Persistent ExoPlayer Instance (Fast Start + Deep Anti-Stutter Cushion) ──
    val trackSelector = DefaultTrackSelector(context).apply {
        parameters = buildUponParameters()
            .setForceHighestSupportedBitrate(false)
            .setExceedVideoConstraintsIfNecessary(true)
            .build()
    }

    private val loadControl = androidx.media3.exoplayer.DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            /* minBufferMs = */ 30_000,
            /* maxBufferMs = */ 75_000,
            /* bufferForPlaybackMs = */ 1_000,
            /* bufferForPlaybackAfterRebufferMs = */ 2_000
        )
        .setBackBuffer(15_000, true)
        .setPrioritizeTimeOverSizeThresholds(true)
        .build()

    val exoPlayer: ExoPlayer = ExoPlayer.Builder(context)
        .setTrackSelector(trackSelector)
        .setLoadControl(loadControl)
        .build().apply {
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                .setUsage(C.USAGE_MEDIA)
                .build()
            setAudioAttributes(audioAttributes, true)
            playWhenReady = false

            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(playing: Boolean) {
                    _isPlaying.value = playing
                    if (playing) {
                        _isBuffering.value = false
                    }
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    _playWhenReady.value = playWhenReady
                }

                override fun onTracksChanged(tracks: Tracks) {
                    val videoTracks = mutableListOf<VideoTrackInfo>()
                    for (groupIndex in 0 until tracks.groups.size) {
                        val group = tracks.groups[groupIndex]
                        if (group.type == C.TRACK_TYPE_VIDEO) {
                            val mediaTrackGroup = group.mediaTrackGroup
                            for (trackIndex in 0 until mediaTrackGroup.length) {
                                val format = mediaTrackGroup.getFormat(trackIndex)
                                val isSelected = group.isTrackSelected(trackIndex)
                                val res = when {
                                    format.height >= 1080 -> VideoResolution.FHD
                                    format.height >= 720 -> VideoResolution.HD
                                    format.height >= 480 -> VideoResolution.SD
                                    format.height in 1..479 -> VideoResolution.LOW
                                    else -> VideoResolution.AUTO
                                }
                                val label = when (res) {
                                    VideoResolution.FHD -> "1080p (FHD)"
                                    VideoResolution.HD -> "720p (HD)"
                                    VideoResolution.SD -> "480p (SD)"
                                    VideoResolution.LOW -> "360p (Tiết kiệm)"
                                    VideoResolution.AUTO -> "Tự động"
                                }
                                videoTracks.add(
                                    VideoTrackInfo(
                                        width = format.width,
                                        height = format.height,
                                        bitrate = format.bitrate,
                                        isSelected = isSelected,
                                        label = label,
                                        resolution = res,
                                        groupIndex = groupIndex,
                                        trackIndex = trackIndex
                                    )
                                )
                            }
                        }
                    }
                    _availableVideoTracks.value = videoTracks
                    if (videoTracks.size <= 1) {
                        applyResolutionToPlayer(VideoResolution.AUTO, videoTracks)
                    } else if (_resolution.value != VideoResolution.AUTO) {
                        applyResolutionToPlayer(_resolution.value, videoTracks)
                    }
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int
                ) {
                    _currentPositionMs.value = currentPosition.coerceAtLeast(0L)
                }

                override fun onPlaybackStateChanged(playbackState: Int) {
                    _isBuffering.value = (playbackState == Player.STATE_BUFFERING)
                    if (playbackState == Player.STATE_BUFFERING) {
                        // Only run automatic rebuffer/stall source switching if explicitly enabled in Settings!
                        if (isAutoSwitchSourceEnabled) {
                            if (hasRenderedFirstFrameForStream && playWhenReady) {
                                val now = System.currentTimeMillis()
                                recentRebufferTimestamps.addLast(now)
                                while (recentRebufferTimestamps.isNotEmpty() && now - recentRebufferTimestamps.first() > 25_000L) {
                                    recentRebufferTimestamps.removeFirst()
                                }
                                if (recentRebufferTimestamps.size >= 3) {
                                    recentRebufferTimestamps.clear()
                                    triggerAutomaticSourceFailover("Đường truyền giật lag liên tục")
                                    return
                                }
                            }
                            if (playWhenReady && _activeStream.value?.type == StreamType.HLS_DIRECT) {
                                startStallWatchdog()
                            }
                        }
                    } else if (playbackState == Player.STATE_READY) {
                        hasRenderedFirstFrameForStream = true
                        stallWatchdogJob?.cancel()
                        _durationMs.value = duration.coerceAtLeast(0L)
                        _currentPositionMs.value = currentPosition.coerceAtLeast(0L)
                    } else if (playbackState == Player.STATE_ENDED) {
                        stallWatchdogJob?.cancel()
                        if (_activeStream.value?.type == StreamType.HLS_DIRECT && duration > 0) {
                            recordProgress(currentEpisodeSlug, duration, duration)
                        }
                        val nextEp = getNextEpisode()
                        if (nextEp != null) {
                            playMovie(
                                slug = currentSlug,
                                episodeSlug = nextEp.slug,
                                serverName = currentServerName,
                                initialEmbedUrl = nextEp.embed,
                                resumePositionMs = 0L
                            )
                        }
                    }
                }

                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    _isBuffering.value = false
                    _isPlaying.value = false
                    stallWatchdogJob?.cancel()
                    val currentSrc = _activeStream.value
                    android.util.Log.e(
                        "PlaybackManager",
                        "ExoPlayer error on source=${currentSrc?.sourceId} (${currentSrc?.displayName}) code=${error.errorCodeName}: ${error.message}",
                        error
                    )
                    if (isAutoSwitchSourceEnabled) {
                        triggerAutomaticSourceFailover(error.message ?: error.errorCodeName)
                    } else {
                        if (currentSrc != null) {
                            failedSourceIdsForEpisode.add(currentSrc.sourceId)
                        }
                        val srcLabel = currentSrc?.displayName?.ifBlank { currentSrc.name } ?: "hiện tại"
                        val friendlyReason = when (error.errorCode) {
                            androidx.media3.common.PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS -> "máy chủ từ chối kết nối"
                            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                            androidx.media3.common.PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "mất kết nối mạng hoặc quá thời gian tải"
                            androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                            androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> "định dạng luồng video không hợp lệ"
                            else -> "nguồn tạm thời không khả dụng"
                        }
                        _errorMessage.value = "Không thể phát $srcLabel ($friendlyReason). Vui lòng thử lại hoặc chuyển nguồn khác."
                    }
                }
            })
        }

    private fun startStallWatchdog() {
        stallWatchdogJob?.cancel()
        val watchedSourceId = _activeStream.value?.sourceId ?: return
        val watchedSlug = currentSlug
        val watchedEp = currentEpisodeSlug
        val timeoutMs = if (hasRenderedFirstFrameForStream) 10_000L else 7_500L
        stallWatchdogJob = scope.launch {
            delay(timeoutMs)
            if (currentSlug == watchedSlug &&
                currentEpisodeSlug == watchedEp &&
                _activeStream.value?.sourceId == watchedSourceId &&
                exoPlayer.playbackState == Player.STATE_BUFFERING &&
                exoPlayer.playWhenReady
            ) {
                triggerAutomaticSourceFailover("Nguồn tải quá chậm (timeout ${timeoutMs / 1000}s)")
            }
        }
    }

    private fun triggerAutomaticSourceFailover(reason: String) {
        val currentSrc = _activeStream.value ?: return
        failedSourceIdsForEpisode.add(currentSrc.sourceId)

        val capturedPos = if (currentSrc.type == StreamType.HLS_DIRECT && exoPlayer.currentPosition > 0L) {
            exoPlayer.currentPosition
        } else {
            _currentPositionMs.value
        }

        val nextHealthy = _availableSources.value.firstOrNull {
            it.isAvailable && it.sourceId !in failedSourceIdsForEpisode && it.sourceId != currentSrc.sourceId
        }
        if (nextHealthy != null) {
            android.util.Log.w("PlaybackManager", "Auto-failover from ${currentSrc.name} -> ${nextHealthy.name} ($reason)")
            pendingPlayWhenReady = !userPausedManually
            _activeStream.value = nextHealthy
            preparePlayerWithStream(nextHealthy, capturedPos)
            return
        }

        // If backup sources haven't finished resolving yet, resolve immediately and switch to fastest healthy source!
        val ep = _currentEpisode.value ?: return
        val m = _movie.value
        val slugSnapshot = currentSlug
        val epSlugSnapshot = currentEpisodeSlug
        val srvSnapshot = currentServerName
        backupResolveJob?.cancel()
        backupResolveJob = scope.launch {
            val epNum = ep.name.filter { it.isDigit() }.toIntOrNull() ?: 1
            val resolved = videoSourceRepository.resolveStreams(
                slug = slugSnapshot,
                title = m?.name,
                episode = epNum,
                episodeSlug = ep.slug,
                serverName = srvSnapshot,
                fallbackM3u8 = VideoSourceRepository.extractDirectM3u8(ep.m3u8Url),
                fallbackEmbed = ep.embed,
                alternateSlugs = m?.alternateSlugs ?: emptyList()
            )
            if (currentSlug != slugSnapshot || currentEpisodeSlug != epSlugSnapshot) return@launch
            if (resolved.isNotEmpty()) {
                _availableSources.value = resolved
                val candidate = resolved.firstOrNull {
                    it.isAvailable && it.sourceId !in failedSourceIdsForEpisode && it.sourceId != currentSrc.sourceId
                }
                if (candidate != null) {
                    android.util.Log.w("PlaybackManager", "Resolved failover -> ${candidate.name} ($reason)")
                    pendingPlayWhenReady = !userPausedManually
                    _activeStream.value = candidate
                    preparePlayerWithStream(candidate, capturedPos)
                } else {
                    _errorMessage.value = "Tất cả nguồn phát cho tập này hiện đang gặp sự cố. Vui lòng thử lại sau."
                }
            } else {
                _errorMessage.value = "Không thể phát luồng video. Vui lòng thử lại hoặc chọn nguồn khác."
            }
        }
    }

    init {
        startProgressTracking()
        scope.launch {
            settingsRepository.playerSettings.collect { s ->
                isAutoSwitchSourceEnabled = s.autoSwitchSource
                if (!s.autoSwitchSource) {
                    stallWatchdogJob?.cancel()
                    recentRebufferTimestamps.clear()
                }
            }
        }
    }

    private fun startProgressTracking() {
        progressTrackingJob?.cancel()
        progressTrackingJob = scope.launch {
            while (isActive) {
                if (_activeStream.value?.type == StreamType.HLS_DIRECT) {
                    _currentPositionMs.value = exoPlayer.currentPosition.coerceAtLeast(0L)
                    if (exoPlayer.duration > 0) {
                        _durationMs.value = exoPlayer.duration.coerceAtLeast(0L)
                    }
                    if (exoPlayer.isPlaying && currentEpisodeSlug.isNotEmpty()) {
                        recordProgress(currentEpisodeSlug, _currentPositionMs.value, _durationMs.value)
                    }
                }
                delay(500)
            }
        }
    }

    val hasActivePlayback: Boolean
        get() = _activeStream.value != null && _presentationState.value != PlayerPresentationState.HIDDEN

    // ── Playback Initialization & Control ────────────────────────────────────
    fun playMovie(
        slug: String,
        episodeSlug: String,
        serverName: String? = null,
        initialEmbedUrl: String? = null,
        resumePositionMs: Long? = null,
        preferredSourceKey: String? = null,
        initialFullscreen: Boolean = false
    ) {
        // Capture previous playback metadata BEFORE mutating currentSlug / currentEpisodeSlug
        val prevSlug = currentSlug
        val prevEpisodeSlug = currentEpisodeSlug
        val prevStreamType = _activeStream.value?.type
        val prevPosMs = if (prevStreamType == StreamType.HLS_DIRECT) exoPlayer.currentPosition.coerceAtLeast(0L) else 0L
        val prevDurMs = if (prevStreamType == StreamType.HLS_DIRECT) exoPlayer.duration.coerceAtLeast(0L) else 0L

        val isSameMovie = (slug == prevSlug && prevSlug.isNotEmpty())
        val isSameEpisode = (episodeSlug == prevEpisodeSlug && prevEpisodeSlug.isNotEmpty())
        val isSameServer = (serverName == null || serverName == currentServerName)
        val hasValidStream = (_activeStream.value != null)

        // Update presentation state if hidden or mini
        val targetPresentation = if (initialFullscreen || previousPresentationState == PlayerPresentationState.FULL_LANDSCAPE) {
            PlayerPresentationState.FULL_LANDSCAPE
        } else {
            PlayerPresentationState.FULL_PORTRAIT
        }

        if (_presentationState.value == PlayerPresentationState.HIDDEN ||
            _presentationState.value == PlayerPresentationState.MINI_IN_APP
        ) {
            _presentationState.value = targetPresentation
            previousPresentationState = targetPresentation
        }

        // If already playing this exact stream, do NOT reload stream, prepare, or reset position!
        if (isSameMovie && isSameEpisode && isSameServer && hasValidStream) {
            return
        }

        // Record progress for PREVIOUS episode BEFORE switching (never leak onto new episode!)
        if (prevStreamType == StreamType.HLS_DIRECT && prevDurMs > 0L && prevPosMs > 0L && prevEpisodeSlug.isNotEmpty()) {
            recordProgress(prevEpisodeSlug, prevPosMs, prevDurMs)
        }

        currentSlug = slug
        _currentSlugFlow.value = slug
        _sniffedEmbedStreamUrl.value = null
        currentEpisodeSlug = episodeSlug
        currentServerName = serverName
        currentEmbedUrl = initialEmbedUrl

        // Reset position UI immediately when moving to a different movie or episode
        if (!isSameMovie || !isSameEpisode) {
            _currentPositionMs.value = (resumePositionMs ?: 0L).coerceAtLeast(0L)
            _durationMs.value = 0L
        }

        playerInitJob?.cancel()
        backupResolveJob?.cancel()
        prefetchJob?.cancel()
        stallWatchdogJob?.cancel()
        failedSourceIdsForEpisode.clear()
        recentRebufferTimestamps.clear()
        hasRenderedFirstFrameForStream = false

        // Fire-and-forget cloud flush on IO so episode switching has ZERO network blocking delay
        if (prevSlug.isNotEmpty()) {
            scope.launch(Dispatchers.IO) {
                try {
                    userSyncRepository.flushWatchProgress(prevSlug)
                } catch (_: Exception) {}
            }
        }

        playerInitJob = scope.launch {
            _errorMessage.value = null

            // 1. Reuse cached MovieDetail when switching episodes of the SAME movie (0ms!)
            val cachedSameMovie = _movie.value?.takeIf { isSameMovie && it.slug == slug }
            val detail = if (cachedSameMovie != null) {
                cachedSameMovie
            } else {
                _isLoadingStream.value = true
                _activeStream.value = null
                val movieRes = movieRepository.getMovieDetail(slug)
                movieRes.getOrNull().also { _movie.value = it }
            }

            // Load watched badges asynchronously (non-blocking), including cross-device synced history progress
            launch(Dispatchers.IO) {
                try {
                    val watchedSet = userSyncRepository.getWatchedEpisodeSlugs(slug).toMutableSet()
                    val hist = userSyncRepository.getHistoryDirect(slug)
                    val histEpSlug = hist?.episodeSlug
                    if (!histEpSlug.isNullOrBlank()) {
                        if (hist.currentTime > 15L) {
                            watchedSet.add(histEpSlug)
                        }
                        val histNum = histEpSlug.filter { it.isDigit() }.toIntOrNull() ?: 0
                        if (histNum in 1..200) {
                            val maxWatched = if (hist.currentTime > 15L) histNum else (histNum - 1)
                            for (i in 1..maxWatched) {
                                watchedSet.add("tap-$i")
                                watchedSet.add("tap-${i.toString().padStart(2, '0')}")
                            }
                        }
                    }
                    _watchedEpisodes.value = watchedSet
                } catch (_: Exception) {}
            }

            val detailServers = detail?.episodes ?: emptyList()
            _servers.value = detailServers

            // 2. Select target server
            val targetServer = if (!serverName.isNullOrBlank()) {
                detailServers.find { it.serverName.equals(serverName, ignoreCase = true) }
                    ?: detailServers.find {
                        val isTm = serverName.contains("Thuyết minh", ignoreCase = true) || serverName.contains("TM", ignoreCase = true)
                        if (isTm) it.serverName.contains("Thuyết minh", ignoreCase = true) || it.serverName.contains("TM", ignoreCase = true)
                        else it.serverName.contains("Vietsub", ignoreCase = true)
                    }
                    ?: detailServers.firstOrNull()
            } else {
                detailServers.firstOrNull()
            }

            val serverIndex = detailServers.indexOf(targetServer).coerceAtLeast(0)
            _selectedServerIndex.value = serverIndex
            val resolvedServerName = targetServer?.serverName ?: serverName
            currentServerName = resolvedServerName

            // 3. Find matching episode
            val serverEpisodes = targetServer?.items ?: emptyList()
            var targetEp = serverEpisodes.find { it.slug == episodeSlug }
            if (targetEp == null) {
                val sourceEp = detail?.episodes?.flatMap { it.items }?.find { it.slug == episodeSlug }
                val targetName = sourceEp?.name ?: episodeSlug
                val targetDigits = targetName.filter { it.isDigit() }
                targetEp = if (targetDigits.isNotEmpty()) {
                    serverEpisodes.find { it.name.filter { c -> c.isDigit() } == targetDigits }
                } else null
            }
            if (targetEp == null) {
                targetEp = serverEpisodes.firstOrNull() ?: EpisodeItem(
                    name = episodeSlug,
                    slug = episodeSlug,
                    embed = initialEmbedUrl ?: ""
                )
            }
            _currentEpisode.value = targetEp
            currentEpisodeSlug = targetEp.slug

            // 4. Determine authoritative resume position for THIS target episode
            initialResumePositionMs = if (resumePositionMs != null) {
                resumePositionMs.coerceAtLeast(0L)
            } else {
                var savedMs = 0L
                val targetSlug = targetEp.slug
                val epProgressSec = userSyncRepository.getEpisodeProgress(slug, targetSlug)
                val epDurationSec = userSyncRepository.getEpisodeDuration(slug, targetSlug)

                if (epProgressSec > 0) {
                    val isNearEnd = epDurationSec > 0 && (epDurationSec - epProgressSec < 15 || (epProgressSec.toFloat() / epDurationSec) >= 0.95f)
                    if (!isNearEnd) {
                        savedMs = epProgressSec * 1000L
                    }
                } else {
                    val history = userSyncRepository.getHistoryDirect(slug)
                    if (history != null && history.episodeSlug == targetSlug && history.currentTime > 0) {
                        val dur = history.duration
                        val isNearEnd = dur > 0 && (dur - history.currentTime < 15 || (history.currentTime.toFloat() / dur) >= 0.95f)
                        if (!isNearEnd) {
                            savedMs = history.currentTime * 1000L
                        }
                    }
                }
                savedMs
            }
            _currentPositionMs.value = initialResumePositionMs

            // 5. Fast Stream Selection (0ms instant start from cache or direct HLS + background multi-source resolution!)
            val epNum = targetEp.name.filter { it.isDigit() }.toIntOrNull() ?: 1
            val effectiveM3u8 = VideoSourceRepository.extractDirectM3u8(targetEp.m3u8Url)
                ?: VideoSourceRepository.extractDirectM3u8(targetEp.embed)
            val effectiveEmbed = targetEp.embed.ifBlank { initialEmbedUrl }

            val effectivePreferredKey = if (!preferredSourceKey.isNullOrBlank() && preferredSourceKey != "auto") {
                preferredSourceKey
            } else {
                try {
                    settingsRepository.playerSettings.first().defaultSource
                } catch (_: Exception) {
                    "auto"
                }
            }

            // Check TTL cache first (instant even for VSMOV / PhimHDCSS / ChoPhim / K20!)
            val altSlugs = detail?.alternateSlugs ?: emptyList()
            val cachedSources = videoSourceRepository.getCachedStreams(
                slug = slug,
                episode = epNum,
                episodeSlug = targetEp.slug,
                serverName = resolvedServerName,
                alternateSlugs = altSlugs
            )

            if (!cachedSources.isNullOrEmpty()) {
                _availableSources.value = cachedSources
                val chosen = selectPreferredSource(cachedSources, effectivePreferredKey)
                if (chosen != null) {
                    _activeStream.value = chosen
                    _isLoadingStream.value = false
                    preparePlayerWithStream(chosen, initialResumePositionMs)
                    scheduleNextEpisodePrefetch(detail, targetEp, resolvedServerName)
                    return@launch
                }
            }

            // Instant 0ms playback when direct ad-free KKPhim1 HLS is available and user is on Auto or KKPhim
            val canStartInstantKkphim = !effectiveM3u8.isNullOrBlank() &&
                (effectivePreferredKey.isBlank() || effectivePreferredKey == "auto" || effectivePreferredKey == "kkphim")

            if (canStartInstantKkphim) {
                val instantSource = VideoSourceRepository.buildInstantKkphimSource(effectiveM3u8!!, resolvedServerName)
                _availableSources.value = listOf(instantSource)
                _activeStream.value = instantSource
                _isLoadingStream.value = false
                preparePlayerWithStream(instantSource, initialResumePositionMs)

                // Wait until ExoPlayer finishes initial startup buffering before firing background source lookup
                // so mobile bandwidth is 100% dedicated to video startup (eliminates stuttering!).
                backupResolveJob = scope.launch {
                    var waitedMs = 0L
                    while (exoPlayer.playbackState != Player.STATE_READY && waitedMs < 3500L) {
                        delay(250L)
                        waitedMs += 250L
                    }
                    delay(800L)
                    if (currentSlug != slug || currentEpisodeSlug != targetEp.slug) return@launch
                    val fullSources = videoSourceRepository.resolveStreams(
                        slug = slug,
                        title = detail?.name,
                        episode = epNum,
                        episodeSlug = targetEp.slug,
                        serverName = resolvedServerName,
                        fallbackM3u8 = effectiveM3u8,
                        fallbackEmbed = effectiveEmbed,
                        alternateSlugs = altSlugs
                    )
                    if (currentSlug == slug && currentEpisodeSlug == targetEp.slug && fullSources.isNotEmpty()) {
                        _availableSources.value = fullSources
                    }
                }
                scheduleNextEpisodePrefetch(detail, targetEp, resolvedServerName)
                return@launch
            }

            // Otherwise resolve all sources in parallel (fast ~1.5-3s)
            _isLoadingStream.value = true
            _activeStream.value = null

            val sources = videoSourceRepository.resolveStreams(
                slug = slug,
                title = detail?.name,
                episode = epNum,
                episodeSlug = targetEp.slug,
                serverName = resolvedServerName,
                fallbackM3u8 = effectiveM3u8,
                fallbackEmbed = effectiveEmbed,
                alternateSlugs = altSlugs
            )

            _availableSources.value = sources
            val chosen = selectPreferredSource(sources, effectivePreferredKey)

            if (chosen != null) {
                _activeStream.value = chosen
                preparePlayerWithStream(chosen, initialResumePositionMs)
                scheduleNextEpisodePrefetch(detail, targetEp, resolvedServerName)
            } else {
                _errorMessage.value = "Không tìm thấy nguồn phát khả dụng cho tập này"
            }

            _isLoadingStream.value = false
        }
    }

    private fun selectPreferredSource(
        sources: List<StreamSource>,
        preferredKey: String?
    ): StreamSource? {
        val preferredMatch = if (!preferredKey.isNullOrBlank() && preferredKey != "auto") {
            sources.firstOrNull { it.isAvailable && matchSource(it, preferredKey) }
        } else {
            sources.firstOrNull { it.isAvailable && it.sourceId == "kkphim" }
        }
        return preferredMatch ?: sources.firstOrNull { it.isAvailable }
    }

    private fun scheduleNextEpisodePrefetch(
        detail: MovieDetail?,
        currentEp: EpisodeItem,
        serverName: String?
    ) {
        prefetchJob?.cancel()
        val movieDetail = detail ?: return
        val nextEp = getNextEpisode() ?: return
        val nextEpNum = nextEp.name.filter { it.isDigit() }.toIntOrNull()
            ?: ((currentEp.name.filter { it.isDigit() }.toIntOrNull() ?: 1) + 1)
        val nextM3u8 = VideoSourceRepository.extractDirectM3u8(nextEp.m3u8Url)
            ?: VideoSourceRepository.extractDirectM3u8(nextEp.embed)

        prefetchJob = scope.launch(Dispatchers.IO) {
            delay(12_000L)
            videoSourceRepository.prefetchStreams(
                slug = movieDetail.slug,
                title = movieDetail.name,
                episode = nextEpNum,
                serverName = serverName,
                episodeSlug = nextEp.slug,
                fallbackM3u8 = nextM3u8,
                fallbackEmbed = nextEp.embed,
                alternateSlugs = movieDetail.alternateSlugs
            )
        }
    }

    private fun preparePlayerWithStream(stream: StreamSource, targetPosMs: Long) {
        stallWatchdogJob?.cancel()
        recentRebufferTimestamps.clear()
        hasRenderedFirstFrameForStream = false
        _errorMessage.value = null

        if (stream.type == StreamType.HLS_DIRECT) {
            _isBuffering.value = true
            // Always reset ExoPlayer cleanly before attaching a new stream (prevents stuck IDLE/error state)
            exoPlayer.stop()
            exoPlayer.clearMediaItems()

            val targetUrl = stream.rawUrl?.ifBlank { null } ?: stream.url
            val isPhimHdcssFhdc = targetUrl.contains("phimhdc.com/embed/", ignoreCase = true)
            val isVsmovStream = stream.name.equals("VSMOV", ignoreCase = true) ||
                targetUrl.contains("streamvsmov.com", ignoreCase = true) ||
                targetUrl.contains("vsmov.com", ignoreCase = true)

            val smartFactory = SmartHlsDataSourceFactory(
                defaultHeaders = stream.headers,
                stripAds = true,
                stripPng = stream.stripPng || isPhimHdcssFhdc || isVsmovStream,
                okHttpClient = com.pvq.cinepvq.CinepvqApp.instance.networkModule.mediaOkHttpClient
            )

            val validSubs = stream.subtitles.mapNotNull { sub ->
                val subUrl = (sub.rawUrl?.ifBlank { null } ?: sub.url).trim()
                if (subUrl.startsWith("http://") || subUrl.startsWith("https://")) {
                    sub to subUrl
                } else null
            }
            val subtitleConfigs = validSubs.mapIndexed { idx, (sub, subUrl) ->
                val isVietnamese = sub.lang.equals("vi", ignoreCase = true)
                MediaItem.SubtitleConfiguration.Builder(android.net.Uri.parse(subUrl))
                    .setMimeType(MimeTypes.TEXT_VTT)
                    .setLanguage(sub.lang)
                    .setLabel(sub.label)
                    .setSelectionFlags(
                        if (isVietnamese || (idx == 0 && validSubs.none { it.first.lang.equals("vi", ignoreCase = true) })) {
                            C.SELECTION_FLAG_DEFAULT
                        } else 0
                    )
                    .build()
            }

            val isHlsUrl = targetUrl.contains(".m3u8", ignoreCase = true) ||
                targetUrl.contains("/m3u8", ignoreCase = true) ||
                targetUrl.contains("hls-proxy", ignoreCase = true) ||
                isPhimHdcssFhdc

            val loadErrorPolicy = androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy(3)

            val mediaSource = if (isHlsUrl && subtitleConfigs.isEmpty()) {
                val baseHlsItem = MediaItem.Builder()
                    .setUri(targetUrl)
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build()
                androidx.media3.exoplayer.hls.HlsMediaSource.Factory(smartFactory)
                    .setAllowChunklessPreparation(true)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
                    .createMediaSource(baseHlsItem)
            } else {
                // Media3 1.5+ DefaultMediaSourceFactory delegates APPLICATION_M3U8 to HlsMediaSource
                // AND transcodes external WebVTT subtitles during extraction (SubtitleExtractor ->
                // application/x-media3-cues) with suppressPrepareError=true so TextRenderer never
                // throws IllegalStateException and broken subtitles never kill video playback!
                val mediaItem = MediaItem.Builder()
                    .setUri(targetUrl)
                    .apply {
                        if (isHlsUrl) {
                            setMimeType(MimeTypes.APPLICATION_M3U8)
                        }
                        if (subtitleConfigs.isNotEmpty()) {
                            setSubtitleConfigurations(subtitleConfigs)
                        }
                    }
                    .build()
                androidx.media3.exoplayer.source.DefaultMediaSourceFactory(context)
                    .setDataSourceFactory(smartFactory)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
                    .createMediaSource(mediaItem)
            }

            val shouldPlay = pendingPlayWhenReady ?: (!userPausedManually)
            pendingPlayWhenReady = null

            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setPreferredTextLanguage("vi")
                .build()

            exoPlayer.setMediaSource(mediaSource, targetPosMs.coerceAtLeast(0L))
            exoPlayer.playWhenReady = shouldPlay
            exoPlayer.prepare()
        } else {
            // Embed mode: stop ExoPlayer to free up hardware codecs
            _isBuffering.value = false
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
        }
    }

    private fun matchSource(source: StreamSource, preferredKey: String): Boolean {
        if (!source.isAvailable) return false
        val key = preferredKey.lowercase().trim()
        if (key == "auto" || key.isEmpty()) return true
        val id = source.sourceId.lowercase()
        val name = source.name.lowercase()
        val displayName = source.displayName.lowercase()

        return when (key) {
            "k20" -> id.contains("k20") || name.contains("k20") || displayName.contains("k20")
            "kkphim" -> id.contains("kkphim") || name.contains("kkphim") || displayName.contains("kkphim")
            "vsmov" -> id.contains("vsmov") || name.contains("vsmov") || displayName.contains("vsmov")
            "phimhdcss" -> id.contains("phimhdcss") || name.contains("phimhdcss") || displayName.contains("phimhdcss")
            "chophim" -> id.contains("chophim") || name.contains("chophim") || displayName.contains("chophim")
            "nguonc" -> id.contains("nguonc") || name.contains("nguonc") || id.contains("embed_fallback") || name.contains("streamc") || displayName.contains("nguonc")
            else -> id.contains(key) || name.contains(key) || displayName.contains(key)
        }
    }

    fun switchStream(source: StreamSource) {
        val prev = _activeStream.value
        val wasErrored = _errorMessage.value != null || exoPlayer.playerError != null
        if (source.sourceId == prev?.sourceId && !wasErrored) return

        val capturedPos = if (prev?.type == StreamType.HLS_DIRECT && exoPlayer.currentPosition > 0L) {
            exoPlayer.currentPosition
        } else {
            _currentPositionMs.value
        }
        val wasPlaying = if (wasErrored) {
            true
        } else if (prev?.type == StreamType.HLS_DIRECT) {
            if (exoPlayer.playbackState == Player.STATE_READY) exoPlayer.isPlaying else !userPausedManually
        } else {
            !userPausedManually
        }

        if (prev?.type == StreamType.HLS_DIRECT && exoPlayer.duration > 0 && capturedPos > 0) {
            recordProgress(currentEpisodeSlug, capturedPos, exoPlayer.duration)
        }

        _errorMessage.value = null
        if (wasErrored) userPausedManually = false
        pendingPlayWhenReady = wasPlaying
        _activeStream.value = source
        preparePlayerWithStream(source, capturedPos)
    }

    fun retryCurrentStream() {
        val current = _activeStream.value
        if (current != null) {
            val capturedPos = if (current.type == StreamType.HLS_DIRECT && exoPlayer.currentPosition > 0L) {
                exoPlayer.currentPosition
            } else {
                _currentPositionMs.value
            }
            failedSourceIdsForEpisode.remove(current.sourceId)
            _errorMessage.value = null
            userPausedManually = false
            pendingPlayWhenReady = true
            preparePlayerWithStream(current, capturedPos)
        } else if (currentSlug.isNotBlank() && currentEpisodeSlug.isNotBlank()) {
            playMovie(
                slug = currentSlug,
                episodeSlug = currentEpisodeSlug,
                serverName = currentServerName,
                initialEmbedUrl = currentEmbedUrl,
                resumePositionMs = _currentPositionMs.value
            )
        }
    }

    fun getNextAlternativeSource(): StreamSource? {
        val currentId = _activeStream.value?.sourceId
        val sources = _availableSources.value.filter { it.isAvailable && it.sourceId != currentId }
        return sources.firstOrNull { it.sourceId !in failedSourceIdsForEpisode } ?: sources.firstOrNull()
    }

    fun switchToNextHealthySource(): Boolean {
        val next = getNextAlternativeSource() ?: return false
        switchStream(next)
        return true
    }

    fun selectServer(index: Int) {
        val serverList = _servers.value
        val newServer = serverList.getOrNull(index) ?: return
        _selectedServerIndex.value = index
        currentServerName = newServer.serverName

        val currentEp = _currentEpisode.value
        val targetDigits = currentEp?.name?.filter { it.isDigit() } ?: ""
        val matchingEp = newServer.items.find { it.slug == currentEpisodeSlug }
            ?: if (targetDigits.isNotEmpty()) newServer.items.find { it.name.filter { c -> c.isDigit() } == targetDigits } else null
            ?: newServer.items.firstOrNull()

        if (matchingEp != null) {
            playMovie(
                slug = currentSlug,
                episodeSlug = matchingEp.slug,
                serverName = newServer.serverName,
                initialEmbedUrl = matchingEp.embed,
                resumePositionMs = if (exoPlayer.currentPosition > 0L) exoPlayer.currentPosition else _currentPositionMs.value
            )
        }
    }

    // ── Presentation Transitions ─────────────────────────────────────────────
    fun minimize() {
        if (_presentationState.value == PlayerPresentationState.FULL_PORTRAIT ||
            _presentationState.value == PlayerPresentationState.FULL_LANDSCAPE
        ) {
            previousPresentationState = _presentationState.value
        }
        if (_activeStream.value?.type == StreamType.EMBED) {
            try {
                cachedEmbedWebView?.evaluateJavascript(
                    "(function() { try { var v = document.querySelector('video'); return v ? v.currentTime : -1; } catch(e) { return -1; } })()"
                ) { res ->
                    val sec = res?.replace("\"", "")?.toDoubleOrNull()
                    if (sec != null && sec > 0) {
                        _sniffedEmbedPositionMs.value = (sec * 1000).toLong()
                        _currentPositionMs.value = (sec * 1000).toLong()
                    }
                }
            } catch (_: Exception) {}
        }
        _presentationState.value = PlayerPresentationState.MINI_IN_APP
    }

    fun expand(): PlayerPresentationState {
        val target = if (previousPresentationState == PlayerPresentationState.FULL_LANDSCAPE) {
            PlayerPresentationState.FULL_LANDSCAPE
        } else {
            PlayerPresentationState.FULL_PORTRAIT
        }
        _presentationState.value = target
        return target
    }

    fun setPresentation(state: PlayerPresentationState) {
        if (state == PlayerPresentationState.FULL_PORTRAIT || state == PlayerPresentationState.FULL_LANDSCAPE) {
            previousPresentationState = state
        }
        _presentationState.value = state
    }

    fun closePlayback() {
        if (_activeStream.value?.type == StreamType.HLS_DIRECT && exoPlayer.duration > 0 && exoPlayer.currentPosition > 0) {
            recordProgress(currentEpisodeSlug, exoPlayer.currentPosition, exoPlayer.duration)
        }
        playerInitJob?.cancel()
        backupResolveJob?.cancel()
        prefetchJob?.cancel()
        stallWatchdogJob?.cancel()
        failedSourceIdsForEpisode.clear()
        recentRebufferTimestamps.clear()
        hasRenderedFirstFrameForStream = false
        userPausedManually = true
        exoPlayer.pause()
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        _activeStream.value = null
        _sniffedEmbedStreamUrl.value = null
        _sniffedEmbedHeaders.value = emptyMap()
        _sniffedEmbedPositionMs.value = 0L
        _isEmbedPlaying.value = false
        destroyCachedEmbedWebView()
        _currentEpisode.value = null
        _movie.value = null
        currentSlug = ""
        _currentSlugFlow.value = ""
        currentEpisodeSlug = ""
        currentServerName = null
        currentEmbedUrl = null
        _currentPositionMs.value = 0L
        _durationMs.value = 0L
        _presentationState.value = PlayerPresentationState.HIDDEN
        previousPresentationState = PlayerPresentationState.FULL_PORTRAIT
        pipPreviousPresentationState = PlayerPresentationState.FULL_PORTRAIT
    }

    fun setEmbedPlayingState(play: Boolean) {
        _isEmbedPlaying.value = play
        userPausedManually = !play
        val wv = cachedEmbedWebView ?: return
        val js = """
            (function() {
                var play = $play;
                function controlVideo(doc) {
                    try {
                        var vids = doc.querySelectorAll('video');
                        for (var i = 0; i < vids.length; i++) {
                            var v = vids[i];
                            if (play) {
                                var p = v.play();
                                if (p && p.catch) p.catch(function(e) {});
                            } else {
                                v.pause();
                            }
                            return true;
                        }
                    } catch(e) {}
                    return false;
                }
                if (controlVideo(document)) return;
                var iframes = document.querySelectorAll('iframe');
                for (var f = 0; f < iframes.length; f++) {
                    try {
                        var idoc = iframes[f].contentDocument || iframes[f].contentWindow.document;
                        if (idoc && controlVideo(idoc)) return;
                    } catch(e) {}
                }
                var playBtns = document.querySelectorAll('.jw-icon-playback, .art-state, [aria-label*="Play"], [aria-label*="Pause"], [aria-label*="play"], [aria-label*="pause"], .vjs-play-control');
                for (var b = 0; b < playBtns.length; b++) {
                    try { playBtns[b].click(); return; } catch(e) {}
                }
            })();
        """.trimIndent()
        wv.evaluateJavascript(js, null)
    }

    fun pause() {
        if (_activeStream.value?.type == StreamType.EMBED) {
            setEmbedPlayingState(false)
        } else {
            exoPlayer.pause()
        }
        userPausedManually = true
    }

    fun play() {
        if (_activeStream.value?.type == StreamType.EMBED) {
            setEmbedPlayingState(true)
        } else {
            val needsReprepare = _errorMessage.value != null ||
                exoPlayer.playerError != null ||
                exoPlayer.playbackState == Player.STATE_IDLE
            if (needsReprepare && _activeStream.value != null) {
                retryCurrentStream()
                return
            }
            if (exoPlayer.playbackState == Player.STATE_ENDED) {
                exoPlayer.seekTo(0L)
            }
            exoPlayer.play()
        }
        userPausedManually = false
    }

    fun togglePlayPause() {
        if (_activeStream.value?.type == StreamType.EMBED) {
            val shouldPlay = !_isEmbedPlaying.value
            setEmbedPlayingState(shouldPlay)
        } else {
            if (exoPlayer.isPlaying) {
                pause()
            } else {
                play()
            }
        }
    }

    fun seekTo(posMs: Long) {
        _currentPositionMs.value = posMs
        exoPlayer.seekTo(posMs)
    }

    fun setPlaybackSpeed(speed: Float) {
        _playbackSpeed.value = speed
        exoPlayer.setPlaybackSpeed(speed)
    }

    fun setResolution(res: VideoResolution) {
        _resolution.value = res
        applyResolutionToPlayer(res, _availableVideoTracks.value)
    }

    private fun applyResolutionToPlayer(res: VideoResolution, tracks: List<VideoTrackInfo>) {
        if (res == VideoResolution.AUTO || tracks.size <= 1) {
            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                .buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .setMaxVideoSize(Int.MAX_VALUE, Int.MAX_VALUE)
                .build()
        } else {
            val matchingTrack = tracks.find { it.resolution == res }
            if (matchingTrack != null) {
                val group = exoPlayer.currentTracks.groups.getOrNull(matchingTrack.groupIndex)?.mediaTrackGroup
                if (group != null) {
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                        .buildUpon()
                        .setOverrideForType(
                            TrackSelectionOverride(group, listOf(matchingTrack.trackIndex))
                        )
                        .build()
                }
            } else {
                val maxH = res.maxLines
                val maxW = if (maxH == Int.MAX_VALUE) Int.MAX_VALUE else (maxH * 16) / 9
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                    .buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .setMaxVideoSize(maxW, maxH)
                    .build()
            }
        }
    }

    fun getNextEpisode(): EpisodeItem? {
        val detail = _movie.value ?: return null
        val currentEp = _currentEpisode.value ?: return null
        val server = detail.episodes.firstOrNull { it.items.any { item -> item.slug == currentEp.slug } }
            ?: detail.episodes.firstOrNull() ?: return null
        val currentIndex = server.items.indexOfFirst { it.slug == currentEp.slug }
        if (currentIndex != -1 && currentIndex < server.items.size - 1) {
            return server.items[currentIndex + 1]
        }
        return null
    }

    fun getPreviousEpisode(): EpisodeItem? {
        val detail = _movie.value ?: return null
        val currentEp = _currentEpisode.value ?: return null
        val server = detail.episodes.firstOrNull { it.items.any { item -> item.slug == currentEp.slug } }
            ?: detail.episodes.firstOrNull() ?: return null
        val currentIndex = server.items.indexOfFirst { it.slug == currentEp.slug }
        if (currentIndex > 0) {
            return server.items[currentIndex - 1]
        }
        return null
    }

    fun playNext() {
        val nextEp = getNextEpisode() ?: return
        playMovie(
            slug = currentSlug,
            episodeSlug = nextEp.slug,
            serverName = currentServerName,
            initialEmbedUrl = nextEp.embed,
            resumePositionMs = 0L
        )
    }

    fun playPrevious() {
        val prevEp = getPreviousEpisode() ?: return
        playMovie(
            slug = currentSlug,
            episodeSlug = prevEp.slug,
            serverName = currentServerName,
            initialEmbedUrl = prevEp.embed,
            resumePositionMs = 0L
        )
    }

    fun recordProgress(forEpisodeSlug: String, currentMs: Long, durationMs: Long) {
        val m = _movie.value ?: return
        if (forEpisodeSlug.isBlank()) return
        val ep = _currentEpisode.value?.takeIf { it.slug == forEpisodeSlug }
            ?: m.episodes.asSequence().flatMap { it.items.asSequence() }.firstOrNull { it.slug == forEpisodeSlug }
            ?: return

        val currentSec = currentMs / 1000L
        val durationSec = durationMs / 1000L
        if (currentSec <= 0) return

        if (currentSec > 15L && !_watchedEpisodes.value.contains(forEpisodeSlug)) {
            _watchedEpisodes.value = _watchedEpisodes.value + forEpisodeSlug
        }

        scope.launch {
            userSyncRepository.recordWatchProgress(
                movieSlug = m.slug,
                movieName = m.name,
                originalName = m.originalName,
                thumbUrl = m.thumbUrl,
                episodeSlug = ep.slug,
                episodeName = ep.displayName,
                currentTime = currentSec,
                duration = durationSec
            )
        }
    }

    // ── System PiP Support ───────────────────────────────────────────────────
    fun shouldEnterPip(): Boolean {
        val stream = _activeStream.value
        val isCurrentlyPlaying = if (stream?.type == StreamType.EMBED) {
            !userPausedManually
        } else {
            exoPlayer.isPlaying
        }
        val isEligiblePresentation = _presentationState.value in listOf(
            PlayerPresentationState.FULL_PORTRAIT,
            PlayerPresentationState.FULL_LANDSCAPE,
            PlayerPresentationState.MINI_IN_APP
        )
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val isScreenOn = powerManager?.isInteractive ?: true
        return hasActivePlayback && isCurrentlyPlaying && isEligiblePresentation && isScreenOn
    }

    fun enterPip() {
        if (_presentationState.value != PlayerPresentationState.SYSTEM_PIP) {
            pipPreviousPresentationState = _presentationState.value
            _presentationState.value = PlayerPresentationState.SYSTEM_PIP
        }
    }

    fun restoreFromPip(): PlayerPresentationState {
        val target = if (pipPreviousPresentationState == PlayerPresentationState.SYSTEM_PIP) {
            previousPresentationState
        } else {
            pipPreviousPresentationState
        }
        _presentationState.value = target
        return target
    }

    fun onPipModeChanged(isInPip: Boolean) {
        if (isInPip) {
            enterPip()
        } else {
            restoreFromPip()
        }
    }
}
