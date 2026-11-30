package com.eddyizm.tempus.helper

import com.eddyizm.tempus.ui.components.DriftPalette
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.fragment.app.FragmentActivity
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.eddyizm.tempus.R
import com.eddyizm.tempus.upnp.UpnpRouteProvider
import com.eddyizm.tempus.util.CastSupport
import com.eddyizm.tempus.util.Preferences
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Drift: Spotify-style "Play on". Phone and Bluetooth (LIVE_AUDIO), Chromecast and
 * Sonos/UPnP-DLNA renderers in a single list, in the app theme.
 *
 * Discovery runs in the background (passive) while the app is in the foreground, so the speakers
 * are already listed when the sheet opens; with the sheet open, discovery becomes active.
 */
object DriftDevices {

    private const val TAG = "drift_devices"

    @JvmStatic
    fun selector(context: Context): MediaRouteSelector {
        val b = MediaRouteSelector.Builder()
            .addControlCategory(MediaControlIntent.CATEGORY_LIVE_AUDIO)
        CastSupport.addCastCategories(context, b)
        if (Preferences.isUpnpEnabled()) b.addControlCategory(UpnpRouteProvider.CATEGORY_UPNP)
        return b.build()
    }

    private val background = object : MediaRouter.Callback() {}
    private var backgroundOn = false

    /** From MainActivity.onStart: keeps device discovery alive while the app is visible. */
    @JvmStatic
    fun startBackgroundDiscovery(context: Context) {
        if (backgroundOn) return
        runCatching {
            MediaRouter.getInstance(context.applicationContext)
                .addCallback(selector(context.applicationContext), background, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY)
            backgroundOn = true
        }
    }

    /** From MainActivity.onStop: no discovery while the app is closed (battery). */
    @JvmStatic
    fun stopBackgroundDiscovery(context: Context) {
        if (!backgroundOn) return
        runCatching { MediaRouter.getInstance(context.applicationContext).removeCallback(background) }
        backgroundOn = false
    }

    @JvmStatic
    fun show(activity: FragmentActivity) {
        val fm = activity.supportFragmentManager
        if (fm.findFragmentByTag(TAG) != null) return
        DevicesSheet().show(fm, TAG)
    }

    internal fun isRemote(r: MediaRouter.RouteInfo) = !r.isDefaultOrBluetooth

    // Outlives the sheet: a group change made of several steps must not stop half-way when the sheet is dismissed.
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /**
     * "−" on the speaker the music is sent to: the music moves to the next speaker of the group, which takes the lead.
     * That speaker leaves the group first, so it gets a route of its own; Drift then moves playback onto it (as when
     * picking any device) and the rest of the group joins it again.
     * Runs to the end even if the sheet closes meanwhile; [onChanged] is called on the main thread and may find the
     * sheet gone.
     */
    internal fun handOver(context: Context, router: MediaRouter, old: String, group: com.eddyizm.tempus.upnp.SonosGroup, onChanged: () -> Unit) {
        val app = context.applicationContext
        val next = group.members.firstOrNull { it.id != old }?.id ?: return
        val others = group.members.map { it.id }.filter { it != old && it != next }
        fun failed() = android.widget.Toast.makeText(app, R.string.drift_devices_group_failed, android.widget.Toast.LENGTH_SHORT).show()
        appScope.launch {
            try {
                if (!withContext(Dispatchers.IO) { com.eddyizm.tempus.upnp.SonosGroups.leave(next) }) { failed(); return@launch }
                var route: MediaRouter.RouteInfo? = null
                for (i in 0 until 30) {
                    route = router.routes.firstOrNull { sonosId(it) == next }
                    if (route != null) break
                    kotlinx.coroutines.delay(150)
                }
                if (route == null) { failed(); return@launch }
                route.select()
                if (others.isNotEmpty()) withContext(Dispatchers.IO) { others.forEach { com.eddyizm.tempus.upnp.SonosGroups.join(it, next) } }
            } catch (e: Exception) {
                android.util.Log.w(TAG, "hand-over failed", e)
                failed()
            } finally {
                onChanged()
            }
        }
    }

    private val BT_OUTPUTS = setOf(
        android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLE_HEADSET,
        android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER, android.media.AudioDeviceInfo.TYPE_HEARING_AID
    )

    /** Names of the Bluetooth outputs connected right now; Samsung keeps the route listed even after disconnecting. */
    internal fun connectedBluetooth(context: Context): List<String> =
        runCatching {
            (context.getSystemService(Context.AUDIO_SERVICE) as android.media.AudioManager)
                .getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
                .filter { it.type in BT_OUTPUTS }.map { it.productName?.toString().orEmpty() }
        }.getOrDefault(emptyList())

