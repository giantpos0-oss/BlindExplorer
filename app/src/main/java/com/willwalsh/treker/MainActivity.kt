package com.willwalsh.treker

import com.willwalsh.treker.tr

import android.Manifest
import kotlinx.coroutines.launch
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.willwalsh.treker.explore.ExploreService
import com.willwalsh.treker.ui.ActiveRouteScreen
import com.willwalsh.treker.ui.AppNav
import com.willwalsh.treker.ui.BigButton
import com.willwalsh.treker.ui.BrowseScreen
import com.willwalsh.treker.ui.ExploreScreen
import com.willwalsh.treker.ui.FavoritesScreen
import com.willwalsh.treker.ui.ReportDialog
import com.willwalsh.treker.ui.HelpSettingsScreen
import com.willwalsh.treker.ui.RoutesScreen
import com.willwalsh.treker.ui.Tab
import com.willwalsh.treker.ui.TrekerTheme

class MainActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(I18n.wrap(newBase))

    private val hasLocation = mutableStateOf(false)

    private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        refreshPermission()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = application as TrekerApp
        // Opening BlindExplorer always starts fresh, on the Explore tab.
        if (savedInstanceState == null) com.willwalsh.treker.ui.AppNav.reset()
        refreshPermission()
        if (!hasLocation.value) requestPermissions()
        openUpdatesIfAsked(intent)
        com.willwalsh.treker.glasses.MetaGlasses.onIntent(intent)
        openSharedPlace(intent)
        setContent {
            TrekerTheme {
                CompositionLocalProvider(LocalSettings provides app.settings) {
                    if (hasLocation.value) AppRoot()
                    else PermissionScreen { requestPermissions() }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openUpdatesIfAsked(intent)
        com.willwalsh.treker.glasses.MetaGlasses.onIntent(intent)
        openSharedPlace(intent)
    }

    /** The update notification was tapped: show Settings, Updates, with what's new. */
    /** A place shared from another map app, or a geo: link opened: saved to favorites once you name it. */
    private fun openSharedPlace(intent: android.content.Intent?) {
        intent ?: return
        val text = when (intent.action) {
            android.content.Intent.ACTION_SEND -> intent.getStringExtra(android.content.Intent.EXTRA_TEXT)
            android.content.Intent.ACTION_VIEW -> intent.dataString?.takeIf { it.startsWith("geo:") || it.startsWith("http") }
            else -> null
        } ?: return
        val subject = intent.getStringExtra(android.content.Intent.EXTRA_SUBJECT)
        intent.action = null
        val app = application as TrekerApp
        app.speaker.say(tr("Reading the shared place."), true)
        app.scope.launch {
            val found = com.willwalsh.treker.data.SharedPlace.read(text, subject)
            when {
                found == null -> app.speaker.say(tr("There's no place in what was shared. Share a place from a map app, or a message with its link."), true)
                found.pos != null -> {
                    val name = found.name?.takeIf { it.isNotBlank() } ?: tr("Shared place")
                    com.willwalsh.treker.ui.AppNav.tab.value = com.willwalsh.treker.ui.Tab.FAVORITES
                    com.willwalsh.treker.ui.AppNav.favoriteName.value = com.willwalsh.treker.ui.FavoriteNaming(
                        com.willwalsh.treker.data.Place(name, found.pos, found.address, tr("Shared place")), adding = true)
                    app.speaker.say(tr("Adding %1\$s to favorites. Check the name, then Save.", name), true)
                }
                else -> {
                    // No position in the link: look the name up, as on the Where to tab.
                    val q = listOf(found.name, found.address).filterNotNull().filter { it.isNotBlank() }.joinToString(", ")
                    com.willwalsh.treker.ui.AppNav.tab.value = com.willwalsh.treker.ui.Tab.ROUTES
                    com.willwalsh.treker.ui.RouteSearch.note.value = tr("Searching.")
                    val r = runCatching { com.willwalsh.treker.ui.FindAnywhere.search(q, app.location.fix.value?.pos) }.getOrNull()
                    com.willwalsh.treker.ui.RouteSearch.results.value = r?.places.orEmpty()
                    com.willwalsh.treker.ui.RouteSearch.note.value = r?.note ?: if (r?.places.isNullOrEmpty()) tr("Nothing found for %1\$s.", q) else tr("%1\$s results.", r!!.places.size)
                    app.speaker.say(tr("The shared link has no position I can read, so I searched for %1\$s. %2\$s", q, com.willwalsh.treker.ui.RouteSearch.note.value), true)
                }
            }
        }
    }

    private fun openUpdatesIfAsked(intent: android.content.Intent?) {
        // The map update notification: show Map manager.
        if (intent?.getBooleanExtra(com.willwalsh.treker.data.MapUpdates.EXTRA_OPEN_MAPS, false) == true) {
            intent.removeExtra(com.willwalsh.treker.data.MapUpdates.EXTRA_OPEN_MAPS)
            com.willwalsh.treker.ui.AppNav.tab.value = com.willwalsh.treker.ui.Tab.HELP
            com.willwalsh.treker.ui.AppNav.settingsOption.value = null
            com.willwalsh.treker.ui.AppNav.settingsPage.value = com.willwalsh.treker.ui.SettingsPage.MAPS
            return
        }
        if (intent?.getBooleanExtra(com.willwalsh.treker.update.Updater.EXTRA_OPEN_UPDATES, false) != true) return
        intent.removeExtra(com.willwalsh.treker.update.Updater.EXTRA_OPEN_UPDATES)
        com.willwalsh.treker.update.Updater.notesOpen.value = true
        com.willwalsh.treker.ui.AppNav.tab.value = com.willwalsh.treker.ui.Tab.HELP
        com.willwalsh.treker.ui.AppNav.settingsOption.value = null
        com.willwalsh.treker.ui.AppNav.settingsPage.value = com.willwalsh.treker.ui.SettingsPage.UPDATES
    }

    override fun onPause() {
        super.onPause()
        com.willwalsh.treker.help.VisualHelp.onScreen = false
    }

    override fun onResume() {
        super.onResume()
        com.willwalsh.treker.help.VisualHelp.onScreen = true
        refreshPermission()
    }

    private fun refreshPermission() {
        val ok = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        hasLocation.value = ok
        // Live exploration is always available: start it as soon as there's permission.
        if (ok) ExploreService.start(this)
    }

    private fun requestPermissions() {
        val perms = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) perms.add(Manifest.permission.POST_NOTIFICATIONS)
        askPermissions.launch(perms.toTypedArray())
    }
}

