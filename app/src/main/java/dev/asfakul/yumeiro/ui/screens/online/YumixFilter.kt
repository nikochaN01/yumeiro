/*
 * Yumeiro — Copyright (C) 2026 siamform
 * Licensed under the GNU General Public License v3.0 or later. See LICENSE and TRADEMARKS.md.
 * Do not remove or alter this notice.
 */
package dev.asfakul.yumeiro.ui.screens.online

import dev.asfakul.yumeiro.l10n.trPlural
import dev.asfakul.yumeiro.l10n.tr
import androidx.compose.ui.res.stringResource
import dev.asfakul.yumeiro.R
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.filled.Tune
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import dev.asfakul.yumeiro.ui.components.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.asfakul.yumeiro.online.OnlineItem
import dev.asfakul.yumeiro.ui.theme.LocalMtPalette
import dev.asfakul.yumeiro.ui.theme.yuRound

// Precompiled once (never during composition, scrolling or per call): see docs/STABILITY-R15.md.
private val RX_YUMIXFILTER_1 = Regex("[\\s._-]+")
private val RX_MARKS = Regex("\\p{M}+")

internal sealed interface SourceStatus {
    data object Loading : SourceStatus
    data object Failed : SourceStatus
    /** EXT-SETUP-1 (A3): loaded, shows nothing until set up in its own settings. */
    data object NeedsSetup : SourceStatus
    data class Ready(val titles: Int) : SourceStatus
    /** r34 item 33: not fetched yet (outside the feed's working set or the mix); picking it loads it. No spinner. */
    data object Idle : SourceStatus
}

/** r34 item 33: one row's status in Yumix's "Show videos from" ([readyTitles] null = no home on screen yet). */
internal fun yumixRowStatus(readyTitles: Int?, failed: Boolean, needsSetup: Boolean, loading: Boolean, hasMainPage: Boolean): SourceStatus = when {
    readyTitles != null -> SourceStatus.Ready(readyTitles)
    failed -> SourceStatus.Failed
    needsSetup -> SourceStatus.NeedsSetup
    loading -> SourceStatus.Loading
    !hasMainPage -> SourceStatus.Ready(0)
    else -> SourceStatus.Idle
}

