package com.eddyizm.tempus.lite

import com.eddyizm.tempus.ui.components.rememberReorderState
import com.eddyizm.tempus.ui.components.reorderable
import android.os.Bundle
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.fragment.NavHostFragment
import com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi
import com.bumptech.glide.integration.compose.GlideImage
import com.eddyizm.tempus.R
import com.eddyizm.tempus.helper.DriftSpotify
import com.eddyizm.tempus.ui.components.DriftDimens
import com.eddyizm.tempus.ui.components.DriftPalette
import com.eddyizm.tempus.ui.components.NameDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ------------------------------------------------------------------------------------------ Library (tab)

/** What the Library list shows; the order is the order of the chips. */
internal enum class LiteLibFilter(val label: Int, val sorts: List<LiteLibSort>) {
    PLAYLISTS(R.string.lite_playlists, listOf(LiteLibSort.CUSTOM, LiteLibSort.RECENT, LiteLibSort.AZ)),
    LIKED(R.string.lite_liked, listOf(LiteLibSort.RECENT, LiteLibSort.AZ, LiteLibSort.ARTIST)),
    ARTISTS(R.string.lite_artists, listOf(LiteLibSort.RECENT, LiteLibSort.AZ)),
    DOWNLOADED(R.string.fixl_lib_downloaded, listOf(LiteLibSort.RECENT, LiteLibSort.AZ, LiteLibSort.ARTIST)),
}

/** CUSTOM = the order you dragged your playlists into. */
internal enum class LiteLibSort { CUSTOM, RECENT, AZ, ARTIST }

private fun sortLabel(f: LiteLibFilter, s: LiteLibSort): Int = when (s) {
    LiteLibSort.CUSTOM -> R.string.fixl_sort_custom
    LiteLibSort.RECENT -> if (f == LiteLibFilter.LIKED || f == LiteLibFilter.DOWNLOADED) R.string.fixl_sort_recently_added else R.string.fixl_sort_recent
    LiteLibSort.AZ -> R.string.fixl_sort_az
    LiteLibSort.ARTIST -> R.string.lite_artist
}

/** The chip and the sort of each chip, kept across restarts (SharedPreferences: read from memory after the first load). */
private object LibPrefs {
    private const val KEY_FILTER = "lite_lib_filter"
    private const val KEY_SORT = "lite_lib_sort_"
    private val prefs get() = com.eddyizm.tempus.App.getInstance().preferences

    fun filter(): LiteLibFilter = runCatching { LiteLibFilter.valueOf(prefs.getString(KEY_FILTER, null)!!) }.getOrDefault(LiteLibFilter.PLAYLISTS)
    fun setFilter(f: LiteLibFilter) = prefs.edit().putString(KEY_FILTER, f.name).apply()

    fun sort(f: LiteLibFilter): LiteLibSort = runCatching { LiteLibSort.valueOf(prefs.getString(KEY_SORT + f.name, null)!!) }.getOrNull()
        ?.takeIf { it in f.sorts } ?: f.sorts.first()
    fun setSort(f: LiteLibFilter, s: LiteLibSort) = prefs.edit().putString(KEY_SORT + f.name, s.name).apply()
}

private fun azOrder(): java.text.Collator = java.text.Collator.getInstance().apply { strength = java.text.Collator.PRIMARY }

private fun sortTracks(list: List<LiteTracks.T>, s: LiteLibSort): List<LiteTracks.T> {
    val az = azOrder()
    return when (s) {
        LiteLibSort.AZ -> list.sortedWith { a, b -> az.compare(a.title, b.title) }
        LiteLibSort.ARTIST -> list.sortedWith { a, b -> az.compare(a.artist, b.artist).let { if (it != 0) it else az.compare(a.title, b.title) } }
        // liked() and downloaded() already come most recent first
        else -> list
    }
}

private const val KEY_LIKED = "liked"
private const val KEY_NEW = "new"
private const val PL = "pl:"

class LiteLibraryFragment : LiteFragment() {

    private fun nav(dest: Int, args: Bundle? = null) {
        runCatching { NavHostFragment.findNavController(this).navigate(dest, args) }
    }

    private fun openLiked() = nav(R.id.playlistPageFragment, Bundle().apply { putString(LitePlaylistPageFragment.ARG, LitePlaylistPageFragment.LIKED) })