@Composable
private fun PermissionScreen(onAsk: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text(tr("BlindExplorer needs your location to tell you where you are and guide you."), fontSize = 20.sp)
        BigButton(tr("Allow location")) { onAsk() }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun AppRoot() {
    val tab = AppNav.tab.value
    val app = LocalContext.current.applicationContext as TrekerApp
    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = {
                    if (AppNav.canGoUp) IconButton(onClick = { AppNav.up() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = tr("Navigate up"))
                    }
                },
                title = { Text(AppNav.title, fontSize = 22.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, modifier = Modifier.semantics { heading() }) },
                actions = {
                    androidx.compose.material3.OutlinedButton(onClick = { app.togglePause() },
                        border = androidx.compose.foundation.BorderStroke(2.dp, androidx.compose.material3.MaterialTheme.colorScheme.primary),
                        modifier = Modifier.padding(end = 8.dp)) {
                        Text(if (app.settings.liveExploration) tr("Pause") else tr("Resume"), fontSize = 18.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    }
                },
                colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(
                    containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            NavigationBar(containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surface) {
                for (t in Tab.entries) {
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { AppNav.tab.value = t },
                        icon = {
                            Icon(when (t) {
                                Tab.EXPLORE -> Icons.Filled.Explore
                                Tab.BROWSE -> Icons.Filled.Map
                                Tab.ROUTES -> Icons.Filled.Directions
                                Tab.FAVORITES -> Icons.Filled.Star
                                Tab.HELP -> Icons.Filled.Settings
                            }, contentDescription = null)
                        },
                        label = { Text(AppNav.label(t), fontSize = 13.sp, maxLines = 2,
                            fontWeight = if (tab == t) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal) },
                        colors = androidx.compose.material3.NavigationBarItemDefaults.colors(
                            selectedIconColor = androidx.compose.material3.MaterialTheme.colorScheme.onPrimary,
                            indicatorColor = androidx.compose.material3.MaterialTheme.colorScheme.primary),
                    )
                }
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            com.willwalsh.treker.ui.FirstMapPrompt()
            com.willwalsh.treker.ui.CrossMapPrompt()
            AppNav.report.value?.let { req -> ReportDialog(req) { AppNav.report.value = null } }
            AppNav.favoriteName.value?.let { n -> com.willwalsh.treker.ui.FavoriteNameDialog(n) { AppNav.favoriteName.value = null } }
            AppNav.hours.value?.let { p -> com.willwalsh.treker.ui.HoursDialog(p) { AppNav.hours.value = null } }
            if (AppNav.camera.value != null) {
                androidx.activity.compose.BackHandler { AppNav.up() }
                com.willwalsh.treker.camera.CameraScreen(AppNav.camera.value!!)
            } else when (tab) {
                Tab.EXPLORE -> if (app.guidance.active.value) ActiveRouteScreen() else ExploreScreen()
                Tab.BROWSE -> BrowseScreen()
                Tab.ROUTES -> RoutesScreen()
                Tab.FAVORITES -> FavoritesScreen()
                Tab.HELP -> HelpSettingsScreen()
            }
        }
    }
}
