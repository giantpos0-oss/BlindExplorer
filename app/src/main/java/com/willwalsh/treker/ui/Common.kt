package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import android.app.Activity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.Place
import com.willwalsh.treker.nav.TravelMode

/**
 * High contrast, for low vision and anyone who needs to tell the controls apart at a glance:
 * black background, white text, buttons in bright amber with black writing, switches as bordered
 * panels in cyan, and anything that deletes or stops in red. With the phone in light mode: white
 * background, black text, deep blue buttons with white writing.
 */
@Composable
fun TrekerTheme(content: @Composable () -> Unit) {
    val dark = androidx.compose.foundation.isSystemInDarkTheme()
    val scheme = if (dark) darkColorScheme(
        primary = Color(0xFFFFD54F), onPrimary = Color.Black,
        secondary = Color(0xFF4DD0E1), onSecondary = Color.Black,
        error = Color(0xFFFF8A80), onError = Color.Black,
        background = Color.Black, onBackground = Color.White,
        surface = Color(0xFF101010), onSurface = Color.White,
        surfaceVariant = Color(0xFF1C1C1C), onSurfaceVariant = Color.White,
        outline = Color.White, secondaryContainer = Color(0xFFFFD54F), onSecondaryContainer = Color.Black,
    ) else androidx.compose.material3.lightColorScheme(
        primary = Color(0xFF0B3D91), onPrimary = Color.White,
        secondary = Color(0xFF00695C), onSecondary = Color.White,
        error = Color(0xFFB00020), onError = Color.White,
        background = Color.White, onBackground = Color.Black,
        surface = Color(0xFFF4F4F4), onSurface = Color.Black,
        surfaceVariant = Color(0xFFE8E8E8), onSurfaceVariant = Color.Black,
        outline = Color.Black, secondaryContainer = Color(0xFF0B3D91), onSecondaryContainer = Color.White,
    )
    val base = androidx.compose.material3.Typography()
    MaterialTheme(
        colorScheme = scheme,
        typography = base.copy(
            bodyLarge = base.bodyLarge.copy(fontSize = 18.sp), bodyMedium = base.bodyMedium.copy(fontSize = 17.sp),
            titleLarge = base.titleLarge.copy(fontSize = 22.sp, fontWeight = FontWeight.Bold),
            labelLarge = base.labelLarge.copy(fontSize = 18.sp, fontWeight = FontWeight.Bold),
        ),
    ) {
        androidx.compose.material3.Surface(color = scheme.background, contentColor = scheme.onBackground, content = content)
    }
}

@Composable
fun Heading(text: String) {
    Column(Modifier.padding(top = 18.dp, bottom = 8.dp)) {
        Text(text, fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        // A bar under each heading, in the button color, so sections stand apart.
        androidx.compose.foundation.layout.Box(Modifier.padding(top = 4.dp).fillMaxWidth().heightIn(min = 3.dp, max = 3.dp)
            .background(MaterialTheme.colorScheme.primary))
    }
}

/** An on/off setting: the whole row is one switch for screen readers. */
@Composable
fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    // A bordered panel, unlike a button, with the switch in a strong color when on.
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).heightIn(min = 60.dp)
            .border(2.dp, if (checked) c.secondary else c.outline, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .background(c.surfaceVariant, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .toggleable(value = checked, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, fontSize = 18.sp, fontWeight = if (checked) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null, colors = androidx.compose.material3.SwitchDefaults.colors(
            checkedThumbColor = c.onSecondary, checkedTrackColor = c.secondary, checkedBorderColor = c.outline,
            uncheckedThumbColor = c.outline, uncheckedTrackColor = c.surface, uncheckedBorderColor = c.outline))
    }
}

