package com.willwalsh.treker

import com.willwalsh.treker.tr

import android.Manifest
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
        // Already set up before the step counter came along: ask for it once.
        else if (Build.VERSION.SDK_INT >= 29 && !app.settings.askedActivity &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
            app.settings.askedActivity = true
            askPermissions.launch(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION))
        }
        openUpdatesIfAsked(intent)
        com.willwalsh.treker.glasses.MetaGlasses.onIntent(intent)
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
    }

    /** The update notification was tapped: show Settings, Updates, with what's new. */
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
        // The step counter, to notice sooner that you're walking again after a bus or a car.
        if (Build.VERSION.SDK_INT >= 29) perms.add(Manifest.permission.ACTIVITY_RECOGNITION)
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