/**
 * Round 10: "Show videos from" — the extension filter. A single list (radio rows) replaces the
 * horizontal strip of round shortcuts, so 30 extensions stay readable and nothing is clipped.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SourceFilterSheet(
    names: List<String>,
    selected: String?,
    status: (String) -> SourceStatus,
    onPick: (String?) -> Unit,
    onDismiss: () -> Unit,
    pins: List<String> = emptyList(),
    onTogglePin: ((String) -> Unit)? = null,
    texts: SourceFilterTexts = SourceFilterTexts.Extensions,
    label: ((String) -> String)? = null,
    /** F-21: language chip and "3 sources • CloudStream • Repo" for each extension row; null = plain rows. */
    details: ((String) -> dev.asfakul.yumeiro.online.ExtensionLabels.Label?)? = null,
    /** YF-2 (owner list 10): where each entry comes from (CloudStream, Vega, SkyStream…); null = no source chips. */
    group: ((String) -> String?)? = null,
    pinMax: Int = dev.asfakul.yumeiro.online.PinnedExtensions.MAX,
    /** H-5 (owner item 5): the extensions "All" uses when Yumeiro opens; null = the option isn't offered here. */
    defaults: Set<String>? = null,
    onSaveDefaults: ((Set<String>) -> Unit)? = null,
    /**
     * r37 item 26: where each extension was installed from ("GitHub · owner/repo"). Non-null = extensions with the
     * same name ("Aniketo", "Aniketo · Repo") fold into one entry that opens to every installed copy.
     */
    origin: ((String) -> String?)? = null,
) {
    val p = LocalMtPalette.current
    val t = texts
    var openGroups by remember { mutableStateOf(setOfNotNull(selected?.let { sameNameBase(it, names) })) }
    var openProviders by rememberSaveable { mutableStateOf(listOfNotNull(selected?.let { s -> providerOf(s, group) })) }
    var editingDefaults by rememberSaveable { mutableStateOf(false) }
    fun nameOf(id: String) = label?.invoke(id) ?: id
    // G9-8 (YF-TV-1): on TV the half-height sheet left every row below the second one off-screen,
    // and a remote cannot drag a sheet up. G15-1 (NBUG-10, ADR-031): phones too — a half-height sheet
    // stays put when the keyboard opens, so search matches sat under the keyboard. Every device opens
    // it fully (CloudStream's provider picker and Mihon's sheets do the same); the list scrolls inside it.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // Round 12: with dozens of extensions the list got long; a search narrows it as you type (accent
    // and case blind, every word must match, in any order). YF-2 (owner list 10): it sits behind a
    // search icon in the header instead of a box that is always there, so the list starts higher.
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    val groups = remember(names, group) { if (group == null) emptyList() else sourceGroups(names, group) }
    val fromSource = names
    dev.asfakul.yumeiro.ui.components.YuSheet(
        onDismissRequest = onDismiss, containerColor = p.surface, sheetState = sheetState,
        shape = dev.asfakul.yumeiro.ui.theme.Yume.shapeSheet,
        dragHandle = dev.asfakul.yumeiro.ui.components.sheetDragHandle(),
    ) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().testTag("${t.tag}_sheet")) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(t.title, color = p.textPrimary, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Text(t.subtitle(names.size), color = p.textSecondary, fontSize = 12.sp)
                }
                if (defaults != null && onSaveDefaults != null && !editingDefaults) IconButton(
                    onClick = { editingDefaults = true; searching = false; query = "" },
                    modifier = Modifier.size(48.dp).testTag("${t.tag}-defaults"),
                ) {
                    Icon(Icons.Default.Tune, stringResource(R.string.default_extensions), tint = if (defaults.isNotEmpty()) p.accent else p.textSecondary)
                }
                if (names.size >= SEARCH_FROM && !editingDefaults) IconButton(
                    onClick = { if (searching) { searching = false; query = "" } else searching = true },
                    modifier = Modifier.size(48.dp).testTag("${t.tag}-search-open"),
                ) {
                    Icon(if (searching) Icons.Default.Close else Icons.Default.Search, if (searching) tr(R.string.close_search, "Close search") else t.searchHint, tint = if (searching) p.accent else p.textSecondary)
                }
                if (selected != null) TextButton(onClick = { onPick(null) }, modifier = Modifier.testTag("${t.tag}_clear")) {
                    Text(stringResource(R.string.clear), color = p.accent, fontWeight = FontWeight.SemiBold)
                }
            }
            if (editingDefaults && defaults != null && onSaveDefaults != null) {
                DefaultsEditor(names, defaults, pins, t.tag, ::nameOf, onCancel = { editingDefaults = false }) { picked ->
                    onSaveDefaults(picked); editingDefaults = false
                }
                return@Column
            }
            // R15 Phase 5: pinned extensions first (in pin order), then the rest.
            val shown = remember(fromSource, query, pins) {
                val hits = if (label == null) filterExtensionNames(fromSource, query) else filterByTitle(fromSource, query) { nameOf(it) }
                dev.asfakul.yumeiro.online.PinnedExtensions.pinnedFirst(hits, pins)
            }
            if (searching) {
                val focus = remember { androidx.compose.ui.focus.FocusRequester() }
                dev.asfakul.yumeiro.ui.screens.watch.WatchSearchField(
                    query = query, onQuery = { query = it.take(60) }, hint = t.searchHint,
                    tag = "${t.tag}_search", modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    fieldModifier = Modifier.focusRequester(focus),
                )
                androidx.compose.runtime.LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            }
            // r44 N8 (owner): no source chips; each provider (CloudStream, Vega, Nuvio, Yumeiro…) is a heading that opens
            // to its own extensions, with how many it has, so every installed extension is one tap away.
            val pinnedShown = remember(shown, pins) { shown.count { it in pins } }
            val sectioned = onTogglePin != null && pinnedShown > 0
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp).testTag("online_filter_list"), contentPadding = PaddingValues(bottom = 16.dp)) {
                if (query.isBlank()) item("all") {
                    val mine = defaults?.count { it in names } ?: 0
                    FilterRow(null, t.allTitle, if (mine > 0) trPlural(R.plurals.your_default_extensions_mixed_in_one, mine, "Your %1\$d default extension, mixed in one feed", "Your %1\$d default extensions, mixed in one feed", mine) else t.allSub, selected == null, tagPrefix = t.tag) { onPick(null) }
                }
                if (shown.isEmpty()) item("none") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp).testTag("${t.tag}_empty")) {
                        Text(if (query.isBlank()) tr(R.string.nothing_from_this_source, "Nothing from this source") else "${t.noneCalled} \"${query.trim()}\"", color = p.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                        Text(if (query.isBlank()) tr(R.string.pick_another_source_or_show_all, "Pick another source, or show all %1\$s.", names.size) else tr(R.string.check_the_spelling_or_clear_the, "Check the spelling, or clear the search to see all %1\$s.", names.size), color = p.textSecondary, fontSize = 12.sp)
                        TextButton(onClick = { query = "" }, modifier = Modifier.testTag("${t.tag}_search_clear")) { Text(stringResource(R.string.clear_search), color = p.accent, fontWeight = FontWeight.SemiBold) }
                    }
                }
                // YF-2: with up to [pinMax] pins the favourites get their own heading (and how many are left),
                // the rest follow under "Others", so it is clear what a pin does.
                if (sectioned) item("h_pinned") { SectionHead(tr(R.string.reddit_pinned, "Pinned"), "${pins.size} of $pinMax", "${t.tag}-head-pinned") }
                val row: @Composable (String) -> Unit = { n ->
                    val sub = when (val st = status(n)) {
                        SourceStatus.Loading -> tr(R.string.loading_2, "Loading…")
                        SourceStatus.Failed -> t.failed
                        SourceStatus.NeedsSetup -> tr(R.string.needs_setup, "Needs setup")
                        is SourceStatus.Ready -> t.ready(st.titles)
                        SourceStatus.Idle -> tr(R.string.tap_to_load, "Tap to load")
                    }
                    val info = remember(n, details) { details?.invoke(n) }
                    FilterRow(
                        n, nameOf(n), sub, selected == n, details = info, loading = status(n) == SourceStatus.Loading, failed = status(n) == SourceStatus.Failed,
                        pinned = n in pins, onTogglePin = onTogglePin?.let { tp -> { tp(n) } }, tagPrefix = t.tag,
                    ) { onPick(n) }
                }
                // r37 item 26: one entry per name; a name installed from several repositories opens to all of them,
                // each with its own provider name and where it came from.
                fun androidx.compose.foundation.lazy.LazyListScope.rows(list: List<String>, section: String) {
                    // 9 Dec 2026 crash (Key "MultiMovies" was already used): a pinned extension is also listed under its
                    // provider (r44 N8), so every key carries its section; a bare name repeats in one list.
                    if (origin == null) { items(list, key = { "${section}|$it" }) { n -> row(n) }; return }
                    sameNameGroups(list, names).forEach { e ->
                        if (e.members.size == 1) item("${section}|${e.members[0]}") { row(e.members[0]) }
                        else {
                            val open = e.base in openGroups || query.isNotBlank()
                            item("g_${section}_${e.base}") {
                                SameNameHeader(e.base, e.members.size, open, e.members.any { it == selected }, t.tag) {
                                    openGroups = if (e.base in openGroups) openGroups - e.base else openGroups + e.base
                                }
                            }
                            if (open) items(e.members, key = { "${section}|m|$it" }) { n ->
                                Column(Modifier.padding(start = 20.dp).testTag("${t.tag}_member_$n")) {
                                    val st = status(n)
                                    val sub = when (st) {
                                        SourceStatus.Loading -> tr(R.string.loading_2, "Loading…")
                                        SourceStatus.Failed -> t.failed
                                        SourceStatus.NeedsSetup -> tr(R.string.needs_setup, "Needs setup")
                                        is SourceStatus.Ready -> t.ready(st.titles)
                                        SourceStatus.Idle -> tr(R.string.tap_to_load, "Tap to load")
                                    }
                                    val from = remember(n) { origin?.invoke(n) }
                                    val base = remember(n, details) { details?.invoke(n) } ?: dev.asfakul.yumeiro.online.ExtensionLabels.Label(n, null, "")
                                    val info = if (from == null) base else base.copy(line = listOf(base.line, from).filter { it.isNotBlank() }.joinToString(" • "))
                                    FilterRow(
                                        n, nameOf(n), sub, selected == n, details = info, loading = st == SourceStatus.Loading, failed = st == SourceStatus.Failed,
                                        pinned = n in pins, onTogglePin = onTogglePin?.let { tp -> { tp(n) } }, tagPrefix = t.tag,
                                    ) { onPick(n) }
                                }
                            }
                        }
                    }
                }
                val byProvider = group != null && groups.size >= 2 && query.isBlank()
                if (sectioned) rows(shown.take(pinnedShown), "p")
                val rest = if (sectioned) shown.drop(pinnedShown) else shown
                if (byProvider) {
                    // r44 N8: one heading per provider, most extensions first; a pinned extension is also under its provider.
                    val members = shown.groupBy { providerOf(it, group) }
                    if (sectioned) item("h_providers") { SectionHead(tr(R.string.r44_providers, "Providers"), null, "${t.tag}-head-providers") }
                    groups.forEach { (g, _) ->
                        val list = members[g].orEmpty()
                        if (list.isEmpty()) return@forEach
                        val open = g in openProviders
                        item("pv_$g") {
                            ProviderHeader(
                                if (g == OTHER_SOURCE) tr(R.string.other, "Other") else g, list.size, open, list.any { it == selected }, "${t.tag}_provider_$g",
                            ) { openProviders = if (open) openProviders - g else openProviders + g }
                        }
                        if (open) rows(list, "pv_$g")
                    }
                } else if (sectioned) {
                    if (rest.isNotEmpty()) item("h_others") { SectionHead(tr(R.string.others, "Others"), null, "${t.tag}-head-others") }
                    rows(rest, "o")
                } else rows(shown, "a")
            }
        }
    }
}