    /** A Bluetooth route counts only if a real Bluetooth output exists, with the same name when known. */
    internal fun isPresent(r: MediaRouter.RouteInfo, connected: List<String>): Boolean =
        !r.isBluetooth || connected.any { it == r.name } || (connected.isNotEmpty() && connected.all { it.isBlank() })

    internal fun icon(r: MediaRouter.RouteInfo): Int = when {
        r.isDefault -> R.drawable.ic_drift_phone
        r.isBluetooth -> if (r.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER) R.drawable.ic_drift_speaker else R.drawable.ic_drift_headphones
        r.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_TV -> R.drawable.ic_drift_tv
        r.supportsControlCategory(UpnpRouteProvider.CATEGORY_UPNP) -> R.drawable.ic_drift_speaker
        r.deviceType == MediaRouter.RouteInfo.DEVICE_TYPE_SPEAKER -> R.drawable.ic_drift_speaker
        else -> R.drawable.ic_drift_cast
    }

    // "Kitchen - Sonos Era 100 Media Renderer" -> name "Kitchen", model "Sonos Era 100"
    private val UPNP_NAME = Regex("^(.+?)\\s+-\\s+(.+?)(?:\\s+Media Renderer)?$")

    internal fun name(ctx: Context, r: MediaRouter.RouteInfo): String =
        if (r.isDefault) ctx.getString(R.string.drift_devices_this_phone)
        else UPNP_NAME.find(r.name)?.groupValues?.get(1)?.takeIf { r.supportsControlCategory(UpnpRouteProvider.CATEGORY_UPNP) } ?: r.name

    /** Sonos player id of a Sonos route (for a group, its coordinator), null otherwise. */
    internal fun sonosId(r: MediaRouter.RouteInfo): String? =
        r.extras?.getString(UpnpRouteProvider.EXTRA_SONOS_ID)?.takeIf { r.supportsControlCategory(UpnpRouteProvider.CATEGORY_UPNP) }

    internal fun groupSize(r: MediaRouter.RouteInfo): Int = r.extras?.getInt(UpnpRouteProvider.EXTRA_GROUP_SIZE, 1) ?: 1

    internal fun kind(ctx: Context, r: MediaRouter.RouteInfo): String = when {
        r.isDefault -> ctx.getString(R.string.drift_devices_phone_speaker)
        r.isBluetooth -> "Bluetooth"
        groupSize(r) > 1 -> "Sonos · " + ctx.resources.getQuantityString(R.plurals.drift_devices_speakers, groupSize(r), groupSize(r))
        r.supportsControlCategory(UpnpRouteProvider.CATEGORY_UPNP) ->
            UPNP_NAME.find(r.name)?.groupValues?.get(2)
                ?.substringBefore(" Media Renderer")?.substringBefore(" - RINCON")?.trim()?.ifBlank { null } ?: "Sonos / DLNA"
        else -> "Google Cast"
    }
}

class DevicesSheet : BottomSheetDialogFragment() {
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { DevicesContent(onDone = { dismissAllowingStateLoss() }) }
        }

    // Glass sheet: where the system can blur behind a window (Android 12+, not in power saving) the screen under
    // the sheet is blurred and the sheet turns translucent; elsewhere it stays opaque.
    override fun onStart() {
        super.onStart()
        val window = dialog?.window ?: return
        // the sheet surface (rounded top, color) is drawn by Compose
        (view?.parent as? View)?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        val blur = android.os.Build.VERSION.SDK_INT >= 31 && window.windowManager.isCrossWindowBlurEnabled
        if (blur) {
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.apply { blurBehindRadius = (22 * resources.displayMetrics.density).toInt() }
        }
        sheetGlass.value = blur
    }
}

private val sheetGlass = androidx.compose.runtime.mutableStateOf(false)

private val Green get() = DriftAccent.compose
private val Sub get() = if (DriftPalette.dark) Color(0xFFB3B3B3) else DriftPalette.textLo
private val RowBg get() = when {
    sheetGlass.value -> if (DriftPalette.dark) Color(0x1AFFFFFF) else Color(0x0F000000)
    DriftPalette.dark -> Color(0xFF2E2E34)
    else -> DriftPalette.card
}
private val SheetBg get() = when {
    sheetGlass.value -> if (DriftPalette.dark) Color(0xB817171C) else Color(0xC7FFFFFF)
    DriftPalette.dark -> Color(0xFF242429)
    else -> DriftPalette.surface
}
private val Handle get() = if (DriftPalette.dark) Color(0xFF5A5A60) else Color(0x33000000)
private val ChipBg get() = if (DriftPalette.dark) Color(0xFF3E3E44) else DriftPalette.cardHi
private val SliderTrack get() = if (DriftPalette.dark) Color(0xFF4D4D4D) else Color(0x33000000)
private val Hi get() = DriftPalette.text