@Composable
fun BigButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    // Anything that deletes, removes or stops is red, so it can't be mistaken for an ordinary button.
    val danger = Regex("^(Delete|Remove|Stop|Clear all)\\b").containsMatchIn(label)
    Button(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().padding(vertical = 5.dp).heightIn(min = 60.dp),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
        border = androidx.compose.foundation.BorderStroke(2.dp, c.outline),
        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
            containerColor = if (danger) c.error else c.primary, contentColor = if (danger) c.onError else c.onPrimary),
    ) {
        Text(label, fontSize = 18.sp, fontWeight = FontWeight.Bold, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

/** What can be done with a place, used both as screen reader actions and in the actions dialog. */
fun placeActions(app: TrekerApp, activity: Activity?, place: Place, inFavorites: Boolean): List<Pair<String, () -> Unit>> {
    val list = ArrayList<Pair<String, () -> Unit>>()
    for (m in TravelMode.entries) list.add(tr("Start in %1\$s mode", m.label.lowercase()) to {
        AppNav.routePage.value = null
        AppNav.tab.value = Tab.EXPLORE; app.guidance.start(place, m)
    })
    // Opening hours, phone and website, when the map has them.
    if (place.hours.isNotBlank() && com.willwalsh.treker.data.Hours.parse(place.hours) != null) list.add(tr("Opening hours") to { AppNav.hours.value = place })
    if (place.phone.isNotBlank()) list.add(tr("Call %1\$s", place.phone) to { callPlace(app, activity, place) })
    if (place.website.isNotBlank()) list.add(tr("Open website") to { openWebsite(app, activity, place) })
    list.add(tr("Beacon on this place") to {
        AppNav.routePage.value = null
        AppNav.tab.value = Tab.EXPLORE; app.beacon.start(place)
    })
    list.add(tr("Virtual map exploration") to {
        AppNav.tab.value = Tab.BROWSE
        AppNav.browseFrom.value = place
    })
    list.add(tr("Report a problem with this place") to {
        AppNav.report.value = ReportRequest(place.pos, place = place)
    })
    if (inFavorites || app.favorites.contains(place)) {
        list.add(tr("Rename") to { AppNav.favoriteName.value = FavoriteNaming(place, adding = false) })
        list.add(tr("Remove from favorites") to { app.favorites.remove(place); app.speaker.say(tr("Removed %1\$s from favorites.", place.name), true) })
    } else {
        list.add(tr("Add to favorites") to { addFavorite(app, place) })
    }
    return list
}

/** Opens the phone's dialer with the place's number filled in; you press call yourself. */
fun callPlace(app: TrekerApp, activity: Activity?, place: Place) {
    val number = place.phone.filter { it.isDigit() || it == '+' }
    val intent = android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:$number"))
    val ok = runCatching {
        if (activity != null) activity.startActivity(intent)
        else app.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    app.speaker.say(if (ok) tr("Calling %1\$s, %2\$s. Press call in your phone app.", place.name, place.phone)
        else tr("%1\$s's phone number is %2\$s.", place.name, place.phone), true)
}

/** Opens the place's website in the browser. */
fun openWebsite(app: TrekerApp, activity: Activity?, place: Place) {
    val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(place.website))
    val ok = runCatching {
        if (activity != null) activity.startActivity(intent)
        else app.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    app.speaker.say(if (ok) tr("Opening the website for %1\$s.", place.name) else tr("No app can open websites on this phone."), true)
}

/** A place's opening hours, one day per line. */
@Composable
fun HoursDialog(place: Place, onDone: () -> Unit) {
    val lines = com.willwalsh.treker.data.Hours.week(place.hours).orEmpty()
    val status = com.willwalsh.treker.data.Hours.status(place.hours)
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(tr("Opening hours of %1\$s", place.name), modifier = Modifier.semantics { heading() }) },
        text = {
            Column {
                if (status != null) Text(status, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
                for (l in lines) Text(l, fontSize = 18.sp, modifier = Modifier.padding(vertical = 3.dp))
                Text(tr("Hours come from the map and can be out of date."), fontSize = 15.sp, modifier = Modifier.padding(top = 10.dp))
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text(tr("Close")) } },
    )
}

/**
 * One place in a list. With a screen reader, the actions (start in each mode, virtual map
 * exploration, add to favorites) are on the item itself; double tap opens them as buttons too.
 */
@Composable
fun PlaceRow(listed: Place, distance: Double?, app: TrekerApp, inFavorites: Boolean = false) {
    val activity = LocalContext.current as? Activity
    var showActions by remember { mutableStateOf(false) }
    // Phone, website and hours from the map, for places saved before the map had them.
    val place by produceState(listed, listed) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.willwalsh.treker.data.Offline.withContact(listed) }
    }
    val actions = placeActions(app, activity, place, inFavorites)
    // Whether it's open, worked out again each minute.
    val now by produceState(java.time.LocalDateTime.now()) {
        while (true) { kotlinx.coroutines.delay(60_000); value = java.time.LocalDateTime.now() }
    }
    val openWords = remember(place.hours, now) { com.willwalsh.treker.data.Hours.status(place.hours, now) }
    // The real distance by road or on foot, worked out in the background; the straight line until then.
    val road by produceState<Double?>(null, listed) { value = com.willwalsh.treker.nav.RoadDistance.of(app, listed) }
    val label = buildString {
        append(place.name)
        // Favorites close by (the last stretch to a door or a bench) show the straight-line distance, which
        // keeps up as you move; the distance by route is only worked out again every 200 meters.
        val nearFavorite = inFavorites && distance != null && distance < 300
        com.willwalsh.treker.nav.RoadDistance.words(app, if (nearFavorite) null else road, distance)?.let { append(", ").append(it) }
        openWords?.let { append(", ").append(it) }
        if (place.kind.isNotBlank()) append(", ").append(place.kind)
        if (place.address.isNotBlank() && place.address != place.name) append(", ").append(place.address)
    }
    Column(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(onClickLabel = tr("Show actions")) { showActions = true }
            .semantics {
                customActions = actions.map { (name, run) -> CustomAccessibilityAction(name) { run(); true } }
            }
            .padding(vertical = 10.dp)
    ) {
        Text(label, fontSize = 18.sp)
    }
    HorizontalDivider()
    if (showActions) {
        AlertDialog(
            onDismissRequest = { showActions = false },
            title = { Text(place.name) },
            text = {
                Column {
                    for ((name, run) in actions) {
                        BigButton(name) { showActions = false; run() }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showActions = false }) { Text(tr("Close")) } },
        )
    }
}

