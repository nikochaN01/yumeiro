/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.ui.screens.tracking

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.asfakul.yumeiro.R
import dev.asfakul.yumeiro.l10n.tr
import dev.asfakul.yumeiro.network.NetworkClient
import dev.asfakul.yumeiro.tracking.TitleTrack
import dev.asfakul.yumeiro.tracking.TrackerLists
import dev.asfakul.yumeiro.tracking.TrackerLists.Service
import dev.asfakul.yumeiro.tracking.TrackerLists.Status
import dev.asfakul.yumeiro.tracking.mal.MalTrack
import dev.asfakul.yumeiro.ui.components.AppMessages
import dev.asfakul.yumeiro.ui.components.FilterPill
import dev.asfakul.yumeiro.ui.components.Icon
import dev.asfakul.yumeiro.ui.components.YuSheet
import dev.asfakul.yumeiro.ui.navigation.NavRequests
import dev.asfakul.yumeiro.ui.navigation.Screen
import dev.asfakul.yumeiro.ui.theme.DarkOutline
import dev.asfakul.yumeiro.ui.theme.GlassFill
import dev.asfakul.yumeiro.ui.theme.OnAccent
import dev.asfakul.yumeiro.ui.theme.SpotifyGreen
import dev.asfakul.yumeiro.ui.theme.TextPrimary
import dev.asfakul.yumeiro.ui.theme.TextSecondary
import dev.asfakul.yumeiro.ui.theme.TextTertiary
import dev.asfakul.yumeiro.ui.theme.yuRound
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The trackers' own tones (the same ones the Settings → Tracking cards use). */
internal fun trackerTone(s: Service): Color = when (s) {
    Service.ANILIST -> Color(0xFF3DB4F2)
    Service.MAL -> Color(0xFF2E51A2)
    Service.KITSU -> Color(0xFFFD755C)
    Service.SIMKL -> Color(0xFF3D9BE9)
    Service.TRAKT -> Color(0xFFED1C24)
}

private fun mark(s: Service) = when (s) { Service.ANILIST -> "AL"; Service.MAL -> "MAL"; Service.KITSU -> "K"; Service.SIMKL -> "S"; Service.TRAKT -> "T" }

/** Saves outlive the sheet: closing it mid-save must not cancel the write (the r44 ExtensionJobs lesson). */
private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * r44 (message 17): the "Track" button on a title page (video, manga or novel). Its badge counts the trackers this
 * title is linked on; it opens [TrackersSheet], which lists every tracker for the kind of title.
 */
@Composable
fun TrackButton(malKey: String, title: String, manga: Boolean, novel: Boolean = false, year: Int? = null, overImage: Boolean = false, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { MalTrack.ensureLoaded(context); TitleTrack.ensureLoaded(context) } }
    val mal by MalTrack.links.collectAsState()
    val all by TitleTrack.links.collectAsState()
    val linked = (all[malKey]?.size ?: 0) + (if (mal[malKey] != null) 1 else 0)
    val total = TitleTrack.services(manga).size
    var open by remember { mutableStateOf(false) }
    var malOpen by remember { mutableStateOf(false) }
    val desc = tr(R.string.tt_button_desc, "Tracking: linked on %1\$d of %2\$d trackers", linked, total)
    Box(modifier.minimumInteractiveComponentSize().size(44.dp).clip(CircleShape).background(if (overImage) Color.Black.copy(alpha = 0.40f) else Color.Transparent).clickable(onClickLabel = desc) { open = true }
        .semantics { contentDescription = desc }.testTag("track_button"), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Sync, null, tint = if (overImage) Color.White else TextPrimary, modifier = Modifier.size(if (overImage) 20.dp else 24.dp))
        if (linked > 0) Box(Modifier.align(Alignment.TopEnd).padding(2.dp).size(16.dp).clip(CircleShape).background(SpotifyGreen).testTag("track_button_count"),
            contentAlignment = Alignment.Center) { Text(linked.toString(), color = OnAccent, fontSize = 10.sp, fontWeight = FontWeight.Bold) }
    }
    if (open) TrackersSheet(malKey, title, manga, novel, year, onDismiss = { open = false }, onOpenMal = { open = false; malOpen = true })
    if (malOpen) MalTrackSheet(malKey, title, manga, novel, onDismiss = { malOpen = false })
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun TrackersSheet(key: String, title: String, manga: Boolean, novel: Boolean, year: Int?, onDismiss: () -> Unit, onOpenMal: () -> Unit) {
    YuSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("track_sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(tr(R.string.tracking, "Tracking"), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(tr(R.string.tt_hint, "What you watch or read is sent to every tracker you're signed in to. Set a status or fix the progress here."),
                color = TextTertiary, fontSize = 12.sp)
            TitleTrack.services(manga).forEach { s ->
                if (s == Service.MAL) MalRow(key, onOpenMal)
                else TrackerRow(s, key, title, manga, novel, year, onDismiss)
            }
        }
    }
}

