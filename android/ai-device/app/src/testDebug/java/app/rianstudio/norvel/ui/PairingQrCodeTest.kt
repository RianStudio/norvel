package app.rianstudio.norvel.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingQrCodeTest {
    @Test
    fun encodesHttpsLanAndIpv6PairingOriginsDeterministically() {
        val ipv4 = checkNotNull(encodePairingQr("https://192.168.1.88:44319"))
        val ipv4Again = checkNotNull(encodePairingQr("  https://192.168.1.88:44319  "))
        assertTrue(ipv4.size >= 21)
        assertEquals(ipv4.size, ipv4Again.size)
        assertTrue(ipv4.modules.contentEquals(ipv4Again.modules))
        assertTrue(ipv4.modules.any { it })
        assertTrue(ipv4.modules.any { !it })

        val ipv6 = encodePairingQr("https://[fd00::1]:8443")
        assertNotNull(ipv6)
        assertTrue(checkNotNull(ipv6).size >= 21)
    }

    @Test
    fun rejectsInsecureBlankOrOversizedOrigins() {
        assertNull(encodePairingQr(""))
        assertNull(encodePairingQr("   "))
        assertNull(encodePairingQr("http://192.168.1.2:8080"))
        assertNull(encodePairingQr("ftp://192.168.1.2:21"))
        assertNull(encodePairingQr("https://192.168.1.2/" + "a".repeat(500)))
    }
}