    @Composable
    override fun Screen() {
        var filterName by rememberSaveable { mutableStateOf(LibPrefs.filter().name) }
        val filter = LiteLibFilter.valueOf(filterName)
        // one saved sort per chip, so switching chips keeps each one's order
        val sorts = LiteLibFilter.entries.associateWith { f ->
            // key(): rememberSaveable in a loop needs a distinct key per chip, or the saved values collide
            androidx.compose.runtime.key(f.name) { rememberSaveable { mutableStateOf(LibPrefs.sort(f).name) } }
        }
        val sortState = sorts.getValue(filter)
        val sort = LiteLibSort.valueOf(sortState.value)

        // null = not read yet (the first read of the song index touches the disk): no empty state flashes meanwhile
        var own by remember { mutableStateOf<List<LitePlaylists.P>?>(null) }
        var saved by remember { mutableStateOf<List<DriftSpotify.Followed>>(emptyList()) }
        var liked by remember { mutableStateOf<List<LiteTracks.T>?>(null) }
        var downloaded by remember { mutableStateOf<List<LiteTracks.T>?>(null) }
        var artists by remember { mutableStateOf<List<DriftSpotify.Entry>?>(null) }
        var discover by remember { mutableStateOf<List<LiteCatalog.ArtistHit>>(emptyList()) }
        var discoverOpen by remember { mutableStateOf(false) }
        var tick by remember { mutableIntStateOf(0) }
        fun reload() { tick++ }

        // a song that just finished downloading shows up right away
        val queue by LiteDownloads.items.collectAsState()
        val doneCount = queue.count { it.state == LiteDownloads.S.DONE }
        LaunchedEffect(tick, doneCount) {
            val o = withContext(Dispatchers.IO) { LitePlaylists.all() }
            val s = withContext(Dispatchers.IO) { LiteCatalog.followed() }
            val l = withContext(Dispatchers.IO) { LiteTracks.liked() }
            val d = withContext(Dispatchers.IO) { LiteTracks.downloaded() }
            val a = withContext(Dispatchers.IO) { LiteCatalog.followedArtists() }
            own = o; saved = s; liked = l; downloaded = d; artists = a
        }
        // discover can hit the network: only once the Artists chip is open
        LaunchedEffect(filter == LiteLibFilter.ARTISTS) {
            if (filter == LiteLibFilter.ARTISTS && discover.isEmpty()) { val r = withContext(Dispatchers.IO) { LiteCatalog.discover() }; discover = r }
        }

        var creating by remember { mutableStateOf(false) }
        var newName by remember { mutableStateOf("") }
        if (creating) NameDialog(stringResource(R.string.lite_new_playlist), newName, { newName = it }, stringResource(R.string.lite_create), { creating = false },
            taken = { LitePlaylists.nameTaken(it) }) {
            val id = LitePlaylists.create(newName); creating = false; newName = ""; reload(); openPlaylist(id)
        }

        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()
        // your playlists, in Custom order: long-press one and drag it
        val reorder = rememberReorderState(listState,
            canMove = { k -> filterName == LiteLibFilter.PLAYLISTS.name && sorts.getValue(LiteLibFilter.PLAYLISTS).value == LiteLibSort.CUSTOM.name &&
                k is String && k.startsWith(PL) && own.orEmpty().any { it.id == k.removePrefix(PL) } },
            onMove = { a, b ->
                val l = own.orEmpty()
                val from = l.indexOfFirst { PL + it.id == a }; val to = l.indexOfFirst { PL + it.id == b }
                // each step only reorders in memory; the file is written once, when the drag ends
                if (from >= 0 && to >= 0) { LitePlaylists.movePlaylist(from, to, persist = false); own = LitePlaylists.all() }
            },
            onDone = { LitePlaylists.commitAsync() })

        if (discoverOpen) {
            DisposableEffect(Unit) {
                val cb = object : androidx.activity.OnBackPressedCallback(true) { override fun handleOnBackPressed() { discoverOpen = false; reload() } }
                requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, cb)
                onDispose { cb.remove() }
            }
            DiscoverGrid(discover, back = { discoverOpen = false; reload() }) { a -> open("dzartist:${a.id}", a.name, a.picture) }
            return
        }