@Composable
private fun RowHead(s: Service, state: String, stateTag: String, error: Boolean = false, trailing: @Composable () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(34.dp).clip(yuRound(10)).background(trackerTone(s)), contentAlignment = Alignment.Center) {
            Text(mark(s), color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.label, color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
            Text(state, color = if (error) MaterialTheme.colorScheme.error else TextTertiary, fontSize = 12.sp, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag(stateTag))
        }
        trailing()
    }
}

@Composable
private fun SignInButton(onDismiss: () -> Unit, tag: String) {
    TextButton(onClick = { onDismiss(); NavRequests.open(Screen.Tracking.route) }, modifier = Modifier.testTag(tag)) { Text(tr(R.string.sign_in, "Sign in")) }
}

@Composable
private fun MalRow(key: String, onOpenMal: () -> Unit) {
    val links by MalTrack.links.collectAsState()
    val link = links[key]
    val signed = TitleTrack.signedIn(Service.MAL)
    // MyAnimeList keeps its own sheet (search by id, score, rewatches, a change waits while signed out).
    Column(Modifier.fillMaxWidth().clip(yuRound(14)).background(GlassFill).clickable { onOpenMal() }.padding(12.dp).testTag("track_row_mal")) {
        RowHead(Service.MAL, when {
            link != null -> "${link.title} · ${malStateText(link)}"
            !signed -> tr(R.string.tt_not_signed, "Not signed in")
            else -> malStateText(null)
        }, "track_state_mal", link?.sync == MalTrack.Sync.FAILED) {
            TextButton(onClick = onOpenMal, modifier = Modifier.testTag("track_open_mal")) { Text(tr(R.string.tt_open, "Open")) }
        }
    }
}