@Composable
private fun DevicesContent(onDone: () -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val router = remember { MediaRouter.getInstance(ctx.applicationContext) }
    val sel = remember { DriftDevices.selector(ctx) }
    var tick by remember { mutableIntStateOf(0) }
    // Read on every open and whenever an audio output or a route comes or goes (not on every router event, which
    // include volume changes): no "ghost" Bluetooth devices that are no longer connected
    var bt by remember { androidx.compose.runtime.mutableStateOf(DriftDevices.connectedBluetooth(ctx)) }

    // Drift: Sonos groups changed (here or in the Sonos app)
    // called from the scan thread or from whichever thread changed a group: the state is written on the main one
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    DisposableEffect(Unit) {
        val l: () -> Unit = { main.post { tick++ } }
        com.eddyizm.tempus.upnp.SonosGroups.addListener(l)
        onDispose { com.eddyizm.tempus.upnp.SonosGroups.removeListener(l) }
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    fun groupChange(call: () -> Boolean) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { call() }
            if (!ok) android.widget.Toast.makeText(ctx, R.string.drift_devices_group_failed, android.widget.Toast.LENGTH_SHORT).show()
            tick++
        }
    }

    // Active discovery only while the sheet is open; every change redraws the list
    DisposableEffect(Unit) {
        val cb = object : MediaRouter.Callback() {
            override fun onRouteAdded(r: MediaRouter, route: MediaRouter.RouteInfo) { bt = DriftDevices.connectedBluetooth(ctx); tick++ }
            override fun onRouteRemoved(r: MediaRouter, route: MediaRouter.RouteInfo) { bt = DriftDevices.connectedBluetooth(ctx); tick++ }
            override fun onRouteChanged(r: MediaRouter, route: MediaRouter.RouteInfo) { tick++ }
            override fun onRouteVolumeChanged(r: MediaRouter, route: MediaRouter.RouteInfo) { tick++ }
            override fun onRouteSelected(r: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) { tick++ }
            override fun onRouteUnselected(r: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) { tick++ }
        }
        router.addCallback(sel, cb, MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        // Headphones or car connecting/disconnecting while the sheet is open
        val audio = ctx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val devices = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) { bt = DriftDevices.connectedBluetooth(ctx); tick++ }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) { bt = DriftDevices.connectedBluetooth(ctx); tick++ }
        }
        audio.registerAudioDeviceCallback(devices, main)
        onDispose { router.removeCallback(cb); audio.unregisterAudioDeviceCallback(devices) }
    }

    if (tick < 0) return  // reads tick: every router event redraws
    val selected = router.selectedRoute
    val current = if (DriftDevices.isPresent(selected, bt)) selected else router.defaultRoute
    val routes = router.routes.filter {
        it.isEnabled && it.matchesSelector(sel) && !it.isDefault && it != current && DriftDevices.isPresent(it, bt)
    }
        .sortedWith(compareBy({ it.isBluetooth }, { DriftDevices.name(ctx, it).lowercase() }))

    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)).background(SheetBg).navigationBarsPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).clip(CircleShape).background(Handle))
        Spacer(Modifier.height(18.dp))
        Text(stringResource(R.string.drift_devices_current), color = Sub, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        // name, kind and group passed as values: the route object stays the same when a group changes,
        // and Compose would skip redrawing the card
        val curSonos = DriftDevices.sonosId(current)
        CurrentDevice(current, DriftDevices.name(ctx, current), DriftDevices.kind(ctx, current),
            curSonos, com.eddyizm.tempus.upnp.SonosGroups.groupOf(curSonos), router, onDisconnect = { router.unselect(MediaRouter.UNSELECT_REASON_DISCONNECTED); onDone() },
            onRemove = { id ->
                val g = com.eddyizm.tempus.upnp.SonosGroups.groupOf(curSonos)
                if (id == curSonos && g != null && g.size > 1) DriftDevices.handOver(ctx, router, id, g) { tick++ } else groupChange { com.eddyizm.tempus.upnp.SonosGroups.leave(id) }
            })

        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.drift_devices_select), color = Hi, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            CircularProgressIndicator(Modifier.size(16.dp), color = Sub, strokeWidth = 2.dp)
        }
        Spacer(Modifier.height(8.dp))

        if (DriftDevices.isRemote(current) || current.isBluetooth) {
            DeviceRow(router.defaultRoute, stringResource(R.string.drift_devices_this_phone), connecting = false) { router.defaultRoute.select(); onDone() }
        }
        // Drift: with a Sonos playing, every other single Sonos can join it ("+")
        val coordinator = DriftDevices.sonosId(current)
        routes.forEach { r ->
            val connecting = r.connectionState == MediaRouter.RouteInfo.CONNECTION_STATE_CONNECTING
            val member = DriftDevices.sonosId(r)
            val canJoin = coordinator != null && member != null && member != coordinator && DriftDevices.groupSize(r) == 1
            DeviceRow(r, DriftDevices.name(ctx, r), connecting,
                onAdd = if (canJoin) ({ groupChange { com.eddyizm.tempus.upnp.SonosGroups.join(member!!, coordinator!!) } }) else null,
            ) { r.select(); if (!DriftDevices.isRemote(r)) onDone() }
        }
        if (routes.isEmpty()) {
            Text(stringResource(R.string.drift_devices_searching),
                color = Sub, fontSize = 14.sp, modifier = Modifier.padding(vertical = 14.dp))
        }
        Spacer(Modifier.height(12.dp))
    }
}