/** r44 N8, pure: the provider heading [n] is filed under (blank or unknown = "Other"). */
internal fun providerOf(n: String, group: ((String) -> String?)?): String =
    group?.invoke(n)?.trim()?.takeIf { it.isNotEmpty() } ?: OTHER_SOURCE

/** r44 N8: a provider heading (CloudStream, Vega…); tap opens or closes its extensions. */
@Composable
private fun ProviderHeader(name: String, count: Int, open: Boolean, holdsSelected: Boolean, tag: String, onToggle: () -> Unit) {
    val p = LocalMtPalette.current
    val bg by animateColorAsState(if (open) p.textPrimary.copy(alpha = 0.06f) else Color.Transparent, label = "provider_bg")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).clip(yuRound(16)).background(bg)
            .clickable(onClickLabel = if (open) tr(R.string.collapse, "Collapse") else tr(R.string.expand, "Expand"), onClick = onToggle)
            .heightIn(min = 56.dp).padding(horizontal = 10.dp, vertical = 8.dp)
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelAvatar(name, selected = holdsSelected, size = 40.dp, mix = false)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = p.textPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(trPlural(R.plurals.r44_provider_extensions, count, "%1\$d extension", "%1\$d extensions", count), color = if (holdsSelected) p.accent else p.textSecondary, fontSize = 12.sp, maxLines = 1)
        }
        Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null, tint = p.textSecondary, modifier = Modifier.size(22.dp))
    }
}

