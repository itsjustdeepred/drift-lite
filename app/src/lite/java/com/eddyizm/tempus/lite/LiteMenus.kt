package com.eddyizm.tempus.lite

import com.eddyizm.tempus.ui.components.NameDialog

import com.eddyizm.tempus.ui.components.DriftPalette
import android.view.ViewGroup
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.eddyizm.tempus.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Track actions provided by the host screen (queue and artist depend on the screen). */
class TrackActions(
    val playNext: (String) -> Unit,
    val addToQueue: (String) -> Unit,
    val openArtist: (String) -> Unit,
)

/** Drift Lite: the track "⋮" menu, an icon on every entry. [extra] = removal entries (e.g. "Remove from playlist"). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiteTrackMenu(id: String, actions: TrackActions, onDismiss: () -> Unit, extra: List<Pair<String, () -> Unit>> = emptyList()) {
    val t = LiteTracks.get(id) ?: run { onDismiss(); return }
    val ctx = LocalContext.current.applicationContext
    var picker by remember { mutableStateOf(false) }
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val res = LocalContext.current
    fun toast(id: Int) = Toast.makeText(ctx, res.getString(id), Toast.LENGTH_SHORT).show()
    if (picker) { LitePlaylistPicker(listOf(id)) { picker = false; onDismiss() }; return }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state, containerColor = DriftPalette.surface) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(t.title, color = LHi, fontSize = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp))
            Text(t.artist, color = LLo, fontSize = 14.sp, maxLines = 1, modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp))
            val liked = LiteTracks.isLiked(id)
            val view = androidx.compose.ui.platform.LocalView.current
            val offline = LiteTracks.isDownloaded(id)
            // label, icon, action, closes the menu: the playlist picker keeps it open
            data class Item(val label: String, val icon: Int, val action: () -> Unit, val closes: Boolean = true)
            val items = buildList {
                add(Item(stringResource(R.string.lite_play_next), R.drawable.ic_skip_next, { com.eddyizm.tempus.ui.glass.DriftHaptics.confirm(view); actions.playNext(id); toast(R.string.lite_play_next) }))
                add(Item(stringResource(R.string.lite_add_to_queue), R.drawable.ic_queue, { com.eddyizm.tempus.ui.glass.DriftHaptics.confirm(view); actions.addToQueue(id); toast(R.string.lite_added_to_queue) }))
                add(Item(stringResource(R.string.lite_add_to_playlist), R.drawable.ic_playlist_add, { picker = true }, closes = false))
                add(Item(stringResource(if (liked) R.string.lite_unlike else R.string.lite_like), if (liked) R.drawable.ic_favorite else R.drawable.ic_favorites_outlined, {
                    com.eddyizm.tempus.ui.glass.DriftHaptics.confirm(view)
                    LiteTracks.setLiked(id, !liked)
                    com.eddyizm.tempus.util.FavoriteRegistry.set(com.eddyizm.tempus.util.FavoriteRegistry.Kind.SONG, id, !liked)
                    toast(if (liked) R.string.lite_unliked else R.string.lite_liked_done)
                }))
                add(Item(stringResource(if (offline) R.string.lite_remove_download else R.string.lite_download), if (offline) R.drawable.ic_delete else R.drawable.ic_download, {
                    if (offline) { LiteTracks.delete(id); toast(R.string.lite_download_removed) }
                    else { LiteDownloads.enqueue(listOf(id)); toast(R.string.lite_download_started) }
                }))
                add(Item(stringResource(R.string.lite_go_to_artist), R.drawable.ic_artists, { actions.openArtist(t.artist) }))
                extra.forEach { (label, action) -> add(Item(label, R.drawable.ic_minus, action)) }
            }
            items.forEach { it ->
                Row(Modifier.fillMaxWidth().clickable {
                    it.action()
                    if (it.closes) onDismiss()
                }.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(it.icon), null, tint = LHi, modifier = Modifier.size(22.dp))
                    Text(it.label, color = LHi, fontSize = 16.sp, modifier = Modifier.padding(start = 20.dp))
                }
            }
        }
    }
}

/** Pick a playlist (or create a new one) for the given tracks. */
@kotlin.OptIn(com.bumptech.glide.integration.compose.ExperimentalGlideComposeApi::class)
@Composable
fun LitePlaylistPicker(ids: List<String>, onDone: () -> Unit) {
    val ctx = LocalContext.current.applicationContext
    var creating by remember { mutableStateOf(LitePlaylists.all().isEmpty()) }
    var name by remember { mutableStateOf("") }
    val res = LocalContext.current
    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()
    if (creating) {
        NameDialog(stringResource(R.string.lite_new_playlist), name, { name = it }, confirm = stringResource(R.string.lite_create), onDismiss = onDone,
            taken = { LitePlaylists.nameTaken(it) }) {
            val pid = LitePlaylists.create(name, ids)
            toast(res.getString(R.string.lite_playlist_created, LitePlaylists.get(pid)?.name ?: name))
            onDone()
        }
        return
    }
    AlertDialog(
        onDismissRequest = onDone, containerColor = DriftPalette.surface,
        title = { Text(stringResource(R.string.lite_add_to_playlist), color = LHi) },
        text = {
            LazyColumn(Modifier.heightIn(max = 380.dp)) {
                item {
                    Row(Modifier.fillMaxWidth().clickable { creating = true }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(LAcc), contentAlignment = Alignment.Center) {
                            Text("+", color = Color.Black, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(stringResource(R.string.lite_new_playlist), color = LHi, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 12.dp))
                    }
                }
                items(LitePlaylists.all()) { p ->
                    Row(Modifier.fillMaxWidth().clickable {
                        val n = LitePlaylists.add(p.id, ids)
                        toast(res.getString(if (n == 0) R.string.lite_already_in else R.string.lite_added_to, p.name))
                        onDone()
                    }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        // cover of the first song, or the playlist icon (as in the other lists)
                        val cover = p.tracks.firstNotNullOfOrNull { LiteTracks.get(it)?.cover }
                        Box(Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(LCard), contentAlignment = Alignment.Center) {
                            if (cover != null) com.bumptech.glide.integration.compose.GlideImage(cover, null, Modifier.fillMaxSize(),
                                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
                            else androidx.compose.material3.Icon(androidx.compose.ui.res.painterResource(R.drawable.ic_playlist), null, tint = LLo, modifier = Modifier.size(22.dp))
                        }
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(p.name, color = LHi, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(pluralStringResource(R.plurals.lite_tracks, p.tracks.size, p.tracks.size), color = LLo, fontSize = 13.sp)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text(stringResource(R.string.lite_cancel), color = LLo) } },
    )
}

/** Playlist picker for non-Compose screens (track menu in the player): lives on top of the activity content. */
object LitePlaylistPickerDialog {
    @JvmStatic
    fun show(activity: androidx.activity.ComponentActivity, ids: ArrayList<String>) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val cv = ComposeView(activity)
        cv.setContent { LitePlaylistPicker(ids) { root.post { root.removeView(cv) } } }
        root.addView(cv, ViewGroup.LayoutParams(0, 0))
    }
}