        Column(Modifier.fillMaxSize().background(LBg)) {
            Row(Modifier.statusBarsPadding().padding(start = 16.dp, top = 12.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.lite_library), color = LHi, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                SettingsButton()
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(LiteLibFilter.entries.toList(), key = { it.name }) { f ->
                    LibChip(stringResource(f.label), f == filter) {
                        if (f != filter) {
                            filterName = f.name; LibPrefs.setFilter(f)
                            scope.launch { listState.scrollToItem(0) }
                        }
                    }
                }
            }

            // the thin row above the list: Play/Shuffle for songs, the sort on the right
            val songs: List<LiteTracks.T>? = when (filter) {
                LiteLibFilter.LIKED -> liked?.let { remember(it, sort) { sortTracks(it, sort) } }
                LiteLibFilter.DOWNLOADED -> downloaded?.let { remember(it, sort) { sortTracks(it, sort) } }
                else -> null
            }
            val showBar = when (filter) {
                LiteLibFilter.PLAYLISTS -> own.orEmpty().size + saved.size > 1
                LiteLibFilter.ARTISTS -> artists.orEmpty().size > 1
                else -> !songs.isNullOrEmpty()
            }
            if (showBar) Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!songs.isNullOrEmpty()) {
                    Pill(stringResource(R.string.lite_play_button), filled = true) { play(songs.map { it.id }, 0) }
                    // an icon, not a second pill: the row must keep room for the sort label (long in some languages)
                    RoundAction(R.drawable.ic_shuffle, stringResource(R.string.lite_shuffle)) { play(songs.map { it.id }.shuffled(), 0) }
                }
                Spacer(Modifier.weight(1f))
                val labels = filter.sorts.associateWith { stringResource(sortLabel(filter, it)) }
                SortControl(sort, labels) { s -> sortState.value = s.name; LibPrefs.setSort(filter, s); scope.launch { listState.scrollToItem(0) } }
            } else Spacer(Modifier.size(8.dp))

            LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = listState, contentPadding = PaddingValues(bottom = DriftDimens.bottomBar)) {
                when (filter) {
                    LiteLibFilter.PLAYLISTS -> {
                        val mine = own
                        if (mine != null) {
                            val az = azOrder()
                            val ownSorted = when (sort) {
                                LiteLibSort.RECENT -> mine.sortedByDescending { it.updated }
                                LiteLibSort.AZ -> mine.sortedWith { a, b -> az.compare(a.name, b.name) }
                                else -> mine
                            }
                            // follows keep the order they were saved in: newest last
                            val savedSorted = when (sort) {
                                LiteLibSort.RECENT -> saved.reversed()
                                LiteLibSort.AZ -> saved.sortedWith { a, b -> az.compare(a.entry.name, b.entry.name) }
                                else -> saved
                            }
                            val empty = mine.isEmpty() && saved.isEmpty()
                            if (!empty) item(key = KEY_NEW) { NewPlaylistRow { newName = ""; creating = true } }
                            item(key = KEY_LIKED) {
                                val n = liked?.size ?: 0
                                PlaylistRow(stringResource(R.string.fixl_liked_songs), stringResource(R.string.fixl_playlist) + " · " + pluralStringResource(R.plurals.lite_tracks, n, n),
                                    null, heart = true) { openLiked() }
                            }
                            if (empty) item(key = "empty") {
                                EmptyState(stringResource(R.string.fixl_lib_empty_playlists), stringResource(R.string.fixl_create_playlist)) { newName = ""; creating = true }
                            }
                            val custom = sort == LiteLibSort.CUSTOM
                            items(ownSorted, key = { PL + it.id }) { p ->
                                val cover = p.tracks.firstNotNullOfOrNull { LiteTracks.get(it)?.cover }
                                PlaylistRow(p.name, stringResource(R.string.fixl_playlist) + " · " + pluralStringResource(R.plurals.lite_tracks, p.tracks.size, p.tracks.size), cover,
                                    modifier = if (custom) Modifier.reorderable(reorder, PL + p.id) else Modifier) { openPlaylist(p.id) }
                            }
                            items(savedSorted, key = { "saved:" + it.entry.id }) { f ->
                                val kind = stringResource(if (f.entry.id.startsWith("dzalbum:")) R.string.lite_album else R.string.fixl_playlist)
                                val sub = if (f.entry.count > 0) kind + " · " + pluralStringResource(R.plurals.lite_tracks, f.entry.count, f.entry.count) else kind
                                val hasNew = f.hasNew
                                PlaylistRow(f.entry.name, sub, f.entry.cover,
                                    trailing = if (hasNew) ({ Box(Modifier.padding(end = 4.dp).size(8.dp).clip(CircleShape).background(LAcc)) }) else null) {
                                    open(f.entry.id, f.entry.name, f.entry.cover)
                                }
                            }
                        }
                    }
                    LiteLibFilter.LIKED, LiteLibFilter.DOWNLOADED -> {
                        val isLiked = filter == LiteLibFilter.LIKED
                        if (songs != null && songs.isEmpty()) item(key = "empty") {
                            EmptyState(stringResource(if (isLiked) R.string.fixl_lib_empty_liked else R.string.fixl_lib_empty_downloaded),
                                stringResource(R.string.fixl_find_songs)) { nav(R.id.searchFragment) }
                        }
                        val list = songs.orEmpty()
                        itemsIndexed(list, key = { _, t -> (if (isLiked) "l:" else "d:") + t.id }) { i, t ->
                            var menu by remember { mutableStateOf(false) }
                            if (menu) LiteTrackMenu(t.id, actions, { menu = false; reload() })
                            TrackRow(t.title, t.artist, t.cover, t.duration, offline = !isLiked || LiteTracks.isDownloaded(t.id), onMenu = { menu = true }) {
                                play(list.map { it.id }, i)
                            }
                        }
                    }
                    LiteLibFilter.ARTISTS -> {
                        val followed = artists
                        if (followed != null) {
                            val az = azOrder()
                            val shown = when (sort) {
                                LiteLibSort.AZ -> followed.sortedWith { a, b -> az.compare(a.name, b.name) }
                                // follows keep the order they were saved in: newest last
                                else -> followed.reversed()
                            }
                            if (shown.isEmpty()) item(key = "empty") {
                                EmptyState(stringResource(R.string.fixl_lib_empty_artists), stringResource(R.string.fixl_find_artists)) { nav(R.id.searchFragment) }
                            }
                            items(shown, key = { "a:" + it.id }) { a ->
                                ArtistRow(a.name, a.cover, stringResource(R.string.lite_artist)) { open(a.id, a.name, a.cover) }
                            }
                        }
                        if (discover.isNotEmpty()) {
                            item(key = "discover") {
                                Row(Modifier.fillMaxWidth().padding(top = 8.dp).clickable(onClickLabel = stringResource(R.string.lite_see_more)) { discoverOpen = true }.padding(end = 16.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.weight(1f)) { Section(stringResource(R.string.lite_discover_artists)) }
                                    Text(stringResource(R.string.lite_see_more), color = LLo, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            item(key = "discover_row") {
                                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                    items(discover.take(15), key = { it.id }) { a -> ArtistCircle(a.name, a.picture) { open("dzartist:${a.id}", a.name, a.picture) } }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Filter chip of the Library (same look as the full flavor's): accent fill when selected, glass otherwise. */
@Composable
private fun LibChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(Modifier.minimumInteractiveComponentSize(), contentAlignment = Alignment.Center) {
        Box(Modifier.clip(shape).background(if (selected) LAcc else DriftPalette.glass)
            .border(1.dp, if (selected) Color.Transparent else DriftPalette.border, shape)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(label, color = if (selected) Color(com.eddyizm.tempus.helper.DriftAccent.onAccent()) else LHi, fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
        }
    }
}

/** Small "≡ Recent" control; the menu lists the orders of the current chip. */
@Composable
private fun SortControl(current: LiteLibSort, labels: Map<LiteLibSort, String>, onPick: (LiteLibSort) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val accent = com.eddyizm.tempus.helper.DriftAccent.composeText
    val what = stringResource(R.string.fixl_sort)
    val now = labels[current].orEmpty()
    Box {
        Row(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(50)).clickable { open = true }
            .clearAndSetSemantics { contentDescription = "$what: $now"; role = Role.Button }
            .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ds_sort), null, tint = accent, modifier = Modifier.size(18.dp))
            Text(now, color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, modifier = Modifier.padding(start = 6.dp))
        }
        DropdownMenu(open, { open = false }, containerColor = DriftPalette.surface) {
            labels.forEach { (s, label) ->
                val sel = s == current
                DropdownMenuItem(
                    text = { Text(label, color = if (sel) accent else LHi, fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal) },
                    onClick = { open = false; if (!sel) onPick(s) },
                    trailingIcon = if (sel) ({ Text("✓", color = accent, fontWeight = FontWeight.Bold) }) else null,
                )
            }
        }
    }
}

/** "New playlist": first row of the Playlists chip. */
@Composable
private fun NewPlaylistRow(onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(60.dp).clip(RoundedCornerShape(6.dp)).background(LCard).border(1.dp, DriftPalette.border, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_add), null, tint = com.eddyizm.tempus.helper.DriftAccent.composeText, modifier = Modifier.size(28.dp))
        }
        Text(stringResource(R.string.lite_new_playlist), color = LHi, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
    }
}

@kotlin.OptIn(ExperimentalGlideComposeApi::class)
@Composable
private fun ArtistRow(name: String, picture: String?, sub: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(60.dp).clip(CircleShape).background(LCard), contentAlignment = Alignment.Center) {
            if (picture != null) GlideImage(picture, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(painterResource(R.drawable.ic_artists), null, tint = LLo, modifier = Modifier.size(28.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(name, color = LHi, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, color = LLo, fontSize = 13.sp, maxLines = 1)
        }
    }
}

/** An empty chip: one sentence and one action. */
@Composable
private fun EmptyState(text: String, action: String, onAction: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 36.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = LLo, fontSize = 15.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.size(16.dp))
        Pill(action, filled = true, onClick = onAction)
    }
}