/** What a tracker row knows about this title right now. */
private sealed interface RowState {
    data object Loading : RowState
    data class Ready(val entry: TrackerLists.Entry?) : RowState
    data class Failed(val code: Int?) : RowState
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackerRow(s: Service, key: String, title: String, manga: Boolean, novel: Boolean, year: Int?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val tag = s.name.lowercase()
    val signed = TitleTrack.signedIn(s)
    val all by TitleTrack.links.collectAsState()
    val link = all[key]?.get(s)
    var reload by remember { mutableIntStateOf(0) }
    var state by remember { mutableStateOf<RowState>(RowState.Loading) }
    var searching by remember { mutableStateOf(false) }
    // The list entry: the linked id, or the closest title already on the list (then linked, so the badge counts it).
    LaunchedEffect(signed, link?.id, reload) {
        if (!signed) return@LaunchedEffect
        state = RowState.Loading
        state = try {
            val list = withContext(Dispatchers.IO) { TrackerLists.cached(s, manga) ?: TrackerLists.load(context, NetworkClient.get(context), s, manga) }
            val e = TitleTrack.findInList(list, link, title, year)
            if (link == null && e != null) TitleTrack.link(context, key, s, TitleTrack.fromEntry(e))
            RowState.Ready(e)
        } catch (c: CancellationException) { throw c } catch (x: Exception) {
            RowState.Failed((x as? TrackerLists.ListError)?.code)
        }
    }
    Column(Modifier.fillMaxWidth().clip(yuRound(14)).background(GlassFill).padding(12.dp).testTag("track_row_$tag"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val st = state
        val stateText = when {
            !signed -> tr(R.string.tt_not_signed, "Not signed in")
            st is RowState.Failed && st.code == 401 -> tr(R.string.tt_sign_in_again, "%1\$s sign-in expired. Sign in again", s.label)
            st is RowState.Failed -> tr(R.string.tt_list_failed, "Couldn't read your %1\$s list", s.label)
            st is RowState.Loading -> tr(R.string.mal_searching, "Searching…")
            link == null -> tr(R.string.tt_not_linked, "Not on your list yet")
            st is RowState.Ready && st.entry == null -> "${link.title} · ${tr(R.string.tt_not_in_list, "not on your list yet")}"
            else -> "${link.title} · ${tr(R.string.tt_in_list, "On your list")}"
        }
        RowHead(s, stateText, "track_state_$tag", st is RowState.Failed) {
            when {
                !signed || (st is RowState.Failed && st.code == 401) -> SignInButton(onDismiss, "track_signin_$tag")
                st is RowState.Failed -> TextButton(onClick = { reload++ }, modifier = Modifier.testTag("track_retry_$tag")) { Text(tr(R.string.retry, "Retry")) }
                st is RowState.Ready && link != null && !searching -> TextButton(onClick = { searching = true }, modifier = Modifier.testTag("track_change_$tag")) { Text(tr(R.string.mal_change, "Change")) }
                st is RowState.Ready && link == null && !searching -> TextButton(onClick = { searching = true }, modifier = Modifier.testTag("track_find_$tag")) { Text(tr(R.string.tt_find, "Find")) }
            }
        }
        if (!signed || st !is RowState.Ready) return@Column
        if (searching) TrackerSearch(s, title, manga, novel, onPick = { h -> TitleTrack.link(context, key, s, h); searching = false; reload++ }, onCancel = { searching = false })
        else if (link != null) TrackerEditor(s, key, link, st.entry, manga, onUnlink = { TitleTrack.unlink(context, key, s) }, onSaved = { reload++ })
    }
}

@Composable
private fun TrackerSearch(s: Service, title: String, manga: Boolean, novel: Boolean, onPick: (TitleTrack.Link) -> Unit, onCancel: () -> Unit) {
    val context = LocalContext.current
    val tag = s.name.lowercase()
    var query by remember { mutableStateOf(dev.asfakul.yumeiro.tracking.v2.TrackMatch.clean(title)) }
    var hits by remember { mutableStateOf<List<TitleTrack.Link>?>(null) }
    var error by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    LaunchedEffect(query, attempt) {
        error = false
        delay(350)
        hits = null
        hits = try { withContext(Dispatchers.IO) { TitleTrack.search(NetworkClient.get(context), s, query, manga, novel) } }
        catch (c: CancellationException) { throw c } catch (_: Exception) { error = true; emptyList() }
    }
    OutlinedTextField(
        value = query, onValueChange = { query = it.take(80) }, singleLine = true,
        leadingIcon = { Icon(Icons.Default.Search, null, tint = TextTertiary) },
        placeholder = { Text(tr(R.string.search_2, "Search %1\$s", s.label), color = TextTertiary) },
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = SpotifyGreen, unfocusedBorderColor = DarkOutline, focusedTextColor = TextPrimary, unfocusedTextColor = TextPrimary),
        modifier = Modifier.fillMaxWidth().testTag("track_search_$tag"),
    )
    val list = hits
    when {
        list == null -> Text(tr(R.string.mal_searching, "Searching…"), color = TextTertiary, fontSize = 13.sp)
        error -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.tt_search_failed, "Couldn't search %1\$s", s.label), color = MaterialTheme.colorScheme.error, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { attempt++ }) { Text(tr(R.string.retry, "Retry")) }
        }
        list.isEmpty() -> Text(tr(R.string.tt_no_match, "No match. Try another title"), color = TextTertiary, fontSize = 13.sp, modifier = Modifier.testTag("track_nomatch_$tag"))
        else -> list.forEach { h ->
            Row(Modifier.fillMaxWidth().clip(yuRound(12)).background(Color.Black.copy(alpha = 0.15f)).clickable { onPick(h) }.padding(8.dp).testTag("track_hit_$tag"),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(36.dp).aspectRatio(0.7f).clip(yuRound(6)).background(Color.Black.copy(alpha = 0.2f))) {
                    if (h.poster != null) coil.compose.AsyncImage(model = h.poster, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth().aspectRatio(0.7f))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(h.title, color = TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(h.type.takeIf { it.isNotBlank() }?.uppercase(), h.year?.toString(), h.total?.let { "$it ${if (manga) "ch" else "ep"}" }).joinToString(" · "),
                        color = TextTertiary, fontSize = 11.sp)
                }
            }
        }
    }
    TextButton(onClick = onCancel, modifier = Modifier.testTag("track_search_cancel_$tag")) { Text(tr(R.string.cancel, "Cancel")) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TrackerEditor(s: Service, key: String, link: TitleTrack.Link, entry: TrackerLists.Entry?, manga: Boolean, onUnlink: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val tag = s.name.lowercase()
    val before = entry?.progress ?: 0
    val total = entry?.total ?: link.total
    var status by remember(link.id, entry) { mutableStateOf(entry?.status?.let { if (it == Status.REPEATING) Status.CURRENT else it }) }
    var progress by remember(link.id, entry) { mutableIntStateOf(before) }
    var saving by remember { mutableStateOf(false) }
    val forward = TitleTrack.forwardOnly(s)
    val changed = status != null && (status != entry?.status || progress != before)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TitleTrack.statuses(s).forEach { x ->
            FilterPill(statusText(x, manga), status == x, {
                status = x
                if (x == Status.COMPLETED && total != null) progress = total
            }, testTag = "track_status_${tag}_${x.name.lowercase()}")
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(tr(R.string.tt_progress, "Progress"), color = TextSecondary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
        IconButton(onClick = { progress = (progress - 1).coerceAtLeast(if (forward) before else 0) }, enabled = progress > (if (forward) before else 0),
            modifier = Modifier.testTag("track_minus_$tag")) { Icon(Icons.Default.Remove, "−", tint = TextPrimary) }
        Text(if (total != null) "$progress / $total" else progress.toString(), color = TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp,
            modifier = Modifier.testTag("track_progress_$tag"))
        IconButton(onClick = { progress = (progress + 1).coerceAtMost(total ?: 9999) }, modifier = Modifier.testTag("track_plus_$tag")) { Icon(Icons.Default.Add, "+", tint = TextPrimary) }
    }
    if (forward) Text(tr(R.string.tt_forward_only, "%1\$s keeps a watch history, so progress here only moves forward", s.label), color = TextTertiary, fontSize = 11.sp)
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = onUnlink, modifier = Modifier.testTag("track_unlink_$tag")) { Text(tr(R.string.mal_unlink, "Remove link"), color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.weight(1f))
        Button(onClick = {
            val st = status ?: return@Button
            saving = true
            val app = context.applicationContext
            saveScope.launch {
                val r = runCatching { TitleTrack.save(app, NetworkClient.get(app), s, link, manga, st, progress, before) }
                withContext(Dispatchers.Main) {
                    saving = false
                    r.onSuccess {
                        TitleTrack.link(app, key, s, link.copy(status = st, progress = progress))
                        AppMessages.success(app, tr(R.string.tt_saved, "Saved to %1\$s", s.label)); onSaved()
                    }.onFailure { e ->
                        val why = if ((e as? TitleTrack.TrackError)?.code == 401) tr(R.string.tt_sign_in_again, "%1\$s sign-in expired. Sign in again", s.label)
                            else if (e is java.io.IOException && e !is TitleTrack.TrackError) tr(R.string.mal_err_network, "No connection. It will sync when you're back online")
                            else e.message.orEmpty()
                        AppMessages.error(app, tr(R.string.tt_save_failed, "Couldn't save to %1\$s: %2\$s", s.label, why))
                    }
                }
            }
        }, enabled = changed && !saving, shape = yuRound(18), contentPadding = PaddingValues(horizontal = 18.dp),
            colors = ButtonDefaults.buttonColors(containerColor = SpotifyGreen, contentColor = OnAccent), modifier = Modifier.testTag("track_save_$tag")) {
            Text(if (saving) tr(R.string.tt_saving, "Saving…") else tr(R.string.save, "Save"))
        }
    }
}

@Composable
private fun statusText(s: Status, reading: Boolean): String = when (s) {
    Status.CURRENT, Status.REPEATING -> if (reading) tr(R.string.reading, "Reading") else tr(R.string.watching, "Watching")
    Status.PLANNING -> tr(R.string.tl_planning, "Planning")
    Status.COMPLETED -> tr(R.string.dt_completed, "Completed")
    Status.PAUSED -> tr(R.string.tl_paused, "Paused")
    Status.DROPPED -> tr(R.string.tl_dropped, "Dropped")
}