/**
 * Naming a favorite, when adding one or renaming one: the name field opens with the keyboard up and, with
 * Select the name when naming a favorite on, the whole name selected, so typing or dictating replaces it.
 * Clear text sits right next to the field, as on Where to; then Cancel and Save.
 */
@Composable
fun FavoriteNameDialog(naming: FavoriteNaming, onDone: () -> Unit) {
    val app = LocalContext.current.applicationContext as TrekerApp
    val place = naming.place
    val selectAll = app.settings.selectFavoriteName
    var name by remember {
        mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(place.name,
            if (selectAll) androidx.compose.ui.text.TextRange(0, place.name.length) else androidx.compose.ui.text.TextRange(place.name.length)))
    }
    val field = remember { androidx.compose.ui.focus.FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(150)
        runCatching { field.requestFocus() }
        keyboard?.show()
    }
    fun save() {
        val n = name.text.trim()
        if (n.isEmpty()) { app.speaker.say(tr("Type a name first."), true); return }
        if (naming.adding) {
            val added = app.favorites.add(place.copy(name = n))
            app.speaker.say(if (added) tr("Saved %1\$s to favorites.", n) else tr("%1\$s is already in your favorites.", n), true)
        } else {
            app.favorites.rename(place, n)
            app.speaker.say(tr("Renamed to %1\$s.", n), true)
        }
        keyboard?.hide()
        onDone()
    }
    AlertDialog(
        onDismissRequest = onDone,
        title = { Text(if (naming.adding) tr("Add to favorites") else tr("Rename favorite"), modifier = Modifier.semantics { heading() }) },
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.OutlinedTextField(value = name, onValueChange = { name = it },
                    label = { Text(tr("Favorite name")) }, singleLine = true,
                    modifier = Modifier.weight(1f).focusRequester(field),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Words,
                        imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { save() }))
                Button(onClick = {
                    name = androidx.compose.ui.text.input.TextFieldValue("")
                    runCatching { field.requestFocus() }
                    keyboard?.show()
                    app.speaker.say(tr("Name cleared."), true)
                }, modifier = Modifier.padding(start = 8.dp).heightIn(min = 56.dp)) { Text(tr("Clear text"), fontSize = 16.sp) }
            }
        },
        dismissButton = { TextButton(onClick = { keyboard?.hide(); onDone() }) { Text(tr("Cancel"), fontSize = 18.sp) } },
        confirmButton = { TextButton(onClick = { save() }) { Text(tr("Save"), fontSize = 18.sp) } },
    )
}
