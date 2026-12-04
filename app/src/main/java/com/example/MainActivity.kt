package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.service.JarvisForegroundService
import com.example.ui.JarvisViewModel
import com.example.ui.screens.BatteryHelpScreen
import com.example.ui.screens.CrashLogScreen
import com.example.ui.screens.CustomCommandsScreen
import com.example.ui.screens.JarvisCoreScreen
import com.example.ui.screens.LearnedPhrasesScreen
import com.example.ui.screens.MusicLibraryScreen
import com.example.ui.screens.NowPlayingScreen
import com.example.ui.screens.OnboardingPermissionsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.ArcCyan
import com.example.ui.theme.DeepSpace
import com.example.ui.theme.JarvisTheme
import com.example.ui.theme.PanelElevated
import com.example.ui.theme.TextMuted
import com.example.ui.theme.VoidObsidian
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private object Routes {
    const val ONBOARDING = "onboarding"
    const val CORE = "core"
    const val ROUTINES = "routines"
    const val MUSIC = "music"
    const val NOW_PLAYING = "now_playing"
    const val SETTINGS = "settings"
    const val BATTERY_HELP = "battery_help"
    const val LEARNED_PHRASES = "learned_phrases"
    const val CRASH_LOG = "crash_log"
}

private data class TopNavItem(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

/**
 * Main entry point for THIA Offline-First Voice Assistant.
 * Uses edge-to-edge rendering, adaptive NavigationBar / NavigationRail, and scoped per-route state
 * collection so high-frequency audio or playback updates never recompose unrelated screens.
 */
class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleResumeIntent(intent)

        setContent {
            JarvisTheme {
                ThiaRootApp()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleResumeIntent(intent)
    }

    private fun handleResumeIntent(intent: Intent?) {
        if (intent?.getBooleanExtra("auto_start_jarvis", false) == true) {
            JarvisForegroundService.startService(this)
        }
    }
}

@Composable
private fun ThiaRootApp(
    viewModel: JarvisViewModel = viewModel()
) {
    val navController = rememberNavController()

    val onboardingCompletedFlow = remember(viewModel) {
        viewModel.settings.map { it.onboardingCompleted }.distinctUntilChanged()
    }
    val onboardingCompleted by onboardingCompletedFlow.collectAsStateWithLifecycle(
        initialValue = viewModel.settings.value.onboardingCompleted
    )

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    LaunchedEffect(onboardingCompleted) {
        if (!onboardingCompleted && currentRoute == Routes.CORE) {
            navController.navigate(Routes.ONBOARDING) {
                launchSingleTop = true
            }
        }
    }

    val topDestinations = remember {
        listOf(
            TopNavItem(Routes.CORE, R.string.nav_core, Icons.Filled.GraphicEq, Icons.Outlined.GraphicEq),
            TopNavItem(Routes.ROUTINES, R.string.nav_routines, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome),
            TopNavItem(Routes.MUSIC, R.string.nav_music, Icons.Filled.LibraryMusic, Icons.Outlined.LibraryMusic),
            TopNavItem(Routes.NOW_PLAYING, R.string.nav_now_playing, Icons.Filled.PlayCircle, Icons.Outlined.PlayCircle),
            TopNavItem(Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings, Icons.Outlined.Settings)
        )
    }

    val chromeRoutes = remember {
        setOf(Routes.CORE, Routes.ROUTINES, Routes.MUSIC, Routes.NOW_PLAYING, Routes.SETTINGS)
    }
    val showChrome = currentRoute in chromeRoutes

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        val navigateTopLevel: (String) -> Unit = remember(navController) {
            { route ->
                navController.navigate(route) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }
        }

        Scaffold(
            containerColor = VoidObsidian,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (showChrome && !useNavigationRail) {
                    NavigationBar(
                        containerColor = DeepSpace,
                        tonalElevation = 0.dp
                    ) {
                        topDestinations.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTopLevel(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = ArcCyan,
                                    selectedTextColor = ArcCyan,
                                    indicatorColor = PanelElevated,
                                    unselectedIconColor = TextMuted,
                                    unselectedTextColor = TextMuted
                                ),
                                modifier = Modifier.testTag("nav_${item.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showChrome && useNavigationRail) {
                    NavigationRail(containerColor = DeepSpace) {
                        topDestinations.forEach { item ->
                            val selected = currentRoute == item.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTopLevel(item.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                        contentDescription = stringResource(item.labelRes)
                                    )
                                },
                                label = { Text(stringResource(item.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = ArcCyan,
                                    selectedTextColor = ArcCyan,
                                    indicatorColor = PanelElevated,
                                    unselectedIconColor = TextMuted,
                                    unselectedTextColor = TextMuted
                                )
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = Routes.CORE,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(Routes.ONBOARDING) {
                        OnboardingPermissionsScreen(
                            onFinished = {
                                viewModel.completeOnboarding()
                                viewModel.refreshMusicLibrary()
                                navController.navigate(Routes.CORE) {
                                    popUpTo(Routes.ONBOARDING) { inclusive = true }
                                    launchSingleTop = true
                                }
                            }
                        )
                    }

                    composable(Routes.CORE) {
                        val assistantState by viewModel.assistantState.collectAsStateWithLifecycle()
                        val settings by viewModel.settings.collectAsStateWithLifecycle()
                        val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
                        val commandLogs by viewModel.commandLogs.collectAsStateWithLifecycle()

                        JarvisCoreScreen(
                            assistantState = assistantState,
                            liveAudioFlow = viewModel.liveAudio,
                            batterySaverMode = settings.batterySaverMode,
                            liteMode = settings.liteMode,
                            wakeWordEnabled = settings.wakeWordEnabled,
                            playbackState = playbackState,
                            recentLogs = commandLogs,
                            onToggleAssistant = { viewModel.toggleAssistant() },
                            onToggleMicPause = { viewModel.toggleMicPrivacyPause() },
                            onTapOrb = {
                                if (assistantState.isServiceRunning) {
                                    viewModel.triggerManualListen()
                                } else {
                                    viewModel.startAssistant()
                                }
                            },
                            onExecuteTextCommand = { viewModel.executeManualCommand(it) },
                            onOpenNowPlaying = { navigateTopLevel(Routes.NOW_PLAYING) },
                            onTogglePlayPause = { viewModel.togglePlayPause() },
                            onOpenSettings = { navigateTopLevel(Routes.SETTINGS) }
                        )
                    }

                    composable(Routes.ROUTINES) {
                        val customCommands by viewModel.customCommands.collectAsStateWithLifecycle()
                        val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()

                        CustomCommandsScreen(
                            commands = customCommands,
                            installedApps = installedApps,
                            onSaveCommand = { viewModel.saveCustomCommand(it) },
                            onDeleteCommand = { viewModel.deleteCustomCommand(it) },
                            onRunCommand = { phrase -> viewModel.executeManualCommand(phrase) },
                            onRefreshApps = { viewModel.refreshInstalledApps() }
                        )
                    }

                    composable(Routes.MUSIC) {
                        val allSongs by viewModel.allSongs.collectAsStateWithLifecycle()
                        val likedSongs by viewModel.likedSongs.collectAsStateWithLifecycle()
                        val likedSongIds by viewModel.likedSongIds.collectAsStateWithLifecycle()
                        val playlists by viewModel.playlists.collectAsStateWithLifecycle()
                        val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()

                        MusicLibraryScreen(
                            allSongs = allSongs,
                            likedSongs = likedSongs,
                            likedSongIds = likedSongIds,
                            playlists = playlists,
                            playbackState = playbackState,
                            onRefreshLibrary = { viewModel.refreshMusicLibrary() },
                            onPlaySongFromList = { list, idx -> viewModel.playSongFromList(list, idx) },
                            onPlayLikedSongs = { viewModel.playLikedSongs() },
                            onPlayPlaylist = { viewModel.playPlaylist(it) },
                            onToggleLike = { viewModel.toggleLikeSong(it) },
                            onCreatePlaylist = { viewModel.createPlaylist(it) },
                            onDeletePlaylist = { viewModel.deletePlaylist(it) },
                            onAddSongToPlaylist = { pid, sid -> viewModel.addSongToPlaylist(pid, sid) },
                            onRemoveSongFromPlaylist = { pid, sid -> viewModel.removeSongFromPlaylist(pid, sid) },
                            onOpenNowPlaying = { navigateTopLevel(Routes.NOW_PLAYING) }
                        )
                    }

                    composable(Routes.NOW_PLAYING) {
                        val playbackState by viewModel.playbackState.collectAsStateWithLifecycle()
                        val likedSongIds by viewModel.likedSongIds.collectAsStateWithLifecycle()

                        NowPlayingScreen(
                            playbackState = playbackState,
                            likedSongIds = likedSongIds,
                            initialVolumeFraction = viewModel.getMediaVolumePercent(),
                            onTogglePlayPause = { viewModel.togglePlayPause() },
                            onNext = { viewModel.skipNext() },
                            onPrevious = { viewModel.skipPrevious() },
                            onSeekTo = { viewModel.seekTo(it) },
                            onToggleLike = { viewModel.toggleLikeSong(it) },
                            onVolumeChange = { viewModel.setMediaVolumePercent(it) }
                        )
                    }

                    composable(Routes.SETTINGS) {
                        val settings by viewModel.settings.collectAsStateWithLifecycle()
                        val assistantState by viewModel.assistantState.collectAsStateWithLifecycle()
                        val availableVoices by viewModel.availableVoices.collectAsStateWithLifecycle()
                        val learnedPhrases by viewModel.learnedPhrases.collectAsStateWithLifecycle()

                        SettingsScreen(
                            settings = settings,
                            assistantState = assistantState,
                            availableVoices = availableVoices,
                            learnedPhrasesCount = learnedPhrases.size,
                            onToggleWakeWordEnabled = { viewModel.setWakeWordEnabled(it) },
                            onToggleSpeakWakeReply = { viewModel.setSpeakWakeReply(it) },
                            onToggleQuietHomeMode = { viewModel.setQuietHomeMode(it) },
                            onSelectWakeEngine = { viewModel.setWakeWordEngine(it) },
                            onSelectSpeechEngine = { viewModel.setSpeechEngine(it) },
                            onSelectSpeechLanguage = { viewModel.setSpeechLanguage(it) },
                            onSelectResponseLanguage = { viewModel.setResponseLanguage(it) },
                            onSavePorcupineKey = { viewModel.setPorcupineAccessKey(it) },
                            onWakeSensitivityChange = { viewModel.setWakeSensitivity(it) },
                            onSelectTtsVoice = { viewModel.setTtsVoice(it) },
                            onTestTtsVoice = { viewModel.testOfflineVoice(it) },
                            onSpeechRateChange = { viewModel.setSpeechRate(it) },
                            onTtsPitchChange = { viewModel.setTtsPitch(it) },
                            onToggleAllowOnlineAnswers = { viewModel.setAllowOnlineAnswers(it) },
                            onToggleAskBeforeUsingInternet = { viewModel.setAskBeforeUsingInternet(it) },
                            onSaveGeminiApiKey = { viewModel.setGeminiApiKey(it) },
                            onLiteModeChange = { viewModel.setLiteMode(it) },
                            onToggleSafeMusicMode = { viewModel.setSafeMusicMode(it) },
                            onBatterySaverChange = { viewModel.setBatterySaverMode(it) },
                            onAutoStartBootChange = { viewModel.setAutoStartOnBoot(it) },
                            onImportCustomPpn = { viewModel.importCustomThiaPpn(it) },
                            onImportVoskZip = { viewModel.importVoskModelZip(it) },
                            onOpenLearnedPhrases = { navController.navigate(Routes.LEARNED_PHRASES) },
                            onOpenPermissionsWizard = { navController.navigate(Routes.ONBOARDING) },
                            onOpenBatteryHelp = { navController.navigate(Routes.BATTERY_HELP) },
                            onOpenCrashLog = { navController.navigate(Routes.CRASH_LOG) }
                        )
                    }

                    composable(Routes.LEARNED_PHRASES) {
                        val learnedPhrases by viewModel.learnedPhrases.collectAsStateWithLifecycle()
                        LearnedPhrasesScreen(
                            phrases = learnedPhrases,
                            onDeletePhrase = { viewModel.deleteLearnedPhrase(it) },
                            onClearAll = { viewModel.clearLearnedPhrases() },
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(Routes.BATTERY_HELP) {
                        BatteryHelpScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }

                    composable(Routes.CRASH_LOG) {
                        CrashLogScreen(
                            onBack = { navController.popBackStack() }
                        )
                    }
                }
            }
        }
    }
}
