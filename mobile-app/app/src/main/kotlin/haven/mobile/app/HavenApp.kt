package haven.mobile.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavDestination
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import haven.mobile.core.design.component.HavenDestination
import haven.mobile.core.design.component.HavenNavigationBar
import haven.mobile.core.design.component.HavenScreen
import haven.mobile.feature.watch.MiniPlayerBar
import androidx.compose.runtime.LaunchedEffect
import haven.mobile.feature.identity.IdentityAvatar
import haven.mobile.feature.identity.IdentityViewModel
import haven.mobile.feature.watch.NowPlayingViewModel
import haven.mobile.feature.watch.shouldShowMiniPlayer
import kotlinx.coroutines.flow.StateFlow

/**
 * App shell: the nav graph plus persistent bottom navigation.
 *
 * The bar is hidden on the two routes that own the whole screen — onboarding (a gate, before
 * there is anything to navigate to) and watch (a viewer, where chrome competes with the content
 * and video wants the full height). Everywhere else it stays, so Library, Community and Settings
 * are one thumb-tap apart instead of unreachable.
 *
 * Library is the exception that floats: its sections bar is an overlay over the feed rather
 * than a Scaffold slot, driven by the same immersive-chrome state as the feed's rail. Tapping media (or the auto-hide timer expiring while a video plays) hides all of
 * it together; scrolling between feed items never brings it back. The state lives here, above
 * the nav graph, precisely so page swipes cannot reset it.
 */
