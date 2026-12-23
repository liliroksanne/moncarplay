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

    @Test
    fun getsTheWholeSongFromAlice() {
        val song = ByteArray(200_000) { (it * 7).toByte() }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(song).joinToString("") { "%02x".format(it) }
        fun offer(port: Int, hash: String) = SongOffer.parse(
            "127.0.0.1", "{\"port\":$port,\"token\":\"t\",\"title\":\"Rola\",\"ext\":\"mp3\",\"size\":${song.size},\"sha\":\"$hash\"}"
        )
        fun trip(hash: String, sent: ByteArray): Pair<Boolean, String?> = java.net.ServerSocket(0).use { server ->
            var answer: String? = null
            val alice = kotlin.concurrent.thread {
                server.accept().use { s ->
                    val input = s.getInputStream().bufferedReader()
                    assertEquals("t|GET", input.readLine())
                    s.getOutputStream().write(sent)
                    s.shutdownOutput()
                    answer = input.readLine()
                }
            }
            val into = java.io.File.createTempFile("rola", ".mp3").apply { deleteOnExit() }
            val ok = runCatching { SongReceiver.receive(offer(server.localPort, hash)!!, into) { into.readBytes().contentEquals(song) } }
            alice.join(5_000)
            (ok.getOrNull() == true) to answer
        }
        assertEquals(true to "OK", trip(sha, song))
        assertEquals("cortada", false, trip(sha, song.copyOf(1_000)).first)
        assertEquals("dañada", false, trip("0".repeat(64), song).first)
        assertNull("nombre raro", offer(1, "../../x"))
    }
}
