package com.eddyizm.tempus.upnp

import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

/** A Sonos group: the coordinator plays, the other members follow it in sync. */
data class SonosGroup(val coordinator: String, val members: List<Member>) {
    data class Member(val id: String, val name: String)

    val size: Int get() = members.size
    fun has(id: String?): Boolean = id != null && members.any { it.id == id }

    /** "Kitchen + Bedroom", the coordinator first. */
    val name: String get() = members.sortedBy { if (it.id == coordinator) 0 else 1 }.joinToString(" + ") { it.name }

    companion object {
        /**
         * The ZoneGroupState document. Hidden members (the second speaker of a stereo pair, a Sub, surrounds)
         * are left out: they play with their room and are never chosen on their own.
         */
        @JvmStatic
        fun parse(xml: String): List<SonosGroup> {
            if (xml.isBlank()) return emptyList()
            val root = try {
                DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
            } catch (e: Exception) {
                return emptyList()
            }
            val out = ArrayList<SonosGroup>()
            val groups = root.getElementsByTagName("ZoneGroup")
            for (i in 0 until groups.length) {
                val g = groups.item(i) as? Element ?: continue
                val coordinator = g.getAttribute("Coordinator").ifBlank { continue }
                val members = ArrayList<Member>()
                val children = g.childNodes
                for (j in 0 until children.length) {
                    val m = children.item(j) as? Element ?: continue
                    if (m.tagName != "ZoneGroupMember" || m.getAttribute("Invisible") == "1") continue
                    val id = m.getAttribute("UUID").ifBlank { continue }
                    members += Member(id, m.getAttribute("ZoneName").ifBlank { id })
                }
                if (members.isNotEmpty()) out += SonosGroup(coordinator, members)
            }
            return out
        }
    }
}
