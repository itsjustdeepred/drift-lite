package com.eddyizm.tempus.upnp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SonosGroupTest {
    // Shape of a real ZoneGroupState (rooms renamed), with a stereo pair's hidden half and a Sub
    private val state = """<ZoneGroupState><ZoneGroups>
        <ZoneGroup Coordinator="RINCON_A01400" ID="RINCON_A01400:1">
          <ZoneGroupMember UUID="RINCON_A01400" Location="http://192.0.2.1:1400/xml/device_description.xml" ZoneName="Kitchen"/>
          <ZoneGroupMember UUID="RINCON_B01400" Location="http://192.0.2.2:1400/xml/device_description.xml" ZoneName="Living room">
            <Satellite UUID="RINCON_S01400" ZoneName="Living room" Invisible="1"/>
          </ZoneGroupMember>
          <ZoneGroupMember UUID="RINCON_C01400" ZoneName="Living room" Invisible="1"/>
        </ZoneGroup>
        <ZoneGroup Coordinator="RINCON_D01400" ID="RINCON_D01400:2">
          <ZoneGroupMember UUID="RINCON_D01400" ZoneName="Bedroom"/>
        </ZoneGroup>
      </ZoneGroups><VanishedDevices/></ZoneGroupState>"""

    @Test
    fun groupsWithTheirVisibleSpeakers() {
        val groups = SonosGroup.parse(state)
        assertEquals(2, groups.size)
        assertEquals(listOf("RINCON_A01400", "RINCON_B01400"), groups[0].members.map { it.id })
        assertEquals("Kitchen + Living room", groups[0].name)
        assertEquals(1, groups[1].size)
    }

    @Test
    fun coordinatorNamedFirst() {
        val g = SonosGroup("RINCON_B", listOf(SonosGroup.Member("RINCON_A", "Kitchen"), SonosGroup.Member("RINCON_B", "Bedroom")))
        assertEquals("Bedroom + Kitchen", g.name)
    }

    @Test
    fun garbageIsNoGroups() {
        assertEquals(emptyList<SonosGroup>(), SonosGroup.parse("not xml"))
        assertEquals(emptyList<SonosGroup>(), SonosGroup.parse(""))
    }

    @Test
    fun sonosRendererId() {
        val d = UpnpDevice("uuid:RINCON_000E58A1B2C301400_MR", "Kitchen - Sonos Era 100 Media Renderer - RINCON_000E58A1B2C301400",
            "Sonos, Inc.", "Sonos Era 100", emptyMap(), "http://192.0.2.1:1400/xml/device_description.xml")
        assertEquals("RINCON_000E58A1B2C301400", d.sonosId)
        assertEquals("Kitchen", d.roomName)
        assertEquals("http://192.0.2.1:1400", d.sonosBase)
        assertNull(d.copy(udn = "uuid:abc").sonosId)
    }
}
