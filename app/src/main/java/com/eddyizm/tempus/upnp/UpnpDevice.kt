package com.eddyizm.tempus.upnp

import android.util.Log
import java.io.StringReader
import java.net.URI
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

data class UpnpDevice(
    val udn: String,
    val friendlyName: String,
    val manufacturer: String,
    val modelName: String,
    val controlUrls: Map<String, String>,
    val location: String,
    val eventUrls: Map<String, String> = emptyMap(),
    val scpdUrls: Map<String, String> = emptyMap()
) {
    val avTransportControlUrl: String? get() = controlUrls[AV_TRANSPORT]

    val isRenderer: Boolean get() = avTransportControlUrl != null

    // UDN when declared, since the device may answer from another port.
    val routeId: String get() = udn.ifBlank { "$location|$friendlyName" }

    /** Sonos player id (RINCON_…) of a Sonos media renderer, null for any other device. */
    val sonosId: String? get() = SONOS_UDN.find(udn)?.groupValues?.get(1)

    /** The room name a Sonos gives its renderer ("Kitchen - Sonos Era 100 Media Renderer - RINCON_…"). */
    val roomName: String get() = friendlyName.substringBefore(" - ").ifBlank { friendlyName }

    /** Sonos topology and group volume live on the player's root device, at fixed paths of the same host. */
    val sonosBase: String? get() = if (sonosId == null) null else runCatching {
        val u = URI(location); "${u.scheme}://${u.host}:${u.port}"
    }.getOrNull()

    companion object {
        private const val TAG = "UpnpDevice"

        const val AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
        const val RENDERING_CONTROL = "urn:schemas-upnp-org:service:RenderingControl:1"
        const val GROUP_RENDERING_CONTROL = "urn:schemas-upnp-org:service:GroupRenderingControl:1"
        const val ZONE_GROUP_TOPOLOGY = "urn:schemas-upnp-org:service:ZoneGroupTopology:1"

        private val SONOS_UDN = Regex("^uuid:(RINCON_[0-9A-Fa-f]+)_MR$")

        // One device per element that declares services, since a multi zone receiver publishes one per zone.
        @JvmStatic
        fun parseDescription(xml: String, location: String): List<UpnpDevice> {
            val root = try {
                DocumentBuilderFactory.newInstance()
                    .also { it.isNamespaceAware = false }
                    .newDocumentBuilder()
                    .parse(InputSource(StringReader(xml)))
                    .documentElement
            } catch (e: Exception) {
                Log.w(TAG, "unparseable description from $location", e)
                return emptyList()
            }

            val base = directChildren(root, "URLBase").firstOrNull()
                ?.textContent?.trim()?.takeIf { it.isNotEmpty() } ?: location

            val devices = ArrayList<UpnpDevice>()
            val elements = root.getElementsByTagName("device")
            for (i in 0 until elements.length) {
                val element = elements.item(i) as? Element ?: continue
                parseDevice(element, base, location)?.let { devices += it }
            }
            return devices
        }

        /** Direct children only, or an embedded device's services and identity read as this device's own. */
        private fun parseDevice(device: Element, base: String, location: String): UpnpDevice? {
            fun own(tag: String) = directChildren(device, tag).firstOrNull()?.textContent?.trim().orEmpty()

            val controlUrls = HashMap<String, String>()
            val eventUrls = HashMap<String, String>()
            val scpdUrls = HashMap<String, String>()
            val services = directChildren(device, "serviceList").flatMap { directChildren(it, "service") }
            for (service in services) {
                val type = firstText(service, "serviceType")?.trim() ?: continue
                // An empty URL resolves to the description URL itself and would pass as an endpoint.
                fun url(tag: String) = firstText(service, tag)?.trim()?.takeIf { it.isNotEmpty() }?.let { resolve(base, it) }
                url("controlURL")?.let { controlUrls[type] = it }
                url("eventSubURL")?.let { eventUrls[type] = it }
                url("SCPDURL")?.let { scpdUrls[type] = it }
            }
            if (controlUrls.isEmpty()) return null

            return UpnpDevice(
                udn = own("UDN"),
                friendlyName = own("friendlyName"),
                manufacturer = own("manufacturer"),
                modelName = own("modelName"),
                controlUrls = controlUrls,
                location = location,
                eventUrls = eventUrls,
                scpdUrls = scpdUrls
            )
        }

        private fun directChildren(parent: Element, tag: String): List<Element> {
            val out = ArrayList<Element>()
            val children = parent.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i) as? Element ?: continue
                if (child.tagName.substringAfter(':') == tag) out += child
            }
            return out
        }

        private fun firstText(scope: Element, tag: String): String? {
            val nodes = scope.getElementsByTagName(tag)
            if (nodes.length == 0) return null
            return nodes.item(0).textContent
        }

        private fun resolve(base: String, url: String): String? = try {
            URI(base).resolve(url).toString()
        } catch (e: Exception) {
            null
        }
    }
}