/** r37 item 26: the folded entry for extensions sharing [base]; tap opens or closes the installed copies. */
@Composable
private fun SameNameHeader(base: String, count: Int, open: Boolean, holdsSelected: Boolean, tag: String, onToggle: () -> Unit) {
    val p = LocalMtPalette.current
    val bg by animateColorAsState(if (holdsSelected && !open) p.accent.copy(alpha = 0.14f) else Color.Transparent, label = "group_bg")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).background(bg, yuRound(16))
            .clickable(onClickLabel = if (open) tr(R.string.collapse, "Collapse") else tr(R.string.expand, "Expand"), onClick = onToggle)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
            .testTag("${tag}_group_$base"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelAvatar(base, selected = holdsSelected, size = 40.dp, mix = false)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(base, color = p.textPrimary, fontSize = 15.sp, fontWeight = if (holdsSelected) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(tr(R.string.same_name_installed, "%1\$d installed · from different repositories", count), color = p.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(
            if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null,
            tint = p.textSecondary, modifier = Modifier.size(22.dp),
        )
    }
}

/** r37 item 26: one entry of the folded list: a single extension, or every installed copy of one name. */
internal data class SameName(val base: String, val members: List<String>)

/**
 * r37 item 26, pure: the name [n] was installed under before PIN-2 made it unique ("Aniketo · Repo", "Aniketo · 2"
 * → "Aniketo"), when that name is really shared in [all]; otherwise [n] itself.
 */
internal fun sameNameBase(n: String, all: List<String>): String {
    val cut = n.lastIndexOf(" · ")
    if (cut <= 0) return n
    val base = n.substring(0, cut)
    return if (all.any { it == base } || all.count { it != n && it.startsWith("$base · ") } > 0) base else n
}

/** r37 item 26, pure: [list] folded by [sameNameBase] (first appearance keeps the order; members in list order). */
internal fun sameNameGroups(list: List<String>, all: List<String>): List<SameName> {
    val out = LinkedHashMap<String, MutableList<String>>()
    list.forEach { n -> out.getOrPut(sameNameBase(n, all)) { ArrayList() }.add(n) }
    return out.map { (b, m) -> SameName(b, m) }
}

/**
 * r37 item 26, pure: where a repository lives, from its URL: "GitHub · owner/repo" (github.com, raw and jsDelivr
 * links), "GitLab · …", "Codeberg · …", else the host. Null for a blank or unreadable URL.
 */
internal fun repoOrigin(url: String?): String? {
    val u = url?.trim().orEmpty()
    if (u.isEmpty()) return null
    val noScheme = u.substringAfter("://", u)
    val host = noScheme.substringBefore('/').substringBefore(':').lowercase().removePrefix("www.")
    if (host.isEmpty()) return null
    val path = noScheme.substringAfter('/', "").split('/').filter { it.isNotBlank() }
    fun ownerRepo(skip: Int = 0) = path.drop(skip).take(2).takeIf { it.size == 2 }?.joinToString("/")
    return when {
        host == "github.com" || host == "raw.githubusercontent.com" -> ownerRepo()?.let { "GitHub · $it" } ?: "GitHub"
        host == "cdn.jsdelivr.net" && path.firstOrNull() == "gh" -> ownerRepo(1)?.let { "GitHub · ${it.substringBefore('@')}" } ?: "GitHub"
        host.endsWith("github.io") -> "GitHub · ${host.removeSuffix(".github.io")}"
        host == "gitlab.com" -> ownerRepo()?.let { "GitLab · $it" } ?: "GitLab"
        host == "codeberg.org" -> ownerRepo()?.let { "Codeberg · $it" } ?: "Codeberg"
        else -> host
    }
}

@Composable
private fun SectionHead(title: String, end: String?, tag: String) {
    val p = LocalMtPalette.current
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 12.dp, bottom = 4.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), color = p.textTertiary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
        if (end != null) Text(end, color = p.textTertiary, fontSize = 11.sp)
    }
}