@Composable
private fun CurrentDevice(r: MediaRouter.RouteInfo, name: String, kind: String, sonos: String?, group: com.eddyizm.tempus.upnp.SonosGroup?,
                          router: MediaRouter, onDisconnect: () -> Unit, onRemove: (String) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(RowBg).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(DriftDevices.icon(r)), null, tint = Green, modifier = Modifier.size(30.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                // a group names every speaker: it wraps instead of being cut
                Text(name, color = Green, fontSize = 16.sp,
                    fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis, lineHeight = 20.sp)
                Text(kind, color = Sub, fontSize = 13.sp)
            }
            if (DriftDevices.isRemote(r)) {
                Text(stringResource(R.string.drift_devices_disconnect), color = Hi, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.minimumInteractiveComponentSize().clip(CircleShape).background(ChipBg)
                        .clickable(role = Role.Button) { onDisconnect() }
                        .padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }
        if (sonos != null) SonosVolumes(sonos, group, onRemove)
        else if (DriftDevices.isRemote(r) && r.volumeHandling == MediaRouter.RouteInfo.PLAYBACK_VOLUME_VARIABLE && r.volumeMax > 0) {
            var v by remember(r.id) { mutableFloatStateOf(r.volume.toFloat()) }
            Spacer(Modifier.height(6.dp))
            Slider(
                value = v, valueRange = 0f..r.volumeMax.toFloat(),
                onValueChange = { v = it; r.requestSetVolume(it.toInt()) },
                colors = SliderDefaults.colors(thumbColor = if (DriftPalette.dark) Color.White else Green, activeTrackColor = Green, inactiveTrackColor = SliderTrack),
            )
        }
    }
}

/** Sends only the newest value while one is on its way, so a dragged slider does not queue a hundred calls. */
private class Latest(private val scope: kotlinx.coroutines.CoroutineScope, private val send: (Int) -> Unit) {
    private var want: Int? = null
    private var busy = false
    fun set(v: Int) {
        synchronized(this) {
            want = v
            if (busy) return
            busy = true
        }
        scope.launch(Dispatchers.IO) {
            while (true) {
                val x = synchronized(this@Latest) { want.also { want = null } ?: run { busy = false; null } } ?: break
                send(x)
            }
        }
    }
}

/**
 * Drift: volume of a Sonos. Alone: one slider. In a group: the whole group first, then each speaker
 * with its own slider and "−" to take it out (on the lead speaker the music moves to the next one).
 */
