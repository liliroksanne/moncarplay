package com.lilyroksanne.mon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneSideTest {
    @Test
    fun understandsThePaletteAliceSends() {
        val line = "PALETTE|900|1|0D0A1A,141028,2C244F,F0EDFF,8A82B0,2DE2E6,FF2A6D,A82D6C"
        assertEquals(MonPalette.DARK, MonPalette.decode(line.split("|", limit = 3)[2]))
        assertEquals(MonPalette.LIGHT, MonPalette.decode(MonPalette.LIGHT.encode()))
        assertNull(MonPalette.decode("1|0D0A1A"))
        assertNull(MonPalette.decode(null))
        assertEquals(MonPalette.LIGHT, MonPalette.mix(MonPalette.DARK, MonPalette.LIGHT, 1f))
        assertTrue(MonPalette.mix(MonPalette.DARK, MonPalette.LIGHT, 0.3f).dark)
    }

    @Test
    fun keepsThePhoneTimeWithoutThePhone() {
        val mark = ClockSync.Mark(phoneMs = 1_000_000, elapsedMs = 5_000, boot = 3, offsetMs = 400_000, zone = "America/Mexico_City")
        assertEquals(mark, ClockSync.Mark.decode(mark.encode()))
        assertEquals("mismo encendido", 1_010_000, ClockSync.timeAt(mark, 77, 15_000, 3))
        assertEquals("otro encendido, el reloj siguió andando", 1_300_000, ClockSync.timeAt(mark, 900_000, 1_000, 4))
        assertEquals("el estéreo perdió su reloj", 10, ClockSync.timeAt(mark, 10, 1_000, 4))
        assertEquals(42, ClockSync.timeAt(null, 42, 1, 1))
    }
}