/**
 * YF-2 (owner list 10): the sources the entries in [names] come from, most entries first (ties by name).
 * Entries without a known source count as "Other" once at least one entry has a source. Pure.
 */
internal fun sourceGroups(names: List<String>, group: (String) -> String?): List<Pair<String, Int>> {
    val counts = LinkedHashMap<String, Int>()
    var unknown = 0
    names.forEach { n -> val g = group(n)?.trim()?.takeIf { it.isNotEmpty() }; if (g == null) unknown++ else counts[g] = (counts[g] ?: 0) + 1 }
    if (counts.isEmpty()) return emptyList()
    val out = counts.entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key.lowercase() }).map { it.key to it.value }
    return if (unknown > 0) out + (OTHER_SOURCE to unknown) else out
}

/** YF-2: [names] from [source] only (null = all). "Other" holds the entries with no known source. Pure. */
internal fun filterBySource(names: List<String>, group: (String) -> String?, source: String?): List<String> = when (source) {
    null -> names
    OTHER_SOURCE -> names.filter { group(it)?.trim().isNullOrEmpty() }
    else -> names.filter { group(it)?.trim() == source }
}

internal const val OTHER_SOURCE = "Other"

/**
 * NBUG-15 (ADR-028): the words of [SourceFilterSheet], so Live TV reuses the same sheet for playlists.
 * [tag] prefixes every test tag; [Extensions] keeps Yumix exactly as it was.
 */
