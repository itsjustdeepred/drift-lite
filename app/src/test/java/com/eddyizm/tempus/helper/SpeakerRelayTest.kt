package com.eddyizm.tempus.helper

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeakerRelayTest {
    @Test
    fun mobileDataAndVpnAreNotTheLan() {
        for (n in listOf("rmnet_data0", "ccmni1", "tun0", "wg0", "ppp0", "v4-rmnet_data1")) assertFalse(n, SpeakerRelay.isLanName(n))
        for (n in listOf("wlan0", "eth0", "ap0", "swlan0")) assertTrue(n, SpeakerRelay.isLanName(n))
    }
}
