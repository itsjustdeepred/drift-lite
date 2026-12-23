package com.eddyizm.tempus.ui.fragment

import com.eddyizm.tempus.ui.components.DriftPalette
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.NavHostFragment
import com.eddyizm.tempus.App
import com.eddyizm.tempus.BuildConfig
import com.eddyizm.tempus.R
import com.eddyizm.tempus.util.Preferences

/**
 * Drift: Spotify-like settings entry. Two quick tiles at the top, then the categories with icon,
 * title and summary; each category reopens the existing settings screen showing only that section
 * (argument [ARG_CATEGORY] = string resource of the title, the same as the preference category; not the
 * text, which no longer matches after a language change).
 */
class DriftSettingsHomeFragment : Fragment() {

    companion object {
        const val ARG_CATEGORY = "drift_settings_category"
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { SettingsHome(::open) }
        }

    private fun open(titleRes: Int) {
        val nav = NavHostFragment.findNavController(requireParentFragment())
        nav.navigate(R.id.settingsFragment, Bundle().apply { putInt(ARG_CATEGORY, titleRes) })
    }
}

/** [color]: the icon tile of the clean look. */
private data class Cat(val titleRes: Int, val summaryRes: Int, val icon: Int, val color: Long = 0xFF8E8E93)
private data class Group(val labelRes: Int, val cats: List<Cat>)

// Same order as the settings sections; summaries list entries that really exist
private val groups = listOf(
    Group(R.string.ds_group_listening, buildList {
        add(Cat(R.string.ds_playback, R.string.ds_sum_playback, R.drawable.ds_play, 0xFFFF3B30))
        add(Cat(R.string.ds_quality, R.string.ds_sum_quality, R.drawable.ds_hq, 0xFF007AFF))
        add(Cat(R.string.ds_sound, R.string.ds_sum_sound, R.drawable.ds_sound, 0xFFFF9500))
        add(Cat(R.string.ds_devices, R.string.ds_sum_devices, R.drawable.ic_drift_speaker, 0xFF5856D6))
        if (!BuildConfig.LITE) add(Cat(R.string.ds_auto, R.string.ds_sum_auto, R.drawable.ds_car, 0xFF34C759))
    }),
    Group(R.string.ds_group_library, listOf(
        Cat(R.string.ds_library, R.string.ds_sum_library, R.drawable.ds_library, 0xFFFF2D55),
        Cat(R.string.ds_offline, R.string.ds_sum_offline, R.drawable.ds_download, 0xFF30B0C7),
        Cat(R.string.ds_undertow_title, R.string.ds_sum_undertow, R.drawable.ds_server, 0xFF0A84FF),
    )),
    Group(R.string.ds_group_app, listOf(
        Cat(R.string.ds_look, R.string.ds_sum_look, R.drawable.ds_palette, 0xFFAF52DE),
        Cat(R.string.ds_privacy, R.string.ds_sum_privacy, R.drawable.ds_shield, 0xFF007AFF),
        Cat(R.string.ds_advanced, R.string.ds_sum_advanced, R.drawable.ds_tune, 0xFF8E8E93),
        Cat(R.string.ds_about, R.string.ds_sum_about, R.drawable.ds_info, 0xFF8E8E93),
    )),
)

// Drift Lite: only what is needed without a server
private val liteGroups = listOf(
    Group(R.string.ds_group_listening, listOf(
        Cat(R.string.ds_sound, R.string.ds_sum_lite_sound, R.drawable.ds_sound),
        Cat(R.string.ds_devices, R.string.ds_sum_lite_devices, R.drawable.ic_drift_speaker),
    )),
    Group(R.string.ds_group_app, listOf(
        Cat(R.string.ds_offline, R.string.ds_sum_lite_offline, R.drawable.ds_download),
        Cat(R.string.ds_look, R.string.ds_sum_lite_look, R.drawable.ds_palette),
        Cat(R.string.ds_advanced, R.string.ds_sum_lite_advanced, R.drawable.ds_tune),
    )),
)

private const val LITE_ETH = "0x601987B3ACfe5F48a8a8e4958d4949a43d007464"

private val SBgS get() = DriftPalette.grouped
private val SCardS get() = DriftPalette.surface
private val SLabel get() = if (DriftPalette.clean) SLoS else com.eddyizm.tempus.helper.DriftAccent.composeText
private val SHiS get() = DriftPalette.text
private val SLoS get() = DriftPalette.textLo
private val SAccS get() = com.eddyizm.tempus.helper.DriftAccent.compose