internal data class SourceFilterTexts(
    val tag: String,
    val title: String,
    val subtitle: (Int) -> String,
    val allTitle: String,
    val allSub: String,
    val searchHint: String,
    val noneCalled: String,
    val failed: String,
    val ready: (Int) -> String,
) {
    companion object {
        val Extensions = SourceFilterTexts(
            tag = "online_filter", title = tr(R.string.show_videos_from, "Show videos from"), subtitle = { tr(R.string.sources_on_pick_one_to_filter, "%1\$s sources on · pick one to filter Yumix", it) },
            allTitle = tr(R.string.all_extensions, "All extensions"), allSub = tr(R.string.everything_mixed_in_one_feed, "Everything mixed in one feed"), searchHint = tr(R.string.search_extensions, "Search extensions"),
            noneCalled = tr(R.string.no_extension_called, "No extension called"), failed = tr(R.string.didnt_load_open_it_to_retry, "Didn't load. Open it to retry"),
            ready = { if (it == 0) tr(R.string.search_only, "Search only") else tr(R.string.titles_on_its_home, "%1\$s titles on its home", it) },
        )
        val Playlists = SourceFilterTexts(
            tag = "live_filter", title = tr(R.string.show_videos_from, "Show videos from"), subtitle = { tr(R.string.playlists_on_pick_one_to_filter, "%1\$s playlists on · pick one to filter Live TV", it) },
            allTitle = tr(R.string.all_playlists, "All playlists"), allSub = tr(R.string.every_channel_grouped_by_category, "Every channel, grouped by category"), searchHint = tr(R.string.search_playlists, "Search playlists"),
            noneCalled = tr(R.string.no_playlist_called, "No playlist called"), failed = tr(R.string.didnt_load_retry_from_playlists, "Didn't load. Retry from Playlists"),
            ready = { "$it channels" },
        )
    }
}

/** Round 2, order 4: search is offered from one entry. YF-2: behind the header search icon, not an always-open box. */
internal const val SEARCH_FROM = 1

/** Lower-case, accent-free form used to compare extension names with what was typed. */
private fun foldName(s: String): String =
    java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(RX_MARKS, "").lowercase(java.util.Locale.ROOT)

/**
 * Extensions whose name holds every word of [query] (accent and case blind). Names that start
 * with the query come first, then the rest in their original order. Blank query = all names.
 */
internal fun filterExtensionNames(names: List<String>, query: String): List<String> {
    val words = foldName(query).split(RX_YUMIXFILTER_1).filter { it.isNotBlank() }
    if (words.isEmpty()) return names
    val hits = names.filter { n -> val f = foldName(n); words.all { it in f } }
    val first = words.first()
    return hits.sortedBy { n -> if (foldName(n).startsWith(first)) 0 else 1 }
}

/**
 * Round 13: search inside a section ("Show videos from" an extension, or a row's "See all"),
 * which can hold more than 1000 titles. Same matching as the extension search. Pure.
 */