@Composable
fun HavenApp(
    needsLanPermission: StateFlow<Boolean>,
    requestPlaybackLan: () -> Unit,
    navController: NavHostController,
    pendingWatchItemId: StateFlow<String?>,
    onConsumeWatchLink: () -> Unit,
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination: NavDestination? = backStackEntry?.destination
    val currentRoute = currentDestination?.route

    // Five slots, always — Debug no longer takes a sixth in debug builds; its
    // entry lives in Profile. The last slot renders the identity avatar.
    val destinations = bottomDestinations
    val showNavigationBar = destinations.any { it.route == currentRoute }

    // Immersive chrome for the library feed: `libraryChromeVisible` is the raw toggle
    // (tap media / auto-hide while playing); `libraryChromeEffective` is what the
    // library reports after forcing chrome back on for banners, selection, filters,
    // and non-feed states. Both survive navigation and rotation by design.
    var libraryChromeVisible by rememberSaveable { mutableStateOf(true) }
    var libraryChromeEffective by rememberSaveable { mutableStateOf(true) }
    var libraryFeedMode by rememberSaveable { mutableStateOf(true) }
    val isLibraryRoute = currentRoute == AppRoute.Library.route()
    val isFloatingLibraryFeed = isLibraryRoute && libraryFeedMode
    val showBarInScaffold = showNavigationBar && !isFloatingLibraryFeed

    val identityViewModel: IdentityViewModel = hiltViewModel()
    val identityState by identityViewModel.uiState.collectAsState()

    // A staged watch link (share link opened in the app) routes to the viewer —
    // but only once an identity is active and the onboarding gate is behind us:
    // a link tapped before any wallet exists stays pending across the connect
    // flow, and navigating from the gate would be discarded by that flow's
    // pop-to-library. `currentRoute` is a key so the effect re-fires when the
    // gate pops and the library lands.
    val pendingWatchId by pendingWatchItemId.collectAsState()
    LaunchedEffect(pendingWatchId, identityState.active, currentRoute) {
        val id = pendingWatchId ?: return@LaunchedEffect
        if (identityState.active == null || currentRoute == AppRoute.Onboarding.route()) {
            return@LaunchedEffect
        }
        onConsumeWatchLink()
        navController.navigate(watchRouteFor(id)) {
            launchSingleTop = true
        }
    }
    LaunchedEffect(identityState.active, identityState.identities) {
        // Last identity removed while inside the app: back to the gate.
        if (identityState.active == null && identityState.identities.isEmpty() &&
            currentRoute != null && currentRoute != AppRoute.Onboarding.route() &&
            currentRoute in destinations.map { it.route }
        ) {
            navController.navigate(AppRoute.Onboarding.route()) {
                popUpTo(AppRoute.Library.route()) { inclusive = true }
                launchSingleTop = true
            }
        }
    }

    // Fire-and-forget registry warm: instantiating the viewmodel is the trigger. It waits for a
    // wallet session and warms only the configured Filecoin network.
    @Suppress("unused")
    val providerWarmupViewModel: ProviderWarmupViewModel = hiltViewModel()

    // Session playback, read at the activity scope so the bar survives every navigation. The bar
    // hides on the viewer itself, where the full player is already visible.
    val playerViewModel: NowPlayingViewModel = hiltViewModel()
    val nowPlayingTrack by playerViewModel.track.collectAsState()
    val sessionSleepDeadline by playerViewModel.sleepDeadlineMs.collectAsState()
    val sessionPlaybackSpeed by playerViewModel.playbackSpeed.collectAsState()

    // The one-time notification-permission ask, owed when playback first stages
    // (see NotificationPermissionPolicy in feature-watch). The rationale leads;
    // the system prompt follows only on Allow. Every exit path records the ask
    // as spent, so the reader is interrupted at most once per install.
    val notificationPermissionPending by playerViewModel.notificationPermissionPending.collectAsState()
    val needsLan by needsLanPermission.collectAsState()
    val wantsMedia = currentRoute == AppRoute.Watch.route() || nowPlayingTrack != null
    LaunchedEffect(needsLan, wantsMedia, notificationPermissionPending) {
        if (needsLan && wantsMedia && !notificationPermissionPending) requestPlaybackLan()
    }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) {
        playerViewModel.onNotificationPermissionOutcome()
    }
    if (notificationPermissionPending) {
        AlertDialog(
            onDismissRequest = { playerViewModel.onNotificationPermissionOutcome() },
            title = { Text("Playback controls") },
            text = {
                Text(
                    "Haven can only show its playback notification — play, pause and skip " +
                        "from the lock screen and notification shade — if Android lets it " +
                        "post notifications. That is all this permission is used for; the " +
                        "app sends nothing else.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        // Literal permission string: the Manifest field is API 33+
                        // (lint InlinedApi), and pending only fires under the
                        // policy's SDK>=33 gate — see NotificationPermissionPolicy.
                        notificationPermissionLauncher.launch("android.permission.POST_NOTIFICATIONS")
                    },
                ) {
                    Text("Allow notifications")
                }
            },
            dismissButton = {
                TextButton(onClick = { playerViewModel.onNotificationPermissionOutcome() }) {
                    Text("Not now")
                }
            },
        )
    }

    HavenScreen(
        bottomBar = {
            Column {
                val collapsed = nowPlayingTrack
                if (collapsed != null && shouldShowMiniPlayer(collapsed, currentRoute, libraryFeedActive = libraryFeedMode)) {
                    MiniPlayerBar(
                        track = collapsed,
                        onExpand = {
                            navController.navigate(watchRouteFor(collapsed.itemId)) {
                                launchSingleTop = true
                            }
                        },
                        playbackSpeed = sessionPlaybackSpeed,
                        sleepDeadlineMs = sessionSleepDeadline,
                    )
                }
                if (showBarInScaffold) {
                    HavenNavigationBar(
                        destinations = destinations,
                        currentRoute = currentRoute,
                        onSelect = { destination -> navController.switchTab(destination) },
                        avatarContent = {
                            val active = identityState.active
                            if (active != null) {
                                IdentityAvatar(identity = active, size = 26)
                            } else {
                                Icon(imageVector = Icons.Default.Person, contentDescription = null)
                            }
                        },
                    )
                }
            }
        },
    ) { innerPadding ->
        // When bottomBar is hidden (onboarding/watch) or floating (library) don't reserve
        // its height — otherwise Scaffold still emits a bottom inset that shows as a strip.
        // Use 0 bottom padding when bar is hidden; innerPadding already handles
        // status/navigation insets via Scaffold.
        val contentPadding = if (showBarInScaffold) innerPadding else PaddingValues(0.dp)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(contentPadding)
                .consumeWindowInsets(contentPadding),
        ) {
            AppNavGraph(
                navController = navController,
                libraryChromeVisible = libraryChromeVisible,
                onLibraryChromeToggle = { libraryChromeVisible = !libraryChromeVisible },
                onLibraryChromeShow = { libraryChromeVisible = true },
                onLibraryChromeHide = { libraryChromeVisible = false },
                onLibraryChromeEffectiveChange = { libraryChromeEffective = it },
                onLibraryFeedModeChange = { libraryFeedMode = it },
                onConnected = {
                    // Connecting promotes the session: land on the library and drop onboarding
                    // from the back stack so system-back does not return to the gate.
                    navController.navigate(AppRoute.Library.route()) {
                        popUpTo(AppRoute.Onboarding.route()) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )

            // Floating sections bar for the library feed: overlaid on the media (the
            // Scaffold reserves no height for it on this route) and following the
            // feed's effective chrome visibility, animations included.
            if (isFloatingLibraryFeed && showNavigationBar) {
                AnimatedVisibility(
                    visible = libraryChromeEffective,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth(),
                    enter = fadeIn() + slideInVertically { it },
                    exit = fadeOut() + slideOutVertically { it },
                ) {
                    HavenNavigationBar(
                        destinations = destinations,
                        currentRoute = currentRoute,
                        onSelect = { destination -> navController.switchTab(destination) },
                        forceBottomBar = true,
                        avatarContent = {
                            val active = identityState.active
                            if (active != null) {
                                IdentityAvatar(identity = active, size = 26)
                            } else {
                                Icon(imageVector = Icons.Default.Person, contentDescription = null)
                            }
                        },
                    )
                }
            }
        }
    }
}

/**
 * Tab switching semantics: one instance per tab, per-tab state preserved, and a single entry
 * above the graph's start destination — the standard Material bottom-nav contract, which a bare
 * `navigate()` does not give you.
 */
private fun NavHostController.switchTab(destination: HavenDestination) {
    navigate(destination.route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
