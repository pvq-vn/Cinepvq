package com.pvq.cinepvq

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.pvq.cinepvq.features.auth.AuthScreen
import com.pvq.cinepvq.features.detail.MovieDetailScreen
import com.pvq.cinepvq.features.favorites.FavoritesScreen
import com.pvq.cinepvq.features.history.HistoryScreen
import com.pvq.cinepvq.features.home.HomeScreen
import com.pvq.cinepvq.features.library.LibraryScreen
import com.pvq.cinepvq.features.navigation.CinepvqBottomNavBar
import com.pvq.cinepvq.features.navigation.Screen
import com.pvq.cinepvq.features.navigation.navigateToTab
import com.pvq.cinepvq.features.player.PlayerScreen
import com.pvq.cinepvq.features.profile.ProfileScreen
import com.pvq.cinepvq.features.search.SearchScreen
import com.pvq.cinepvq.features.section.SectionDetailScreen
import com.pvq.cinepvq.core.designsystem.components.UpdateDialog
import com.pvq.cinepvq.core.update.UpdateUiState
import com.pvq.cinepvq.features.admin.AdminScreen
import com.pvq.cinepvq.features.settings.SettingsScreen
import com.pvq.cinepvq.features.trending.TrendingScreen
import com.pvq.cinepvq.ui.theme.CinepvqBackground
import com.pvq.cinepvq.ui.theme.CinepvqTheme
import java.net.URLDecoder

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.media3.ui.PlayerView
import com.pvq.cinepvq.data.player.PlayerPresentationState
import com.pvq.cinepvq.domain.model.StreamType
import com.pvq.cinepvq.features.player.InAppMiniPlayer
import com.pvq.cinepvq.features.player.embed.EmbedPlayerView
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class MainActivity : ComponentActivity() {

    companion object {
        const val ACTION_PIP_PREV = "com.pvq.cinepvq.PIP_ACTION_PREV"
        const val ACTION_PIP_PLAY_PAUSE = "com.pvq.cinepvq.PIP_ACTION_PLAY_PAUSE"
        const val ACTION_PIP_NEXT = "com.pvq.cinepvq.PIP_ACTION_NEXT"
        const val ACTION_PIP_CLOSE = "com.pvq.cinepvq.PIP_ACTION_CLOSE"
        const val ACTION_ENTER_PIP = "com.pvq.cinepvq.ACTION_ENTER_PIP"
        const val ACTION_MINIMIZE = "com.pvq.cinepvq.ACTION_MINIMIZE"
        const val ACTION_EXPAND = "com.pvq.cinepvq.ACTION_EXPAND"
    }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val pm = CinepvqApp.instance.playbackManager
            when (intent?.action) {
                ACTION_PIP_PREV -> pm.playPrevious()
                ACTION_PIP_PLAY_PAUSE -> pm.togglePlayPause()
                ACTION_PIP_NEXT -> pm.playNext()
                ACTION_PIP_CLOSE -> {
                    pm.closePlayback()
                    finish()
                }
                ACTION_ENTER_PIP -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        val shouldEnter = pm.shouldEnterPip()
                        android.util.Log.d("Cinepvq", "ACTION_ENTER_PIP received, shouldEnter=$shouldEnter, state=${pm.presentationState.value}, isPlaying=${pm.isPlaying.value}")
                        if (shouldEnter) {
                            updatePipParams()
                            val builder = PictureInPictureParams.Builder()
                                .setAspectRatio(Rational(16, 9))
                            try {
                                val result = enterPictureInPictureMode(builder.build())
                                android.util.Log.d("Cinepvq", "ACTION_ENTER_PIP enterPictureInPictureMode result=$result")
                            } catch (e: Exception) {
                                android.util.Log.e("Cinepvq", "ACTION_ENTER_PIP error", e)
                            }
                        }
                    }
                }
                ACTION_MINIMIZE -> {
                    android.util.Log.d("Cinepvq", "ACTION_MINIMIZE: state before=${pm.presentationState.value}")
                    pm.minimize()
                    requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    onBackPressedDispatcher.onBackPressed()
                    android.util.Log.d("Cinepvq", "ACTION_MINIMIZE: state after=${pm.presentationState.value}")
                }
                ACTION_EXPAND -> {
                    val restoredState = pm.expand()
                    android.util.Log.d("Cinepvq", "ACTION_EXPAND: restoredState=$restoredState")
                    requestedOrientation = if (restoredState == PlayerPresentationState.FULL_LANDSCAPE) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                }
            }
            if (intent?.action != ACTION_PIP_CLOSE) {
                updatePipParams()
            }
        }
    }

    private val screenOffReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                val pm = CinepvqApp.instance.playbackManager
                pm.pause()
            }
        }
    }

    private val externalRoute = MutableStateFlow<String?>(null)
    private var shouldScanUpdateOnStart = true

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val route = intent.getStringExtra("route")
        if (!route.isNullOrBlank()) {
            externalRoute.value = route
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val startRoute = intent.getStringExtra("route") ?: Screen.Home.route
        val qaFullscreen = intent.getBooleanExtra("qa_fullscreen", false)
        val qaControls = intent.getBooleanExtra("qa_controls", false)
        val qaComments = intent.getBooleanExtra("qa_comments", false)
        val qaBrightness = intent.getFloatExtra("qa_brightness", -1f)
        val qaVolume = intent.getFloatExtra("qa_volume", -1f)
        val qaSeek = intent.getLongExtra("qa_seek", -1L)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        // Register PiP action broadcast receiver
        val filter = IntentFilter().apply {
            addAction(ACTION_PIP_PREV)
            addAction(ACTION_PIP_PLAY_PAUSE)
            addAction(ACTION_PIP_NEXT)
            addAction(ACTION_PIP_CLOSE)
            addAction(ACTION_ENTER_PIP)
            addAction(ACTION_MINIMIZE)
            addAction(ACTION_EXPAND)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(pipReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(pipReceiver, filter)
        }
        registerReceiver(screenOffReceiver, IntentFilter(Intent.ACTION_SCREEN_OFF))

        // Dynamically monitor playback states to update PiP parameters & auto-enter eligibility
        lifecycleScope.launch {
            val pm = CinepvqApp.instance.playbackManager
            launch {
                pm.isPlaying.collect {
                    updatePipParams()
                }
            }
            launch {
                pm.currentEpisode.collect {
                    updatePipParams()
                }
            }
            launch {
                pm.presentationState.collect {
                    updatePipParams()
                }
            }
        }

        if (savedInstanceState == null) {
            CinepvqApp.instance.updateManager.resetSessionDismissal()
            shouldScanUpdateOnStart = true
        } else {
            shouldScanUpdateOnStart = false
        }

        enableEdgeToEdge()
        setContent {
            CinepvqTheme {
                CinepvqAppRoot(
                    startRoute = startRoute,
                    externalRoute = externalRoute,
                    qaFullscreen = qaFullscreen,
                    qaControls = qaControls,
                    qaComments = qaComments,
                    qaBrightness = qaBrightness,
                    qaVolume = qaVolume,
                    qaSeek = qaSeek
                )
            }
        }
    }

    fun updatePipParams() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val pm = CinepvqApp.instance.playbackManager
            val isPlaying = if (pm.activeStream.value?.type == StreamType.EMBED) {
                pm.isEmbedPlaying.value || !pm.userPausedManually
            } else {
                pm.isPlaying.value
            }
            val hasPrev = pm.getPreviousEpisode() != null
            val hasNext = pm.getNextEpisode() != null
            val shouldEnter = pm.shouldEnterPip()

            val actions = mutableListOf<RemoteAction>()

            // 1. Previous Episode
            val prevIntent = PendingIntent.getBroadcast(
                this,
                101,
                Intent(ACTION_PIP_PREV).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val prevAction = RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_previous),
                "Tập trước",
                "Tập trước",
                prevIntent
            ).apply { isEnabled = hasPrev }
            actions.add(prevAction)

            // 2. Play / Pause
            val playPauseIntent = PendingIntent.getBroadcast(
                this,
                102,
                Intent(ACTION_PIP_PLAY_PAUSE).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val playPauseIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
            val playPauseTitle = if (isPlaying) "Tạm dừng" else "Phát"
            val playPauseAction = RemoteAction(
                Icon.createWithResource(this, playPauseIcon),
                playPauseTitle,
                playPauseTitle,
                playPauseIntent
            ).apply { isEnabled = true }
            actions.add(playPauseAction)

            // 3. Next Episode
            val nextIntent = PendingIntent.getBroadcast(
                this,
                103,
                Intent(ACTION_PIP_NEXT).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val nextAction = RemoteAction(
                Icon.createWithResource(this, android.R.drawable.ic_media_next),
                "Tập tiếp theo",
                "Tập tiếp theo",
                nextIntent
            ).apply { isEnabled = hasNext }
            actions.add(nextAction)

            val builder = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .setActions(actions)

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.setAutoEnterEnabled(shouldEnter)
                val closeIntent = PendingIntent.getBroadcast(
                    this,
                    104,
                    Intent(ACTION_PIP_CLOSE).setPackage(packageName),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                val closeAction = RemoteAction(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel),
                    "Đóng",
                    "Đóng",
                    closeIntent
                )
                builder.setCloseAction(closeAction)
            }

            try {
                setPictureInPictureParams(builder.build())
                android.util.Log.d("Cinepvq", "setPictureInPictureParams success: autoEnter=$shouldEnter, isPlaying=$isPlaying")
            } catch (e: Exception) {
                android.util.Log.e("Cinepvq", "setPictureInPictureParams error", e)
            }
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val pm = CinepvqApp.instance.playbackManager
            val shouldEnter = pm.shouldEnterPip()
            android.util.Log.d("Cinepvq", "onUserLeaveHint: isInPip=$isInPictureInPictureMode, shouldEnter=$shouldEnter, isPlaying=${pm.isPlaying.value}, state=${pm.presentationState.value}")
            if (!isInPictureInPictureMode && shouldEnter) {
                updatePipParams()
                val builder = PictureInPictureParams.Builder()
                    .setAspectRatio(Rational(16, 9))
                try {
                    val result = enterPictureInPictureMode(builder.build())
                    android.util.Log.d("Cinepvq", "onUserLeaveHint enterPictureInPictureMode result=$result")
                } catch (e: Exception) {
                    android.util.Log.e("Cinepvq", "onUserLeaveHint enterPictureInPictureMode error", e)
                }
            }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        val pm = CinepvqApp.instance.playbackManager
        android.util.Log.d("Cinepvq", "onPictureInPictureModeChanged: isInPip=$isInPictureInPictureMode, lifecycleState=${lifecycle.currentState}")
        if (isInPictureInPictureMode) {
            pm.onPipModeChanged(true)
        } else {
            if (lifecycle.currentState == androidx.lifecycle.Lifecycle.State.CREATED || isFinishing) {
                android.util.Log.d("Cinepvq", "PiP dismissed/closed -> closePlayback()")
                pm.closePlayback()
            } else {
                val restoredState = pm.restoreFromPip()
                android.util.Log.d("Cinepvq", "PiP expanded -> restoreFromPip: $restoredState")
                requestedOrientation = if (restoredState == PlayerPresentationState.FULL_LANDSCAPE) {
                    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                } else {
                    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (shouldScanUpdateOnStart && !isInPictureInPictureMode && !isChangingConfigurations) {
            shouldScanUpdateOnStart = false
            lifecycleScope.launch {
                kotlinx.coroutines.delay(700L)
                try {
                    CinepvqApp.instance.updateManager.checkForUpdate(manualTrigger = false)
                } catch (_: Exception) {}
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !isInPictureInPictureMode) {
            shouldScanUpdateOnStart = true
            CinepvqApp.instance.updateManager.resetSessionDismissal()
        }
        val pm = CinepvqApp.instance.playbackManager
        val powerManager = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val isScreenOn = powerManager?.isInteractive ?: true
        if (!isScreenOn) {
            pm.pause()
        } else if (!isInPictureInPictureMode && pm.presentationState.value == PlayerPresentationState.SYSTEM_PIP) {
            pm.closePlayback()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(pipReceiver)
        } catch (_: Exception) {}
        try {
            unregisterReceiver(screenOffReceiver)
        } catch (_: Exception) {}
        val pm = CinepvqApp.instance.playbackManager
        if (pm.presentationState.value == PlayerPresentationState.SYSTEM_PIP) {
            pm.closePlayback()
        }
    }
}

@Composable
fun CinepvqAppRoot(
    startRoute: String = Screen.Home.route,
    externalRoute: StateFlow<String?> = MutableStateFlow(null),
    qaFullscreen: Boolean = false,
    qaControls: Boolean = false,
    qaComments: Boolean = false,
    qaBrightness: Float = -1f,
    qaVolume: Float = -1f,
    qaSeek: Long = -1L
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val playbackManager = remember { CinepvqApp.instance.playbackManager }
    val updateManager = remember { CinepvqApp.instance.updateManager }
    val presentationState by playbackManager.presentationState.collectAsStateWithLifecycle()
    val activeStream by playbackManager.activeStream.collectAsStateWithLifecycle()
    val updateState by updateManager.uiState.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val isBottomBarRoute = currentRoute in listOf(
        Screen.Home.route,
        Screen.Trending.route,
        Screen.Search.route,
        Screen.Library.route,
        Screen.Profile.route,
        Screen.Favorites.route,
        Screen.History.route,
        Screen.SectionDetail.route,
        Screen.Detail.route
    )

    var isBarsVisible by remember { mutableStateOf(true) }
    var pendingSearchQuery by remember { mutableStateOf<String?>(null) }

    val routeToNavigate by externalRoute.collectAsStateWithLifecycle()
    LaunchedEffect(routeToNavigate) {
        val target = routeToNavigate
        if (!target.isNullOrBlank() && target != currentRoute) {
            (externalRoute as? MutableStateFlow<String?>)?.value = null
            navController.navigate(target) {
                launchSingleTop = true
            }
        }
    }

    // When navigating between destinations, reset bars to visible
    LaunchedEffect(currentRoute) {
        isBarsVisible = true
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CinepvqBackground)
    ) {
        // Do not interrupt PiP or full-screen landscape video playback with optional updates
        val shouldShowUpdateDialog = presentationState != PlayerPresentationState.SYSTEM_PIP &&
            !(presentationState == PlayerPresentationState.FULL_LANDSCAPE && (updateState as? UpdateUiState.UpdateAvailable)?.isForced == false)

        if (shouldShowUpdateDialog) {
            UpdateDialog(
                state = updateState,
                onStartDownload = { info ->
                    scope.launch {
                        updateManager.startDownload(info)
                    }
                },
                onInstall = { apkFile ->
                    updateManager.installApk(context, apkFile)
                },
                onDismiss = {
                    updateManager.dismissOptionalUpdate()
                }
            )
        }

        NavHost(
            navController = navController,
            startDestination = startRoute,
            modifier = Modifier.fillMaxSize()
        ) {
            // Home Tab
            composable(Screen.Home.route) {
                HomeScreen(
                    onMovieClick = { slug ->
                        navController.navigate(Screen.Detail.createRoute(slug))
                    },
                    onContinueWatchingClick = { slug, episodeSlug ->
                        val ep = episodeSlug ?: "tap-1"
                        playbackManager.playMovie(slug, ep)
                    },
                    onCategoryClick = { categorySlug ->
                        if (categorySlug == "thinh-hanh") {
                            navController.navigateToTab(Screen.Trending.route)
                        } else {
                            val title = when {
                                categorySlug == "phim-bo" -> "Phim bộ"
                                categorySlug == "phim-le" -> "Phim lẻ"
                                categorySlug == "hoat-hinh" -> "Hoạt hình"
                                categorySlug == "tv-shows" -> "TV Shows"
                                categorySlug == "phim-moi" -> "Phim mới cập nhật"
                                categorySlug == "the-loai/hanh-dong" -> "Phim Hành Động"
                                categorySlug == "quoc-gia/au-my" -> "Phim Âu Mỹ"
                                categorySlug == "quoc-gia/han-quoc" -> "Phim Hàn Quốc"
                                categorySlug.startsWith("the-loai/") -> {
                                    categorySlug.removePrefix("the-loai/").replace("-", " ").replaceFirstChar { it.uppercase() }
                                }
                                categorySlug.startsWith("quoc-gia/") -> {
                                    categorySlug.removePrefix("quoc-gia/").replace("-", " ").replaceFirstChar { it.uppercase() }
                                }
                                else -> categorySlug.replace("-", " ").replaceFirstChar { it.uppercase() }
                            }
                            navController.navigate(Screen.SectionDetail.createRoute(categorySlug, title))
                        }
                    },
                    onSearchClick = {
                        navController.navigateToTab(Screen.Search.route)
                    },
                    onProfileClick = {
                        navController.navigateToTab(Screen.Profile.route)
                    },
                    onHistoryClick = {
                        navController.navigateToTab(Screen.Library.route)
                    },
                    isTopBarVisible = isBarsVisible,
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // Trending Tab
            composable(Screen.Trending.route) {
                TrendingScreen(
                    onMovieClick = { slug ->
                        navController.navigate(Screen.Detail.createRoute(slug))
                    },
                    onSearchQueryClick = { queryText ->
                        pendingSearchQuery = queryText
                        navController.navigateToTab(Screen.Search.route)
                    },
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // Search Tab
            composable(Screen.Search.route) {
                SearchScreen(
                    onMovieClick = { slug ->
                        navController.navigate(Screen.Detail.createRoute(slug))
                    },
                    prefillQuery = pendingSearchQuery,
                    onPrefillConsumed = { pendingSearchQuery = null },
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // Library Tab
            composable(Screen.Library.route) {
                LibraryScreen(
                    onMovieClick = { slug ->
                        navController.navigate(Screen.Detail.createRoute(slug))
                    },
                    onResumeMovie = { slug, episodeSlug ->
                        val ep = episodeSlug ?: "tap-1"
                        playbackManager.playMovie(slug, ep)
                    },
                    onExploreClick = {
                        navController.navigateToTab(Screen.Home.route)
                    },
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // Section Detail Screen
            composable(
                route = Screen.SectionDetail.route,
                arguments = listOf(
                    navArgument("type") { type = NavType.StringType },
                    navArgument("title") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    }
                )
            ) { backStackEntry ->
                val rawType = backStackEntry.arguments?.getString("type") ?: ""
                val type = if (rawType.isNotBlank()) {
                    try { URLDecoder.decode(rawType, "UTF-8") } catch (_: Exception) { rawType }
                } else rawType
                val rawTitle = backStackEntry.arguments?.getString("title")
                val title = if (!rawTitle.isNullOrBlank()) {
                    try { URLDecoder.decode(rawTitle, "UTF-8") } catch (_: Exception) { rawTitle }
                } else type
                SectionDetailScreen(
                    type = type,
                    title = title,
                    onMovieClick = { slug ->
                        navController.navigate(Screen.Detail.createRoute(slug))
                    },
                    onBackClick = { navController.popBackStack() },
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // Settings Screen
            composable(Screen.Settings.route) {
                SettingsScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onNavigateToAdmin = { navController.navigate(Screen.Admin.route) }
                )
            }

            // Admin Portal Screen (Sole Admin only)
            composable(Screen.Admin.route) {
                AdminScreen(
                    onNavigateBack = { navController.popBackStack() }
                )
            }

            // Favorites Tab (Direct route preserved)
            composable(Screen.Favorites.route) {
                FavoritesScreen(
                    onMovieClick = { slug ->
                        navController.navigate(Screen.Detail.createRoute(slug))
                    },
                    onExploreClick = {
                        navController.navigateToTab(Screen.Home.route)
                    },
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // History Tab (Direct route preserved)
            composable(Screen.History.route) {
                HistoryScreen(
                    onResumeMovie = { slug, episodeSlug ->
                        val ep = episodeSlug ?: "tap-1"
                        playbackManager.playMovie(slug, ep)
                    },
                    onExploreClick = {
                        navController.navigateToTab(Screen.Home.route)
                    },
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // Profile Tab
            composable(Screen.Profile.route) {
                ProfileScreen(
                    onNavigateToAuth = {
                        navController.navigate(Screen.Auth.route)
                    },
                    onNavigateToSettings = {
                        navController.navigate(Screen.Settings.route)
                    },
                    onNavigateToAdmin = {
                        navController.navigate(Screen.Admin.route)
                    },
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // Auth Screen
            composable(Screen.Auth.route) {
                AuthScreen(
                    onBackClick = { navController.popBackStack() },
                    onAuthSuccess = { navController.popBackStack() }
                )
            }

            // Movie Detail Screen
            composable(
                route = Screen.Detail.route,
                arguments = listOf(navArgument("slug") { type = NavType.StringType })
            ) { backStackEntry ->
                val slug = backStackEntry.arguments?.getString("slug") ?: ""
                MovieDetailScreen(
                    slug = slug,
                    onBackClick = { navController.popBackStack() },
                    onPlayClick = { movieSlug, episodeSlug ->
                        playbackManager.playMovie(movieSlug, episodeSlug)
                    },
                    onNavigateToMovie = { newSlug ->
                        navController.navigate(Screen.Detail.createRoute(newSlug))
                    },
                    onBarsVisibilityChanged = { isBarsVisible = it }
                )
            }

            // Video Player Route (For external routes or deep links)
            composable(
                route = Screen.Player.route,
                arguments = listOf(
                    navArgument("slug") { type = NavType.StringType },
                    navArgument("episodeSlug") { type = NavType.StringType },
                    navArgument("serverName") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    },
                    navArgument("embedUrl") {
                        type = NavType.StringType
                        nullable = true
                        defaultValue = null
                    }
                )
            ) { backStackEntry ->
                val slug = backStackEntry.arguments?.getString("slug") ?: ""
                val episodeSlug = backStackEntry.arguments?.getString("episodeSlug") ?: ""
                val rawServer = backStackEntry.arguments?.getString("serverName")
                val rawEmbed = backStackEntry.arguments?.getString("embedUrl")

                val serverName = if (!rawServer.isNullOrBlank()) {
                    try { URLDecoder.decode(rawServer, "UTF-8") } catch (_: Exception) { rawServer }
                } else null

                val embedUrl = if (!rawEmbed.isNullOrBlank()) {
                    try { URLDecoder.decode(rawEmbed, "UTF-8") } catch (_: Exception) { rawEmbed }
                } else null

                LaunchedEffect(slug, episodeSlug) {
                    if (slug.isNotBlank()) {
                        playbackManager.playMovie(
                            slug = slug,
                            episodeSlug = episodeSlug,
                            serverName = serverName,
                            initialEmbedUrl = embedUrl
                        )
                    }
                    navController.popBackStack()
                }
            }
        }

        val isFullPlayerPresentation = presentationState == PlayerPresentationState.FULL_PORTRAIT ||
                                       presentationState == PlayerPresentationState.FULL_LANDSCAPE

        if (isBottomBarRoute && presentationState != PlayerPresentationState.SYSTEM_PIP && !isFullPlayerPresentation) {
            CinepvqBottomNavBar(
                navController = navController,
                isVisible = isBarsVisible,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        // ── Floating In-App Mini Player Overlay (Root Level) ─────────────────
        if (presentationState == PlayerPresentationState.MINI_IN_APP) {
            InAppMiniPlayer(
                playbackManager = playbackManager,
                onExpand = {
                    val restoredState = playbackManager.expand()
                    val targetOrientation = if (restoredState == PlayerPresentationState.FULL_LANDSCAPE) {
                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    } else {
                        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    }
                    (context as? ComponentActivity)?.requestedOrientation = targetOrientation
                },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        end = 16.dp,
                        bottom = if (isBottomBarRoute && isBarsVisible) 80.dp else 24.dp
                    )
            )
        }

        // ── Full-Screen WatchScreen Overlay (Root Level) ─────────────────────
        val currentPlaySlug by playbackManager.currentSlugFlow.collectAsStateWithLifecycle()
        val isWatchOpen = isFullPlayerPresentation && currentPlaySlug.isNotBlank()

        if (isWatchOpen) {
            key(currentPlaySlug) {
                com.pvq.cinepvq.features.watch.WatchScreen(
                    slug = currentPlaySlug,
                    initialEpisodeSlug = playbackManager.currentEpisodeSlug,
                    initialServerName = playbackManager.currentServerName,
                    initialEmbedUrl = playbackManager.currentEmbedUrl,
                    onBackClick = {
                        playbackManager.minimize()
                        (context as? ComponentActivity)?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    },
                    onNavigateToMovie = { newSlug ->
                        navController.navigate(Screen.Detail.createRoute(newSlug))
                    },
                    qaFullscreen = qaFullscreen,
                    qaControls = qaControls,
                    qaComments = qaComments,
                    qaBrightness = qaBrightness,
                    qaVolume = qaVolume,
                    qaSeek = qaSeek
                )
            }
        }

        // ── Pure Video Surface inside System PiP Window ──────────────────────
        if (presentationState == PlayerPresentationState.SYSTEM_PIP) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                if (activeStream?.type == StreamType.EMBED) {
                    EmbedPlayerView(
                        url = activeStream?.url ?: "",
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    AndroidView(
                        factory = { ctx ->
                            PlayerView(ctx).apply {
                                player = playbackManager.exoPlayer
                                useController = false
                                layoutParams = FrameLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                            }
                        },
                        update = { playerView ->
                            if (playerView.player !== playbackManager.exoPlayer) {
                                playerView.player = playbackManager.exoPlayer
                            }
                        },
                        onRelease = { playerView ->
                            playerView.player = null
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}