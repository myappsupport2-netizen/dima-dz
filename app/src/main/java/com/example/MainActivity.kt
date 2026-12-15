package com.example

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Bookmarks
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.SlowMotionVideo
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.SlowMotionVideo
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.auth.signOutUser

import com.example.data.model.UiState
import com.example.data.remote.DramaRepository
import com.example.ui.screens.AccountScreen
import com.example.ui.screens.AdminPanelScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.PublicChannelScreen
import com.example.ui.screens.PublishingStudioScreen
import com.example.ui.screens.SeriesDetailScreen
import com.example.ui.screens.VerticalReelsPlayerScreen
import com.example.ui.screens.WalletScreen
import com.example.ui.theme.DeepVioletContainer
import com.example.ui.theme.DramaAiTheme
import com.example.ui.theme.ElectricLilac
import com.example.ui.theme.LuminousViolet
import com.example.ui.theme.MutedLavender
import com.example.ui.theme.ObsidianBlack
import com.example.ui.theme.ObsidianSurface
import com.example.ui.theme.PureWhite
import com.example.ui.viewmodel.DramaViewModel
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private var pendingDeepLinkSeriesId by mutableStateOf<String?>(null)
    private var pendingPaymentCallbackRequestId by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        pendingDeepLinkSeriesId = extractSeriesIdFromIntent(intent)
        pendingPaymentCallbackRequestId = extractPaymentCallbackRequestId(intent)
        setContent {
            DramaAiTheme {
                AppContent(
                    deepLinkSeriesId = pendingDeepLinkSeriesId,
                    onConsumeDeepLink = { pendingDeepLinkSeriesId = null },
                    paymentCallbackRequestId = pendingPaymentCallbackRequestId,
                    onConsumePaymentCallback = { pendingPaymentCallbackRequestId = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractSeriesIdFromIntent(intent)?.let { pendingDeepLinkSeriesId = it }
        extractPaymentCallbackRequestId(intent)?.let { pendingPaymentCallbackRequestId = it }
    }

    private fun extractSeriesIdFromIntent(intent: Intent?): String? {
        val data = intent?.data ?: return null
        return when {
            data.scheme == "dramaai" && data.host == "series" -> {
                data.lastPathSegment?.takeIf { it.isNotBlank() }
            }
            data.scheme == "https" && data.host == "drama-ai.app" -> {
                val segments = data.pathSegments
                if (segments.size >= 2 && segments[0] == "series") segments[1] else null
            }
            else -> null
        }
    }

    private fun extractPaymentCallbackRequestId(intent: Intent?): String? {
        val data = intent?.data ?: return null
        if (data.scheme == "dramaai" && data.host == "payment") {
            return data.getQueryParameter("requestId")?.takeIf { it.isNotBlank() }
        }
        return null
    }
}

private object Routes {
    const val HOME = "home"
    const val REELS = "reels"
    const val LIBRARY = "library"
    const val WALLET = "wallet"
    const val ACCOUNT = "account"
    const val SERIES_DETAIL = "series_detail"
    const val PUBLIC_CHANNEL = "public_channel"
    const val STUDIO = "studio"
    const val ADMIN = "admin"
}

private data class BottomTab(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
)

@Composable
fun AppContent(
    deepLinkSeriesId: String?,
    onConsumeDeepLink: () -> Unit,
    paymentCallbackRequestId: String?,
    onConsumePaymentCallback: () -> Unit
) {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth -> currentUser = auth.currentUser }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    val user = currentUser
    if (user == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        key(user.uid) {
            AuthenticatedDramaApp(
                currentUserId = user.uid,
                deepLinkSeriesId = deepLinkSeriesId,
                onConsumeDeepLink = onConsumeDeepLink,
                paymentCallbackRequestId = paymentCallbackRequestId,
                onConsumePaymentCallback = onConsumePaymentCallback
            )
        }
    }
}

@Composable
private fun AuthenticatedDramaApp(
    currentUserId: String,
    deepLinkSeriesId: String?,
    onConsumeDeepLink: () -> Unit,
    paymentCallbackRequestId: String?,
    onConsumePaymentCallback: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val viewModel: DramaViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY])
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                DramaViewModel(
                    repository = DramaRepository(db = db),
                    downloadManager = OfflineDownloadManager(app),
                    currentUserId = currentUserId
                )
            }
        }
    )

    val userProfile by viewModel.userProfile.collectAsStateWithLifecycle()
    val appConfig by viewModel.appConfig.collectAsStateWithLifecycle()
    val topUpPackages by viewModel.topUpPackages.collectAsStateWithLifecycle()
    val walletTransactions by viewModel.walletTransactions.collectAsStateWithLifecycle()
    val unlockedWatchSessions by viewModel.unlockedWatchSessions.collectAsStateWithLifecycle()
    val seriesState by viewModel.publishedSeriesState.collectAsStateWithLifecycle()
    val episodesState by viewModel.publishedEpisodesState.collectAsStateWithLifecycle()
    val activeChannels by viewModel.activeChannels.collectAsStateWithLifecycle()
    val myChannel by viewModel.myChannel.collectAsStateWithLifecycle()
    val purchases by viewModel.purchases.collectAsStateWithLifecycle()
    val savedSeries by viewModel.savedSeries.collectAsStateWithLifecycle()
    val watchHistory by viewModel.watchHistory.collectAsStateWithLifecycle()
    val myTopUps by viewModel.myTopUpRequests.collectAsStateWithLifecycle()
    val heartedSeriesIds by viewModel.heartedSeriesIds.collectAsStateWithLifecycle()
    val heartedEpisodeIds by viewModel.heartedEpisodeIds.collectAsStateWithLifecycle()
    val followedChannelIds by viewModel.followedChannelIds.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadedEpisodes.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val isAdmin by viewModel.isAdmin.collectAsStateWithLifecycle()
    val isBusy by viewModel.isBusy.collectAsStateWithLifecycle()
    val unlockedEpisodeIds = remember(unlockedWatchSessions) { unlockedWatchSessions.keys }
    val isAccountFrozen = userProfile?.isFrozen == true

    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(viewModel) {
        viewModel.events.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    LaunchedEffect(deepLinkSeriesId) {
        if (!deepLinkSeriesId.isNullOrBlank()) {
            navController.navigate("${Routes.SERIES_DETAIL}/$deepLinkSeriesId")
            onConsumeDeepLink()
        }
    }

    LaunchedEffect(paymentCallbackRequestId) {
        if (!paymentCallbackRequestId.isNullOrBlank()) {
            navController.navigate(Routes.WALLET) { launchSingleTop = true }
            viewModel.handleEdahabiaCallbackRequestId(paymentCallbackRequestId)
            onConsumePaymentCallback()
        }
    }

    val allSeries = (seriesState as? UiState.Success)?.data ?: emptyList()
    val allEpisodes = (episodesState as? UiState.Success)?.data ?: emptyList()
    val seriesMap = remember(allSeries) { allSeries.associateBy { it.id } }
    val episodesMap = remember(allEpisodes) { allEpisodes.associateBy { it.id } }
    val channelsMap = remember(activeChannels) { activeChannels.associateBy { it.id } }
    val downloadedMap = remember(downloads) { downloads.associateBy { it.episodeId } }
    val savedSeriesIds = remember(savedSeries) { savedSeries.map { it.seriesId }.toSet() }

    val tabs = remember {
        listOf(
            BottomTab(Routes.HOME, "الرئيسية", Icons.Filled.Home, Icons.Outlined.Home),
            BottomTab(Routes.REELS, "الحلقات", Icons.Filled.SlowMotionVideo, Icons.Outlined.SlowMotionVideo),
            BottomTab(Routes.LIBRARY, "مكتبتي", Icons.Filled.Bookmarks, Icons.Outlined.Bookmarks),
            BottomTab(Routes.WALLET, "المحفظة", Icons.Filled.AccountBalanceWallet, Icons.Outlined.AccountBalanceWallet),
            BottomTab(Routes.ACCOUNT, "حسابي", Icons.Filled.Person, Icons.Outlined.Person)
        )
    }

    val showPrimaryNav = currentRoute in tabs.map { it.route }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(ObsidianBlack)
    ) {
        val isWideScreen = maxWidth >= 600.dp

        Scaffold(
            containerColor = ObsidianBlack,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                if (showPrimaryNav && !isWideScreen) {
                    NavigationBar(
                        containerColor = ObsidianSurface,
                        contentColor = PureWhite,
                        modifier = Modifier.navigationBarsPadding()
                    ) {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = PureWhite,
                                    selectedTextColor = ElectricLilac,
                                    indicatorColor = DeepVioletContainer,
                                    unselectedIconColor = MutedLavender,
                                    unselectedTextColor = MutedLavender
                                ),
                                modifier = Modifier.testTag("nav_${tab.route}")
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
                if (showPrimaryNav && isWideScreen) {
                    NavigationRail(
                        containerColor = ObsidianSurface,
                        contentColor = PureWhite,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        tabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    navController.navigate(tab.route) {
                                        popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = { Text(tab.label) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = PureWhite,
                                    selectedTextColor = ElectricLilac,
                                    indicatorColor = DeepVioletContainer,
                                    unselectedIconColor = MutedLavender,
                                    unselectedTextColor = MutedLavender
                                )
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    NavHost(
                        navController = navController,
                        startDestination = Routes.HOME
                    ) {
                        composable(Routes.HOME) {
                            HomeScreen(
                                seriesState = seriesState,
                                userProfile = userProfile,
                                watchHistory = watchHistory,
                                isAdmin = isAdmin,
                                onOpenSeries = { seriesId ->
                                    navController.navigate("${Routes.SERIES_DETAIL}/$seriesId")
                                },
                                onOpenPublish = {
                                    navController.navigate("${Routes.STUDIO}?seriesId=")
                                },
                                onOpenWallet = {
                                    navController.navigate(Routes.WALLET) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenAdmin = {
                                    navController.navigate(Routes.ADMIN)
                                },
                                onOpenReels = { seriesId ->
                                    val firstEpId = allEpisodes
                                        .filter { it.seriesId == seriesId }
                                        .sortedBy { it.episodeNumber }
                                        .firstOrNull()?.id ?: ""
                                    navController.navigate("${Routes.REELS}/player?episodeId=${Uri.encode(firstEpId)}&pos=0")
                                }
                            )
                        }

                        composable(Routes.REELS) {
                            val seriesRank = remember(allSeries) {
                                allSeries.mapIndexed { index, s -> s.id to index }.toMap()
                            }
                            val orderedReelsFeed = remember(allEpisodes, seriesRank) {
                                allEpisodes.sortedWith(
                                    compareBy<com.example.data.model.Episode> { seriesRank[it.seriesId] ?: Int.MAX_VALUE }
                                        .thenBy { it.episodeNumber }
                                )
                            }
                            VerticalReelsPlayerScreen(
                                episodes = orderedReelsFeed,
                                seriesMap = seriesMap,
                                initialEpisodeId = null,
                                initialPositionMs = 0L,
                                currentUserId = currentUserId,
                                isAdmin = isAdmin,
                                isFrozen = isAccountFrozen,
                                userBalance = userProfile?.yuanBalance ?: 0L,
                                unlockedSessionEpisodeIds = unlockedEpisodeIds,
                                heartedEpisodeIds = heartedEpisodeIds,
                                savedSeriesIds = savedSeriesIds,
                                downloadedMap = downloadedMap,
                                downloadProgress = downloadProgress,
                                isBusy = isBusy,
                                showBackButton = false,
                                onBack = { navController.popBackStack() },
                                onEndWatchSession = { viewModel.endPlayerWatchSessions() },
                                onOpenSeries = { seriesId -> navController.navigate("${Routes.SERIES_DETAIL}/$seriesId") },
                                onOpenChannel = { channelId -> navController.navigate("${Routes.PUBLIC_CHANNEL}/$channelId") },
                                onToggleEpisodeHeart = { viewModel.toggleEpisodeHeart(it) },
                                onToggleSaveSeries = { viewModel.toggleSaveSeries(it) },
                                onRecordView = { sId, eId -> viewModel.recordEpisodeView(sId, eId) },
                                onSaveProgress = { ep, cover, pos, dur -> viewModel.saveWatchProgress(ep, cover, pos, dur) },
                                onStartPaidWatchSession = { ep, sessionId ->
                                    viewModel.startPaidWatchSession(ep, sessionId)
                                },
                                onDownloadEpisode = { ep, cover -> viewModel.downloadEpisode(ep, cover) },
                                onGoToWallet = { navController.navigate(Routes.WALLET) }
                            )
                        }

                        composable(
                            route = "${Routes.REELS}/player?episodeId={episodeId}&pos={pos}",
                            arguments = listOf(
                                navArgument("episodeId") { type = NavType.StringType; defaultValue = "" },
                                navArgument("pos") { type = NavType.LongType; defaultValue = 0L }
                            )
                        ) { entry ->
                            val epId = entry.arguments?.getString("episodeId")?.takeIf { it.isNotBlank() }
                            val pos = entry.arguments?.getLong("pos") ?: 0L
                            val targetEp = epId?.let { episodesMap[it] }
                            val feed = remember(allEpisodes, targetEp) {
                                if (targetEp != null) {
                                    val sameSeries = allEpisodes
                                        .filter { it.seriesId == targetEp.seriesId }
                                        .sortedBy { it.episodeNumber }
                                    val others = allEpisodes.filter { it.seriesId != targetEp.seriesId }
                                    sameSeries + others
                                } else allEpisodes
                            }
                            VerticalReelsPlayerScreen(
                                episodes = feed,
                                seriesMap = seriesMap,
                                initialEpisodeId = epId,
                                initialPositionMs = pos,
                                currentUserId = currentUserId,
                                isAdmin = isAdmin,
                                isFrozen = isAccountFrozen,
                                userBalance = userProfile?.yuanBalance ?: 0L,
                                unlockedSessionEpisodeIds = unlockedEpisodeIds,
                                heartedEpisodeIds = heartedEpisodeIds,
                                savedSeriesIds = savedSeriesIds,
                                downloadedMap = downloadedMap,
                                downloadProgress = downloadProgress,
                                isBusy = isBusy,
                                showBackButton = true,
                                onBack = { navController.popBackStack() },
                                onEndWatchSession = { viewModel.endPlayerWatchSessions() },
                                onOpenSeries = { seriesId -> navController.navigate("${Routes.SERIES_DETAIL}/$seriesId") },
                                onOpenChannel = { channelId -> navController.navigate("${Routes.PUBLIC_CHANNEL}/$channelId") },
                                onToggleEpisodeHeart = { viewModel.toggleEpisodeHeart(it) },
                                onToggleSaveSeries = { viewModel.toggleSaveSeries(it) },
                                onRecordView = { sId, eId -> viewModel.recordEpisodeView(sId, eId) },
                                onSaveProgress = { ep, cover, p, dur -> viewModel.saveWatchProgress(ep, cover, p, dur) },
                                onStartPaidWatchSession = { ep, sessionId ->
                                    viewModel.startPaidWatchSession(ep, sessionId)
                                },
                                onDownloadEpisode = { ep, cover -> viewModel.downloadEpisode(ep, cover) },
                                onGoToWallet = { navController.navigate(Routes.WALLET) }
                            )
                        }

                        composable(Routes.LIBRARY) {
                            LibraryScreen(
                                userProfile = userProfile,
                                savedSeries = savedSeries,
                                purchases = purchases,
                                watchHistory = watchHistory,
                                downloads = downloads,
                                episodesMap = episodesMap,
                                onOpenSeries = { seriesId -> navController.navigate("${Routes.SERIES_DETAIL}/$seriesId") },
                                onResumeEpisode = { episodeId, pos ->
                                    navController.navigate("${Routes.REELS}/player?episodeId=${Uri.encode(episodeId)}&pos=$pos")
                                },
                                onDeleteDownload = { viewModel.deleteDownloadedEpisode(it) }
                            )
                        }

                        composable(Routes.WALLET) {
                            WalletScreen(
                                userProfile = userProfile,
                                appConfig = appConfig,
                                packages = topUpPackages,
                                topUpRequests = myTopUps,
                                walletTransactions = walletTransactions,
                                isBusy = isBusy,
                                onSubmitBaridiMobTopUp = { pkg, ref, receiptUri, done ->
                                    viewModel.submitBaridiMobTopUp(pkg, ref, receiptUri) { done(it) }
                                },
                                onStartEdahabiaPayment = { pkg, onReady ->
                                    viewModel.startEdahabiaPayment(pkg, onReady)
                                },
                                onVerifyEdahabiaPayment = { req ->
                                    viewModel.verifyEdahabiaPayment(req)
                                },
                                onCancelEdahabiaPayment = { reqId ->
                                    viewModel.cancelEdahabiaPayment(reqId)
                                },
                                onNotify = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                            )
                        }

                        composable(Routes.ACCOUNT) {
                            AccountScreen(
                                userProfile = userProfile,
                                isAdmin = isAdmin,
                                savedCount = savedSeries.size,
                                purchasesCount = purchases.size,
                                watchedCount = watchHistory.size,
                                onOpenStudio = { navController.navigate("${Routes.STUDIO}?seriesId=") },
                                onOpenAdmin = { navController.navigate(Routes.ADMIN) },
                                onOpenWallet = {
                                    navController.navigate(Routes.WALLET) { launchSingleTop = true }
                                },
                                onSignOut = { signOutUser(credentialManager, scope) },
                                onNotify = { msg -> scope.launch { snackbarHostState.showSnackbar(msg) } }
                            )
                        }

                        composable(
                            route = "${Routes.PUBLIC_CHANNEL}/{channelId}",
                            arguments = listOf(navArgument("channelId") { type = NavType.StringType })
                        ) { entry ->
                            val channelId = entry.arguments?.getString("channelId") ?: ""
                            val ch = channelsMap[channelId]
                            val chSeries = remember(allSeries, channelId) {
                                allSeries.filter { it.channelId == channelId }
                            }
                            PublicChannelScreen(
                                channel = ch,
                                isFollowing = followedChannelIds.contains(channelId),
                                channelSeries = chSeries,
                                onBack = { navController.popBackStack() },
                                onToggleFollow = { viewModel.toggleFollowChannel(it) },
                                onOpenSeries = { seriesId -> navController.navigate("${Routes.SERIES_DETAIL}/$seriesId") }
                            )
                        }

                        composable(
                            route = "${Routes.SERIES_DETAIL}/{seriesId}",
                            arguments = listOf(navArgument("seriesId") { type = NavType.StringType })
                        ) { entry ->
                            val seriesId = entry.arguments?.getString("seriesId") ?: ""
                            val series = seriesMap[seriesId]
                            val seriesEpisodes = remember(allEpisodes, seriesId) {
                                allEpisodes.filter { it.seriesId == seriesId }.sortedBy { it.episodeNumber }
                            }
                            val channel = series?.channelId?.let { channelsMap[it] }
                            SeriesDetailScreen(
                                series = series,
                                episodes = seriesEpisodes,
                                channel = channel,
                                currentUserId = currentUserId,
                                isAdmin = isAdmin,
                                isFrozen = isAccountFrozen,
                                userBalance = userProfile?.yuanBalance ?: 0L,
                                unlockedSessionEpisodeIds = unlockedEpisodeIds,
                                isSeriesHearted = heartedSeriesIds.contains(seriesId),
                                isSeriesSaved = savedSeriesIds.contains(seriesId),
                                isChannelFollowed = series?.channelId?.let { followedChannelIds.contains(it) } ?: false,
                                downloadedMap = downloadedMap,
                                downloadProgress = downloadProgress,
                                isBusy = isBusy,
                                onBack = { navController.popBackStack() },
                                onWatchEpisode = { ep ->
                                    navController.navigate("${Routes.REELS}/player?episodeId=${Uri.encode(ep.id)}&pos=0")
                                },
                                onToggleSeriesHeart = { viewModel.toggleSeriesHeart(it) },
                                onToggleSaveSeries = { viewModel.toggleSaveSeries(it) },
                                onToggleFollowChannel = { viewModel.toggleFollowChannel(it) },
                                onOpenChannel = { chId -> navController.navigate("${Routes.PUBLIC_CHANNEL}/$chId") },
                                onStartPaidWatchSession = { ep, sessionId, onUnlocked ->
                                    viewModel.startPaidWatchSession(ep, sessionId, onUnlocked)
                                },
                                onDownloadEpisode = { ep, cover -> viewModel.downloadEpisode(ep, cover) },
                                onDeleteDownload = { viewModel.deleteDownloadedEpisode(it) },
                                onAddEpisodeToSeries = { sId ->
                                    navController.navigate("${Routes.STUDIO}?seriesId=${Uri.encode(sId)}")
                                },
                                onGoToWallet = { navController.navigate(Routes.WALLET) }
                            )
                        }

                        composable(
                            route = "${Routes.STUDIO}?seriesId={seriesId}",
                            arguments = listOf(navArgument("seriesId") { type = NavType.StringType; defaultValue = "" })
                        ) { entry ->
                            val preselectedId = entry.arguments?.getString("seriesId")?.takeIf { it.isNotBlank() }
                            val adminSeriesList by viewModel.adminSeries.collectAsStateWithLifecycle()
                            val adminEpisodesList by viewModel.adminEpisodes.collectAsStateWithLifecycle()
                            PublishingStudioScreen(
                                isAdmin = isAdmin,
                                allSeries = if (isAdmin) adminSeriesList else allSeries,
                                allEpisodes = if (isAdmin) adminEpisodesList else allEpisodes,
                                preselectedSeriesId = preselectedId,
                                defaultEpisodePrice = appConfig.defaultEpisodePrice,
                                isBusy = isBusy,
                                onBack = { navController.popBackStack() },
                                onOpenSeriesDetail = { sId ->
                                    navController.navigate("${Routes.SERIES_DETAIL}/$sId")
                                },
                                onCreateSeries = { title, desc, cat, cUri, cUrl, pUri, pUrl, onDone ->
                                    viewModel.createSeries(
                                        title = title,
                                        description = desc,
                                        category = cat,
                                        coverUri = cUri,
                                        coverUrlFallback = cUrl,
                                        promoUri = pUri,
                                        promoUrlFallback = pUrl,
                                        onSuccess = onDone
                                    )
                                },
                                onPublishEpisode = { targetSeries, epNum, epTitle, epDesc, vUri, vUrl, isFree, price, pubStatus, vQuality, durSec, onDone ->
                                    viewModel.publishEpisodeToSeries(
                                        series = targetSeries,
                                        episodeNumber = epNum,
                                        episodeTitle = epTitle,
                                        episodeDescription = epDesc,
                                        videoUri = vUri,
                                        videoUrlFallback = vUrl,
                                        isFree = isFree,
                                        priceYuan = price,
                                        publishStatus = pubStatus,
                                        videoQuality = vQuality,
                                        durationSec = durSec,
                                        onSuccess = {
                                            onDone()
                                            navController.navigate("${Routes.SERIES_DETAIL}/${targetSeries.id}")
                                        }
                                    )
                                }
                            )
                        }

                        composable(Routes.ADMIN) {
                            val adminTopUps by viewModel.adminTopUpRequests.collectAsStateWithLifecycle()
                            val adminUsers by viewModel.adminUsers.collectAsStateWithLifecycle()
                            val searchedAdminUser by viewModel.searchedAdminUser.collectAsStateWithLifecycle()
                            val adminPackages by viewModel.adminTopUpPackages.collectAsStateWithLifecycle()
                            val adminTransactions by viewModel.adminWalletTransactions.collectAsStateWithLifecycle()
                            val adminChannels by viewModel.adminChannels.collectAsStateWithLifecycle()
                            val adminSeries by viewModel.adminSeries.collectAsStateWithLifecycle()
                            val adminEpisodes by viewModel.adminEpisodes.collectAsStateWithLifecycle()

                            AdminPanelScreen(
                                isAdmin = isAdmin,
                                topUpRequests = adminTopUps,
                                users = adminUsers,
                                searchedAdminUser = searchedAdminUser,
                                topUpPackages = adminPackages,
                                walletTransactions = adminTransactions,
                                channels = adminChannels,
                                seriesList = adminSeries,
                                episodes = adminEpisodes,
                                appConfig = appConfig,
                                isBusy = isBusy,
                                onBack = { navController.popBackStack() },
                                onOpenStudio = { preSeriesId ->
                                    navController.navigate("${Routes.STUDIO}?seriesId=${Uri.encode(preSeriesId.orEmpty())}")
                                },
                                onSearchByDramaId = { viewModel.findUserByDramaId(it) },
                                onClearSearchedUser = { viewModel.clearSearchedUser() },
                                onMarkTopUpUnderReview = { viewModel.markTopUpUnderReview(it) },
                                onApproveTopUp = { viewModel.approveTopUpRequest(it) },
                                onRejectTopUp = { req, note -> viewModel.rejectTopUpRequest(req, note) },
                                onAddCompensation = { uid, amount, reason ->
                                    viewModel.addCompensationBalance(uid, amount, reason)
                                },
                                onSetUserFreeze = { uid, freeze, reason ->
                                    viewModel.setUserFreezeStatus(uid, freeze, reason)
                                },
                                onSavePackage = { id, title, sub, dzd, yuan, active, sort, done ->
                                    viewModel.saveTopUpPackage(id, title, sub, dzd, yuan, active, sort, done)
                                },
                                onDeletePackage = { viewModel.deleteTopUpPackage(it) },
                                onSeedDefaultPackages = { viewModel.seedDefaultPackagesIfEmpty() },
                                onUpdateSeriesDetails = { sId, title, desc, cat, cUrl, pUrl, goal, status, done ->
                                    viewModel.updateSeriesDetails(
                                        seriesId = sId,
                                        title = title,
                                        description = desc,
                                        category = cat,
                                        coverUri = null,
                                        coverUrlFallback = cUrl,
                                        promoUri = null,
                                        promoUrlFallback = pUrl,
                                        heartGoal = goal,
                                        status = status,
                                        onSuccess = done
                                    )
                                },
                                onDeleteSeriesCompletely = { sId, title, done ->
                                    viewModel.deleteSeriesCompletely(sId, title, onSuccess = done)
                                },
                                onUpdateEpisodeDetails = { epId, sId, epNum, title, desc, price, free, status, done ->
                                    viewModel.updateEpisodeDetails(
                                        episodeId = epId,
                                        seriesId = sId,
                                        episodeNumber = epNum,
                                        title = title,
                                        description = desc,
                                        priceYuan = price,
                                        free = free,
                                        status = status,
                                        onSuccess = done
                                    )
                                },
                                onDeleteEpisode = { ep, done ->
                                    viewModel.deleteEpisode(ep, onSuccess = done)
                                },
                                onSetContentStatus = { col, docId, status -> viewModel.setContentStatus(col, docId, status) },
                                onUpdateAppConfig = { price, goal, dzd, yuan, maint, rip, ccp, holder, gwUrl ->
                                    viewModel.updateAppConfig(price, goal, dzd, yuan, maint, rip, ccp, holder, gwUrl)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}
