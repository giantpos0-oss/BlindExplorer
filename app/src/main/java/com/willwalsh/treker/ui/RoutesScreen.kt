package com.willwalsh.treker.ui

import com.willwalsh.treker.tr

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.willwalsh.treker.TrekerApp
import com.willwalsh.treker.data.Geo
import com.willwalsh.treker.data.Offline
import com.willwalsh.treker.data.Place
import kotlinx.coroutines.launch

/** Search results stay while you move between tabs. */
object RouteSearch {
    val results = mutableStateOf<List<Place>>(emptyList())
    val note = mutableStateOf("")
}

@Composable
fun RoutesScreen() {
    val app = LocalContext.current.applicationContext as TrekerApp
    val g = app.guidance
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var query by rememberSaveable { mutableStateOf("") }
    var searching by remember { mutableStateOf(false) }
    val field = remember { FocusRequester() }

    fun search() {
        val q = query.trim()
        if (q.isEmpty()) return
        focus.clearFocus()
        searching = true
        RouteSearch.note.value = tr("Searching.")
        scope.launch {
            val here = app.location.fix.value?.pos
            val favs = app.favorites.items.filter { it.name.contains(q, ignoreCase = true) }
            val r = try {
                // A favorite matches: no need to look online as well.
                if (favs.isNotEmpty()) FindAnywhere.Result(runCatching { com.willwalsh.treker.data.Offline.search(q, here) }.getOrDefault(emptyList()), null)
                else FindAnywhere.search(q, here) { RouteSearch.note.value = tr("Nothing on your maps. Looking it up online.") }
            } catch (e: Exception) {
                RouteSearch.note.value = e.message ?: tr("Search didn't work."); searching = false
                app.speaker.say(RouteSearch.note.value, true); return@launch
            }
            // Your favorites come first: searching Home finds the Home you saved.
            val mine = favs
            val list = mine + r.places.filter { p -> mine.none { it.name == p.name && com.willwalsh.treker.data.Geo.distance(it.pos, p.pos) < 20 } }
            val note = if (mine.isNotEmpty() && r.places.isEmpty()) null else r.note
            RouteSearch.results.value = list
            RouteSearch.note.value = note ?: if (list.isEmpty()) tr("Nothing found for %1\$s.", q) else tr("%1\$s results.", list.size)
            searching = false
            app.speaker.say(RouteSearch.note.value, true)
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Heading(tr("Where to?"))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(tr("Address or place name")) },
                singleLine = true,
                modifier = Modifier.weight(1f).focusRequester(field),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
            )
            // Empties the search field and the results, and puts you back in the field to type again.
            Button(onClick = {
                query = ""; RouteSearch.results.value = emptyList(); RouteSearch.note.value = ""
                runCatching { field.requestFocus() }
                app.speaker.say(tr("Search cleared."), true)
            }, modifier = Modifier.padding(start = 8.dp).heightIn(min = 56.dp)) { Text(tr("Clear text"), fontSize = 16.sp) }
        }
        BigButton(if (searching) tr("Searching") else tr("Search")) { search() }
        if (RouteSearch.note.value.isNotBlank()) Text(RouteSearch.note.value, fontSize = 16.sp)
        val here = app.location.fix.value?.pos
        RouteSearch.results.value.forEach { p -> PlaceRow(p, here?.let { Geo.distance(it, p.pos) }, app) }
    }
}