internal fun <T> filterByTitle(items: List<T>, query: String, title: (T) -> String): List<T> {
    val words = foldName(query).split(RX_YUMIXFILTER_1).filter { it.isNotBlank() }
    if (words.isEmpty()) return items
    val first = words.first()
    return items.filter { val f = foldName(title(it)); words.all { w -> w in f } }
        .sortedBy { if (foldName(title(it)).startsWith(first)) 0 else 1 }
}

/** Most titles a section search keeps loading pages for before it asks the user to search the source. */
internal const val SECTION_SEARCH_CAP = 2000

/**
 * H-5: pick the extensions "All" uses when Yumeiro opens. Check one or more and Save (Save stays off with none
 * checked); "Use every extension" goes back to all of them.
 */
@Composable
private fun DefaultsEditor(
    names: List<String>, current: Set<String>, pins: List<String>, tag: String, nameOf: (String) -> String,
    onCancel: () -> Unit, onSave: (Set<String>) -> Unit,
) {
    val p = LocalMtPalette.current
    val picked = remember(current) { androidx.compose.runtime.mutableStateListOf<String>().apply { addAll(current.filter { it in names }) } }
    androidx.activity.compose.BackHandler { onCancel() }
    Column(Modifier.fillMaxWidth().testTag("${tag}_defaults")) {
        Text(
            stringResource(R.string.yumix_opens_with_these_pick_at),
            color = p.textSecondary, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 440.dp)) {
            items(dev.asfakul.yumeiro.online.PinnedExtensions.pinnedFirst(names, pins), key = { it }) { n ->
                val on = n in picked
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .toggleable(value = on, role = androidx.compose.ui.semantics.Role.Checkbox) { if (on) picked.remove(n) else picked.add(n) }
                        .padding(horizontal = 16.dp).testTag("${tag}_default_$n"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Checkbox(checked = on, onCheckedChange = null)
                    Spacer(Modifier.width(12.dp))
                    Text(nameOf(n), color = p.textPrimary, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onSave(emptySet()) }, modifier = Modifier.heightIn(min = 48.dp).testTag("${tag}_defaults_all")) {
                Text(stringResource(R.string.use_every_extension), color = p.textSecondary)
            }
            Spacer(Modifier.weight(1f))
            androidx.compose.material3.Button(
                onClick = { onSave(picked.toSet()) }, enabled = picked.isNotEmpty(),
                modifier = Modifier.heightIn(min = 48.dp).testTag("${tag}_defaults_save"),
            ) { Text(if (picked.isEmpty()) tr(R.string.pick_one_or_more, "Pick one or more") else "Save ${picked.size}") }
        }
    }
}

