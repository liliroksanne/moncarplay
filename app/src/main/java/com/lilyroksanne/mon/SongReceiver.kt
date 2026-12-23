package com.lilyroksanne.mon

import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest

/** Rola que Alice pasa directo por el Wi-Fi, sin dar la vuelta por Drive. */
internal data class SongOffer(
    val host: String, val port: Int, val token: String,
    val title: String, val ext: String, val size: Long, val sha: String
) {
    companion object {
        fun parse(host: String, json: String): SongOffer? = runCatching {
            val o = JSONObject(json)
            SongOffer(
                host, o.getInt("port"), o.getString("token"),
                o.getString("title"), o.getString("ext"), o.getLong("size"), o.getString("sha")
            )
        }.getOrNull()?.takeIf {
            it.size in 1025..MusicDownloads.MAX_BYTES && Regex("[a-f0-9]{64}").matches(it.sha) &&
                Regex("[a-z0-9]{2,5}").matches(it.ext) && it.title.isNotBlank()
        }
    }
}

internal object SongReceiver {
    /** Baja la rola a [into], comprueba que llegó entera y llama a [save]. Lanza excepción si algo falla. */
    fun <T> receive(offer: SongOffer, into: File, save: () -> T): T = open(offer).use { socket ->
        val out = socket.getOutputStream()
        out.write("${offer.token}|GET\n".toByteArray())
        val saved = runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            val input = socket.getInputStream()
            into.outputStream().use { file ->
                val buffer = ByteArray(64 * 1024)
                var left = offer.size
                while (left > 0) {
                    val n = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    check(n > 0) { "se cortó a la mitad" }
                    digest.update(buffer, 0, n)
                    file.write(buffer, 0, n)
                    left -= n
                }
            }
            check(digest.digest().joinToString("") { "%02x".format(it) } == offer.sha) { "llegó dañada" }
            save()
        }
        val answer = saved.exceptionOrNull()?.let { "no la pudo guardar: ${it.message.orEmpty().replace('\n', ' ').take(120)}" } ?: "OK"
        runCatching { out.write("$answer\n".toByteArray()) }
        saved.getOrThrow()
    }

    fun alreadyHave(offer: SongOffer) {
        open(offer).use { it.getOutputStream().write("${offer.token}|HAVE\n".toByteArray()) }
    }

    private fun open(offer: SongOffer) = Socket().apply {
        soTimeout = 15_000
        try {
            connect(InetSocketAddress(offer.host, offer.port), 5_000)
        } catch (e: Exception) {
            close()
            throw e
        }
    }
}