@Composable
private fun SettingsHome(open: (Int) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    fun it_activity() = ctx as? android.app.Activity
    val prefs = App.getInstance().preferences
    var saver by remember { mutableStateOf(prefs.getBoolean("data_saving_mode", false)) }
    // "Private session" = no scrobbling to Navidrome/Last.fm
    var privateSession by remember { mutableStateOf(!Preferences.isScrobblingEnabled()) }
    val lite = BuildConfig.LITE
    var liteName by remember { mutableStateOf(com.eddyizm.tempus.flavor.FlavorHooks.profileName.orEmpty()) }
    var editName by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(liteName) }
    val user = if (lite) liteName else Preferences.getUser().orEmpty()
    if (editName) com.eddyizm.tempus.ui.components.NameDialog(stringResource(R.string.lite_your_name), draft, { draft = it }, stringResource(R.string.lite_save), { editName = false }) {
        com.eddyizm.tempus.flavor.FlavorHooks.profileName = draft; liteName = draft.trim(); editName = false
    }

    LazyColumn(Modifier.fillMaxSize().background(SBgS).navigationBarsPadding(), contentPadding = PaddingValues(bottom = com.eddyizm.tempus.ui.components.DriftDimens.bottomBar)) {
        item {
            Text(stringResource(R.string.ds_settings), color = SHiS, fontSize = if (DriftPalette.clean) 34.sp else 28.sp, fontWeight = if (DriftPalette.clean) FontWeight.Bold else FontWeight.ExtraBold,
                modifier = Modifier.padding(start = 16.dp, top = 4.dp))
        }
        // Account on top, as a card: who you are and on which server
        item {
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(SCardS).clickable { if (lite) { draft = liteName; editName = true } else open(R.string.ds_account) }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(SAccS), contentAlignment = Alignment.Center) {
                    Text(user.take(1).uppercase().ifEmpty { "?" }, color = Color.Black, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
                Column(Modifier.padding(start = 14.dp).weight(1f)) {
                    Text(user.ifEmpty { stringResource(if (lite) R.string.lite_your_name else R.string.ds_account) }, color = SHiS, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                    if (!lite) Text(Preferences.getServer().orEmpty().removePrefix("https://").removePrefix("http://"),
                        color = SLoS, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    else Text(stringResource(R.string.lite_edit), color = SLoS, fontSize = 13.sp)
                }
                Image(painterResource(R.drawable.ds_chevron), null, colorFilter = ColorFilter.tint(SLoS), modifier = Modifier.size(22.dp))
            }
        }
        // Drift Lite: "Your music" (taste, Home sections, Last.fm)
        item { com.eddyizm.tempus.flavor.FlavorHooks.SettingsMusicCard() }
        if (!lite) item {
            // the two switches used most, without opening a page
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SCardS)) {
                QuickRow(stringResource(R.string.ds_data_saver), stringResource(R.string.settings_data_saving_mode_summary), saver, R.drawable.ds_datasaver, 0xFF34C759) {
                    saver = !saver; prefs.edit().putBoolean("data_saving_mode", saver).apply()
                }
                Box(Modifier.padding(start = 60.dp).fillMaxWidth().height(0.5.dp).background(DriftPalette.divider))
                QuickRow(stringResource(R.string.ds_private_session), stringResource(R.string.ds_private_session_summary), privateSession, R.drawable.ds_private, 0xFF636366) {
                    privateSession = !privateSession; prefs.edit().putBoolean("scrobbling", !privateSession).apply()
                }
            }
        }
        (if (lite) liteGroups else groups).forEach { g ->
            item {
                Text(stringResource(g.labelRes), color = SLabel, fontSize = if (DriftPalette.clean) 13.sp else 14.sp, fontWeight = if (DriftPalette.clean) FontWeight.Normal else FontWeight.Bold,
                    modifier = Modifier.padding(start = if (DriftPalette.clean) 32.dp else 20.dp, top = if (DriftPalette.clean) 22.dp else 14.dp, bottom = 8.dp))
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SCardS)) {
                    g.cats.forEachIndexed { i, c ->
                        if (i > 0) Box(Modifier.padding(start = if (DriftPalette.clean) 60.dp else 58.dp).fillMaxWidth().height(if (DriftPalette.clean) 0.5.dp else 1.dp).background(DriftPalette.divider))
                        Row(
                            Modifier.fillMaxWidth().clickable { open(c.titleRes) }.padding(horizontal = 16.dp, vertical = if (DriftPalette.clean) 10.dp else 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CatIcon(c.icon, c.color)
                            Column(Modifier.padding(start = if (DriftPalette.clean) 14.dp else 18.dp).weight(1f)) {
                                Text(stringResource(c.titleRes), color = SHiS, fontSize = 16.sp)
                                Text(stringResource(c.summaryRes), color = SLoS, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp))
                            }
                            Image(painterResource(R.drawable.ds_chevron), null, colorFilter = ColorFilter.tint(SLoS), modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        }
        if (lite) item {
            Text(stringResource(R.string.lite_info), color = com.eddyizm.tempus.helper.DriftAccent.composeText, fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 8.dp))
            Column(Modifier.padding(horizontal = 16.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SCardS).padding(16.dp)) {
                Text("Drift Lite " + BuildConfig.VERSION_NAME, color = SHiS, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(8.dp))
                listOf(
                    stringResource(R.string.lite_info_audio) to "YouTube Music",
                    stringResource(R.string.lite_info_catalog) to stringResource(R.string.lite_info_catalog_sources),
                    stringResource(R.string.lite_info_lyrics) to "LRCLIB",
                    stringResource(R.string.lite_info_server) to stringResource(R.string.lite_info_none),
                    stringResource(R.string.lite_info_data) to stringResource(R.string.lite_info_data_local),
                ).forEach { (k, v) ->
                    Row(Modifier.padding(vertical = 3.dp)) {
                        Text(k, color = SLoS, fontSize = 14.sp, modifier = Modifier.weight(1f))
                        Text(v, color = SHiS, fontSize = 14.sp)
                    }
                }
                val act = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
                Spacer(Modifier.height(10.dp))
                Text(stringResource(R.string.lite_update_check), color = com.eddyizm.tempus.helper.DriftAccent.composeText, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.minimumInteractiveComponentSize().clip(RoundedCornerShape(50))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { act?.let { com.eddyizm.tempus.helper.AppUpdater.check(it, manual = true) } }
                        .padding(vertical = 6.dp))
            }
        }
        item {
            // Donations (both apps): a tap opens a wallet with the address filled in, or copies it when there is none
            val ctx = androidx.compose.ui.platform.LocalContext.current
            fun copy(message: Int) {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("ETH", LITE_ETH))
                android.widget.Toast.makeText(ctx, message, android.widget.Toast.LENGTH_LONG).show()
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 22.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(SCardS)
                .clickable(role = androidx.compose.ui.semantics.Role.Button) {
                    try {
                        ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("ethereum:$LITE_ETH")))
                    } catch (e: android.content.ActivityNotFoundException) {
                        copy(R.string.drift_support_no_wallet)
                    }
                }.padding(16.dp)) {
                Text(stringResource(R.string.lite_support), color = SHiS, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                Text(stringResource(R.string.lite_support_text), color = SLoS, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp, bottom = 10.dp))
                Text(LITE_ETH, color = SHiS, fontSize = 11.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.drift_support_send), color = Color(com.eddyizm.tempus.helper.DriftAccent.onAccent()), fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(SAccS).padding(horizontal = 18.dp, vertical = 9.dp))
                    Text(stringResource(R.string.drift_support_copy), color = com.eddyizm.tempus.helper.DriftAccent.composeText, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(start = 6.dp).minimumInteractiveComponentSize().clip(RoundedCornerShape(50))
                            .clickable(role = androidx.compose.ui.semantics.Role.Button) { copy(R.string.lite_support_copied) }.padding(horizontal = 14.dp, vertical = 9.dp))
                }
            }
        }
        if (!lite) item {
            Spacer(Modifier.height(16.dp))
            val act = androidx.compose.ui.platform.LocalContext.current as? android.app.Activity
            Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Drift " + BuildConfig.VERSION_NAME, color = SLoS, fontSize = 12.sp, modifier = Modifier.weight(1f))
                Text(stringResource(R.string.lite_update_check), color = com.eddyizm.tempus.helper.DriftAccent.composeText, fontSize = 13.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.minimumInteractiveComponentSize().clip(RoundedCornerShape(50))
                        .clickable(role = androidx.compose.ui.semantics.Role.Button) { act?.let { com.eddyizm.tempus.helper.AppUpdater.check(it, manual = true) } }
                        .padding(horizontal = 8.dp, vertical = 6.dp))
            }
        }
    }
}