@Composable
private fun FilterRow(
    name: String?, title: String, sub: String, sel: Boolean, loading: Boolean = false, failed: Boolean = false,
    pinned: Boolean = false, onTogglePin: (() -> Unit)? = null, tagPrefix: String = "online_filter",
    details: dev.asfakul.yumeiro.online.ExtensionLabels.Label? = null, onClick: () -> Unit,
) {
    val p = LocalMtPalette.current
    val bg by animateColorAsState(if (sel) p.accent.copy(alpha = 0.14f) else Color.Transparent, label = "filter_bg")
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp).background(bg, yuRound(16))
            .selectable(selected = sel, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp)
            .testTag(if (name == null) "${tagPrefix}_all" else "${tagPrefix}_$name"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChannelAvatar(if (name == null) "All" else title, selected = sel, size = 40.dp, mix = name == null)
        Spacer(Modifier.width(12.dp))
        if (details != null) ExtensionLabelText(
            details.copy(title = title), titleColor = p.textPrimary, lineColor = if (failed) WarnColor else p.textSecondary,
            status = sub, titleWeight = if (sel) FontWeight.Bold else FontWeight.Medium, modifier = Modifier.weight(1f),
        ) else Column(Modifier.weight(1f)) {
            Text(title, color = p.textPrimary, fontSize = 15.sp, fontWeight = if (sel) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = if (failed) WarnColor else p.textSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            sel -> Icon(Icons.Default.Check, stringResource(R.string.selected), tint = p.accent, modifier = Modifier.size(22.dp))
            loading -> CircularProgressIndicator(Modifier.size(16.dp), color = p.textTertiary, strokeWidth = 2.dp)
        }
        // R15 Phase 5: pin a favourite. A 48 dp toggle of its own, so it never selects the row.
        if (onTogglePin != null && name != null) IconToggleButton(
            checked = pinned, onCheckedChange = { onTogglePin() },
            modifier = Modifier.size(48.dp).testTag("${tagPrefix}_pin_$name"),
        ) {
            Icon(
                if (pinned) Icons.Default.PushPin else Icons.Outlined.PushPin,
                if (pinned) tr(R.string.unpin, "Unpin %1\$s", title) else tr(R.string.pin, "Pin %1\$s", title),
                tint = if (pinned) p.accent else p.textTertiary, modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** Shown on top of a filtered (single-extension) page: what's active, change it, or clear it. */
@Composable
internal fun ActiveFilterBar(name: String, onChange: () -> Unit, onClear: () -> Unit) {
    val p = LocalMtPalette.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.clip(CircleShape).background(p.accent.copy(alpha = 0.14f)).border(1.dp, p.accent.copy(alpha = 0.45f), CircleShape)
                .clickable(onClickLabel = tr(R.string.change_filter, "Change filter"), onClick = onChange).padding(start = 12.dp, end = 2.dp)
                .testTag("online_filter_active"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Default.FilterList, null, tint = p.accent, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.showing, name), color = p.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            IconButton(onClick = onClear, modifier = Modifier.size(36.dp).testTag("online_filter_active_clear")) {
                Icon(Icons.Default.Close, stringResource(R.string.show_all_extensions), tint = p.textSecondary, modifier = Modifier.size(16.dp))
            }
        }
    }
}

/**
 * Round 11c: compact category chips at the top of Yumix, under the header (like YouTube's chip
 * bar). "All" shows the normal feed; any other chip switches the page to that category's titles.
 * Chips are small (32 dp tall, 13 sp) but each keeps a 48 dp touch target (G12 X8: 44 dp measured
 * 46 dp in the accessibility check, run 43754318750 api36).
 */
@Composable
internal fun CategoryBar(cats: List<Pair<YumixFeed.Category, List<OnlineItem>>>, picked: String?, onPick: (String?) -> Unit) {
    val current = cats.firstOrNull { it.first.name == picked }?.first
    LazyRow(
        Modifier.fillMaxWidth().testTag("online_categories"),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        item("all") { CategoryChip(tr(R.string.all, "All"), current == null, "online_category_all") { onPick(null) } }
        items(cats, key = { it.first.name }) { (c, _) ->
            CategoryChip(c.label, c == current, "online_category_${c.name}") { onPick(if (c == current) null else c.name) }
        }
    }
}

@Composable
private fun CategoryChip(label: String, sel: Boolean, tag: String, onClick: () -> Unit) {
    val p = LocalMtPalette.current
    val bg by animateColorAsState(if (sel) p.textPrimary else p.textPrimary.copy(alpha = 0.08f), label = "cat_bg")
    Box(
        Modifier.heightIn(min = 48.dp).selectable(selected = sel, role = Role.Tab, onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.heightIn(min = 32.dp).clip(yuRound(10)).background(bg).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
            Text(label, color = if (sel) p.background else p.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/** The picked category's titles as a three-column grid (rows of [PosterCard]). */
internal fun categoryGridRows(items: List<OnlineItem>): List<List<OnlineItem>> = items.chunked(3)

@Composable
internal fun CategoryGridRow(row: List<OnlineItem>, onClick: (OnlineItem) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 5.dp).testTag("online_category_grid_row"), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        row.forEach { item -> PosterCard(item, onClick = { onClick(item) }, showSource = true, modifier = Modifier.weight(1f)) }
        repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
    }
}