@Composable
private fun SonosVolumes(coordinator: String, group: com.eddyizm.tempus.upnp.SonosGroup?, onRemove: (String) -> Unit) {
    val members = group?.members ?: listOf(com.eddyizm.tempus.upnp.SonosGroup.Member(coordinator, ""))
    val key = members.joinToString { it.id }
    // written on the main thread only: the speakers report from one event thread each
    val vols = remember { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    val main = remember { android.os.Handler(android.os.Looper.getMainLooper()) }
    var all by remember { androidx.compose.runtime.mutableStateOf<Int?>(null) }
    // a slider under the finger is not moved by the speakers' own (slightly late) reports
    val touched = remember { java.util.concurrent.ConcurrentHashMap<String, Long>() }
    fun busy(id: String) = System.currentTimeMillis() - (touched[id] ?: 0L) < TOUCH_MS
    var groupDirty by remember { mutableIntStateOf(0) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    androidx.compose.runtime.LaunchedEffect(key) {
        val (each, whole) = withContext(Dispatchers.IO) {
            members.mapNotNull { m -> com.eddyizm.tempus.upnp.SonosGroups.volume(m.id)?.let { m.id to it } }.toMap() to
                (if (members.size > 1) com.eddyizm.tempus.upnp.SonosGroups.groupVolume(coordinator) else null)
        }
        vols.clear()
        vols.putAll(each)
        all = whole
    }
    // the speakers report every change, whoever made it (these sliders, the volume keys, the Sonos app)
    DisposableEffect(key) {
        val watch = com.eddyizm.tempus.upnp.SonosVolumeWatch(members.map { it.id }) { id, v ->
            main.post {
                if (!busy(id)) vols[id] = v
                groupDirty++
            }
        }
        onDispose { watch.close() }
    }
    // the group level follows its speakers: asked once they have settled, not while it is being dragged
    androidx.compose.runtime.LaunchedEffect(groupDirty) {
        if (groupDirty == 0 || members.size < 2) return@LaunchedEffect
        kotlinx.coroutines.delay(250)
        while (busy(GROUP)) kotlinx.coroutines.delay(200)
        withContext(Dispatchers.IO) { com.eddyizm.tempus.upnp.SonosGroups.groupVolume(coordinator) }?.let { all = it }
    }
    val groupSender = remember(coordinator) { Latest(scope) { com.eddyizm.tempus.upnp.SonosGroups.setGroupVolume(coordinator, it) } }
    val senders = remember(key) { members.associate { m -> m.id to Latest(scope) { com.eddyizm.tempus.upnp.SonosGroups.setVolume(m.id, it) } } }
    fun setOne(id: String, x: Int) { touched[id] = System.currentTimeMillis(); vols[id] = x; senders[id]?.set(x) }
    Spacer(Modifier.height(6.dp))
    if (members.size > 1) {
        all?.let { a ->
            Text(stringResource(R.string.drift_devices_all_speakers), color = Sub, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
            VolumeSlider(a) { v -> touched[GROUP] = System.currentTimeMillis(); all = v; groupSender.set(v) }
        }
        members.sortedBy { if (it.id == coordinator) 0 else 1 }.forEach { m ->
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_drift_speaker), null, tint = Sub, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(m.name, color = Hi, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                // on the lead speaker too: the music then moves to the next one
                // the description is set here and not on the Icon, which would also mark the button as an image
                val remove = stringResource(R.string.drift_devices_remove_from_group) + ": " + m.name
                Icon(painterResource(R.drawable.ic_minus), null, tint = Hi,
                    modifier = Modifier.minimumInteractiveComponentSize().clip(CircleShape).background(ChipBg)
                        .clickable(role = Role.Button) { onRemove(m.id) }
                        .semantics { contentDescription = remove }.padding(6.dp).size(16.dp))
            }
            vols[m.id]?.let { v -> VolumeSlider(v) { x -> setOne(m.id, x) } }
        }
    } else vols[coordinator]?.let { v -> VolumeSlider(v) { x -> setOne(coordinator, x) } }
}

private const val TOUCH_MS = 1200L
private const val GROUP = "group"

@Composable
private fun VolumeSlider(value: Int, onChange: (Int) -> Unit) {
    Slider(
        value = value.toFloat(), valueRange = 0f..100f, onValueChange = { onChange(it.toInt()) },
        colors = SliderDefaults.colors(thumbColor = if (DriftPalette.dark) Color.White else Green, activeTrackColor = Green, inactiveTrackColor = SliderTrack),
    )
}

@Composable
private fun DeviceRow(r: MediaRouter.RouteInfo, name: String, connecting: Boolean, onAdd: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(enabled = !connecting) { onClick() }
            .padding(vertical = 12.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Start,
    ) {
        Icon(painterResource(DriftDevices.icon(r)), null, tint = Hi, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(name, color = Hi, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (connecting) stringResource(R.string.drift_devices_connecting) else DriftDevices.kind(LocalContext.current, r), color = Sub, fontSize = 13.sp)
        }
        if (connecting) CircularProgressIndicator(Modifier.size(18.dp), color = Green, strokeWidth = 2.dp)
        // Drift: "+" = play here too, together with the current Sonos
        else if (onAdd != null) {
            val add = stringResource(R.string.drift_devices_add_to_group) + ": " + name
            Icon(painterResource(R.drawable.ic_add), null, tint = Hi,
                modifier = Modifier.minimumInteractiveComponentSize().clip(CircleShape).background(ChipBg)
                    .clickable(role = Role.Button) { onAdd() }
                    .semantics { contentDescription = add }.padding(8.dp).size(18.dp))
        }
    }
}
