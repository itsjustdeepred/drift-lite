package com.eddyizm.tempus.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import com.eddyizm.tempus.R
import com.eddyizm.tempus.helper.SearchSuggest

/**
 * One suggestion row: clock for recent searches, library for what you have, magnifier for the online catalog.
 * Tap = search it; ↖ = put it in the field to keep typing; ✕ (recent only) = forget it.
 */
@Composable
fun SearchSuggestionRow(s: SearchSuggest.S, onPick: (SearchSuggest.S) -> Unit, onFill: (SearchSuggest.S) -> Unit, onForget: (SearchSuggest.S) -> Unit) {
    val icon = when (s.kind) {
        SearchSuggest.Kind.RECENT -> R.drawable.ds_history
        SearchSuggest.Kind.LOCAL -> R.drawable.ds_library
        SearchSuggest.Kind.ONLINE -> R.drawable.ic_search
    }
    val sub = when (s.what) {
        SearchSuggest.What.ARTIST -> stringResource(R.string.lite_artist)
        SearchSuggest.What.SONG -> listOfNotNull(stringResource(R.string.drift_suggest_song), s.artist).joinToString(" · ")
        SearchSuggest.What.ALBUM -> listOfNotNull(stringResource(R.string.lite_album), s.artist).joinToString(" · ")
        SearchSuggest.What.QUERY -> null
    }
    val hi = if (s.kind == SearchSuggest.Kind.LOCAL) com.eddyizm.tempus.helper.DriftAccent.composeText else DriftPalette.textLo
    Row(Modifier.fillMaxWidth().clickable { onPick(s) }.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(painterResource(icon), null, colorFilter = ColorFilter.tint(hi), modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(s.label, color = DriftPalette.text, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub != null) Text(sub, color = DriftPalette.textLo, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (s.kind == SearchSuggest.Kind.RECENT)
            Image(painterResource(R.drawable.ic_close), stringResource(R.string.drift_suggest_forget), colorFilter = ColorFilter.tint(DriftPalette.textLo),
                modifier = Modifier.clip(CircleShape).clickable { onForget(s) }.padding(12.dp).size(16.dp))
        else
            Text("↖", color = DriftPalette.textLo, fontSize = 18.sp, modifier = Modifier.clip(CircleShape).clickable { onFill(s) }
                .padding(horizontal = 14.dp, vertical = 6.dp))
    }
}