@Composable
private fun CatIcon(icon: Int, color: Long) {
    if (!DriftPalette.clean) Image(painterResource(icon), null, colorFilter = ColorFilter.tint(SHiS), modifier = Modifier.size(24.dp))
    else Box(Modifier.size(30.dp).clip(RoundedCornerShape(8.dp)).background(Color(color)), contentAlignment = Alignment.Center) {
        Image(painterResource(icon), null, colorFilter = ColorFilter.tint(Color.White), modifier = Modifier.size(19.dp))
    }
}

@Composable
private fun QuickRow(title: String, summary: String, on: Boolean, icon: Int, color: Long, onToggle: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, role = androidx.compose.ui.semantics.Role.Switch) { onToggle() }.padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CatIcon(icon, color)
        Column(Modifier.padding(horizontal = 14.dp).weight(1f)) {
            Text(title, color = SHiS, fontSize = 16.sp)
            Text(summary, color = SLoS, fontSize = 12.5.sp, modifier = Modifier.padding(top = 2.dp))
        }
        // same switch as the pages behind this one
        val x by androidx.compose.animation.core.animateDpAsState(if (on) 22.dp else 2.dp, label = "switch")
        val off = colorResource(R.color.drift_switch_off)
        Box(Modifier.size(50.dp, 30.dp).clip(CircleShape).background(if (on) com.eddyizm.tempus.helper.DriftAccent.composeText else off)) {
            Box(Modifier.padding(start = x, top = 2.dp).size(26.dp).clip(CircleShape).background(Color.White))
        }
    }
}
