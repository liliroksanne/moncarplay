package com.lilyroksanne.mon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadChatTest {
    @Test
    fun usesRecognizedAlternativeAndKeepsAlreadyKnownPrimaryCommand() {
        assertEquals("siguiente rola", RoadChat.inferSpeech(listOf("sin gente rola", "siguiente rola")))
        assertEquals("pon pausa", RoadChat.inferSpeech(listOf("pon pausa", "pon música")))
    }

    @Test
    fun completesCutOffWordsAndReusesCompatiblePartial() {
        assertEquals(RoadChat.Command.PLAY, RoadChat.command(RoadChat.inferSpeech(listOf("pon una ro"))))
        assertTrue(RoadChat.wantsFact(RoadChat.inferSpeech(listOf("dame un dato de la canci"))))
        assertEquals("siguiente rola", RoadChat.inferSpeech(listOf("siguie"), "siguiente rola"))
        assertEquals("", RoadChat.inferSpeech(emptyList(), "una frase incompleta"))
    }

    @Test
    fun doesNotTurnUnrelatedSpeechOrDownloadNamesIntoPlaybackCommands() {
        assertEquals("pon una cosa", RoadChat.inferSpeech(listOf("pon una cosa")))
        assertEquals("descarga luna", RoadChat.inferSpeech(listOf("descarga luna", "pon una rola")))
        assertFalse(RoadChat.wantsFact("dime algo"))
        assertTrue(RoadChat.wantsFact("¿Oye, Alice, cuéntame algo de esta rola?"))
    }
}
