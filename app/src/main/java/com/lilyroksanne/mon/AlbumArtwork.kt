package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import com.lilyroksanne.mon.util.MonLogger
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

internal class AlbumArtwork(private val context: Context) {
    private data class Metadata(val title: String, val artist: String, val album: String, val picture: ByteArray?)
    data class Result(val cover: Bitmap?, val genre: String?)
    private data class Release(val id: String, val group: String, val score: Int)
    private val genres = context.getSharedPreferences("MonFoundGenres", Context.MODE_PRIVATE)

    suspend fun load(track: Uri, fallbackTitle: String, needsGenre: Boolean): Result {
        val directory = File(context.cacheDir, "album-art").apply { mkdirs() }
        val key = MessageDigest.getInstance("SHA-256").digest(track.toString().toByteArray())
            .joinToString("") { "%02x".format(it) }
        val cached = File(directory, "$key.jpg")
        val cachedCover = if (cached.isFile) decodeFileCompact(cached.path) else null
        if (cachedCover != null) cached.setLastModified(System.currentTimeMillis())
        var genre = genres.getString(key, null)
        if (cachedCover != null && (!needsGenre || genre != null)) return Result(cachedCover, genre)

        val tags = readMetadata(track, fallbackTitle)
        val embedded = cachedCover ?: tags.picture?.let(::decode)
        val metadata = if ((embedded == null || (needsGenre && genre == null)) && hasOnlineConnection(context)) {
            try {
                fetchMetadata(tags, embedded == null, needsGenre && genre == null)
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Result(null, null)
            }
        } else Result(null, null)
        if (metadata.genre != null) {
            genre = metadata.genre
            genres.edit().putString(key, genre).apply()
        }
        val bitmap = embedded ?: metadata.cover ?: return Result(null, genre)
        if (cachedCover != null) return Result(bitmap, genre)
        runCatching {
            val pending = File.createTempFile("cover-", ".tmp", directory)
            try {
                pending.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 82, it) }
                pending.renameTo(cached)
            } finally {
                pending.delete()
            }
            directory.listFiles { file -> file.extension == "jpg" }
                ?.sortedByDescending { it.lastModified() }?.drop(20)?.forEach { it.delete() }
        }
        return Result(bitmap, genre)
    }

    private fun readMetadata(track: Uri, fallback: String): Metadata {
        val parts = fallback.replace('_', ' ').split(" - ", limit = 2)
        val guessedTitle = parts.last()
        val guessedArtist = if (parts.size == 2) parts.first() else ""
        return runCatching {
            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(context, track)
                Metadata(
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                        ?.takeIf { it.isNotBlank() } ?: guessedTitle,
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?.takeIf { it.isNotBlank() } ?: guessedArtist,
                    retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM).orEmpty(),
                    retriever.embeddedPicture
                )
            } finally {
                retriever.release()
            }
        }.getOrDefault(Metadata(guessedTitle, guessedArtist, "", null))
    }

    private suspend fun fetchMetadata(tags: Metadata, needCover: Boolean, needGenre: Boolean): Result {
        val title = normalized(tags.title)
        if (title.isBlank()) return Result(null, null)
        val records = recordingsFor(tags)
            ?: return Result(if (needCover) findRelatedImage(tags) else null, null)
        val album = normalized(tags.album)
        val releases = mutableListOf<Release>()
        var genre: String? = null
        for (i in 0 until records.length()) {
            val record = records.optJSONObject(i) ?: continue
            if (normalized(record.optString("title")) != title) continue
            if (needGenre && genre == null) genre = findGenre(record)
            val entries = record.optJSONArray("releases") ?: continue
            for (j in 0 until entries.length()) {
                val release = entries.optJSONObject(j) ?: continue
                val id = release.optString("id")
                if (!RELEASE_ID.matches(id)) continue
                val albumMatches = album.isNotBlank() && normalized(release.optString("title")) == album
                val official = release.optString("status").equals("Official", ignoreCase = true)
                val score = record.optInt("score") + (if (albumMatches) 150 else 0) + (if (official) 10 else 0)
                val group = release.optJSONObject("release-group")
                if (needGenre && genre == null) genre = group?.let(::findGenre)
                releases.add(Release(id, group?.optString("id").orEmpty(), score))
            }
        }
        val sorted = releases.sortedByDescending { it.score }.distinctBy { it.id }.take(4)
        val picture = if (needCover) sorted.firstNotNullOfOrNull { release ->
            cover("release", release.id)
                ?: release.group.takeIf(RELEASE_ID::matches)?.let { cover("release-group", it) }
        } ?: findRelatedImage(tags) else null
        if (needGenre && genre == null) {
            val group = sorted.firstOrNull { RELEASE_ID.matches(it.group) }?.group
            if (group != null) {
                val genreUrl = "https://musicbrainz.org/ws/2/release-group/$group?inc=genres&fmt=json"
                genre = musicBrainz(genreUrl)?.let { findGenre(JSONObject(it.toString(Charsets.UTF_8))) }
            }
        }
        return Result(picture, genre)
    }

    suspend fun facts(track: Uri, fallbackTitle: String): List<String> {
        MonLogger.i("AliceDatos", "Consultando MusicBrainz")
        val tags = readMetadata(track, fallbackTitle)
        val records = recordingsFor(tags, reportHttpError = true) ?: return emptyList()
        val matches = (0 until records.length()).mapNotNull { records.optJSONObject(it) }
            .filter { normalized(it.optString("title")) == normalized(tags.title) }
        MonLogger.i("AliceDatos", "Resultados=${records.length()}; coincidencias=${matches.size}; artista informado=${tags.artist.isNotBlank()}")
        if (tags.artist.isBlank() && matches.map(::artistCredit).filter { it.isNotBlank() }.distinct().size > 1) {
            return emptyList()
        }
        val record = matches.maxByOrNull { it.optInt("score") } ?: return emptyList()
        val title = record.optString("title")
        val credit = artistCredit(record)
        val year = record.optString("first-release-date").take(4).toIntOrNull()
        val releaseArray = record.optJSONArray("releases")
        val albums = (0 until (releaseArray?.length() ?: 0)).mapNotNull { releaseArray?.optJSONObject(it) }
        val album = albums.firstOrNull { tags.album.isNotBlank() &&
            normalized(it.optString("title")) == normalized(tags.album)
        } ?: albums.firstOrNull { it.optJSONObject("release-group")?.optString("primary-type") == "Album" }
        return buildList {
            if (credit.isNotBlank()) add("Según MusicBrainz, «$title» está acreditada a $credit.")
            if (year != null) add("Según MusicBrainz, la primera publicación registrada de «$title» fue en $year.")
            album?.optString("title")?.takeIf { it.isNotBlank() }?.let {
                add("MusicBrainz registra «$title» en el álbum «$it».")
            }
        }
    }

    private fun artistCredit(record: JSONObject): String {
        val credits = record.optJSONArray("artist-credit") ?: return ""
        return (0 until credits.length()).mapNotNull { credits.optJSONObject(it) }.joinToString("") {
            it.optString("name") + it.optString("joinphrase")
        }.trim()
    }

    private suspend fun recordingsFor(tags: Metadata, reportHttpError: Boolean = false): JSONArray? {
        val query = buildString {
            append("recording:\"").append(quote(tags.title)).append('"')
            if (tags.artist.isNotBlank()) append(" AND artist:\"").append(quote(tags.artist)).append('"')
        }
        val url = Uri.parse("https://musicbrainz.org/ws/2/recording/").buildUpon()
            .appendQueryParameter("fmt", "json")
            .appendQueryParameter("query", query)
            .appendQueryParameter("limit", "6")
            .build()
        return musicBrainz(url.toString(), reportHttpError)?.let {
            JSONObject(it.toString(Charsets.UTF_8)).optJSONArray("recordings")
        }
    }

    private suspend fun musicBrainz(address: String, reportHttpError: Boolean = false): ByteArray? = rateLimit.withLock {
        val wait = 1_100L - (SystemClock.elapsedRealtime() - previousRequest)
        if (wait > 0) delay(wait)
        previousRequest = SystemClock.elapsedRealtime()
        get(address, setOf("musicbrainz.org"), 512 * 1024, reportHttpError)
    }

    private fun cover(kind: String, id: String): Bitmap? =
        get("https://coverartarchive.org/$kind/$id/front-500", COVER_HOSTS, 3 * 1024 * 1024)?.let(::decode)

    private fun findGenre(item: JSONObject): String? {
        val tags = item.optJSONArray("genres") ?: item.optJSONArray("tags") ?: return null
        return (0 until tags.length())
            .mapNotNull { tags.optJSONObject(it) }
            .filter { it.optInt("count", 1) > 0 && it.optString("name").lowercase(Locale.ROOT) in KNOWN_GENRES }
            .maxByOrNull { it.optInt("count", 1) }?.optString("name")
            ?.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    private fun findRelatedImage(tags: Metadata): Bitmap? {
        if (tags.artist.isBlank()) return null
        val artist = normalized(tags.artist)
        if (artist.isBlank()) return null
        val endpoint = Uri.parse("https://commons.wikimedia.org/w/api.php").buildUpon()
            .appendQueryParameter("action", "query").appendQueryParameter("format", "json")
            .appendQueryParameter("formatversion", "2").appendQueryParameter("generator", "search")
            .appendQueryParameter("gsrnamespace", "6").appendQueryParameter("gsrlimit", "6")
            .appendQueryParameter("gsrsearch", "\"${quote(tags.artist)}\" filetype:bitmap")
            .appendQueryParameter("prop", "imageinfo").appendQueryParameter("iiprop", "url")
            .appendQueryParameter("iiurlwidth", "480").build()
        val json = get(endpoint.toString(), setOf("commons.wikimedia.org"), 256 * 1024) ?: return null
        val pages = JSONObject(json.toString(Charsets.UTF_8)).optJSONObject("query")?.optJSONArray("pages") ?: return null
        return (0 until pages.length()).firstNotNullOfOrNull { index ->
            val page = pages.optJSONObject(index) ?: return@firstNotNullOfOrNull null
            if (!normalized(page.optString("title")).contains(artist)) return@firstNotNullOfOrNull null
            val image = page.optJSONArray("imageinfo")?.optJSONObject(0)?.optString("thumburl").orEmpty()
            if (image.isBlank()) null else get(image, setOf("upload.wikimedia.org"), 2 * 1024 * 1024)?.let(::decode)
        }
    }

    class CatalogUnavailable(val status: Int) : java.io.IOException("MusicBrainz HTTP $status")

    private fun get(
        address: String, hosts: Set<String>, limit: Int, reportHttpError: Boolean = false
    ): ByteArray? {
        var url = URL(address)
        repeat(5) {
            if (url.protocol != "https" || url.userInfo != null ||
                hosts.none { url.host == it || url.host.endsWith(".$it") }) return null
            val connection = url.openConnection() as HttpsURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 6_000
                connection.setRequestProperty("User-Agent", "MonEstereo/2.8 (https://github.com/liliroksanne/moncarplay)")
                val status = connection.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = connection.getHeaderField("Location") ?: return null
                    url = URL(url, location.replaceFirst(Regex("^http://"), "https://"))
                } else {
                    if (status !in 200..299) {
                        if (reportHttpError) throw CatalogUnavailable(status)
                        return null
                    }
                    if (connection.contentLengthLong > limit) return null
                    return connection.inputStream.use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count == -1) break
                            if (output.size() + count > limit) return null
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                }
            } finally {
                connection.disconnect()
            }
        }
        return null
    }

    private fun decodeFileCompact(path: String): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        val edge = maxOf(bounds.outWidth, bounds.outHeight)
        if (edge <= 0) return null
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            inSampleSize = calculateSampleSize(edge)
        }
        return BitmapFactory.decodeFile(path, options)
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val edge = maxOf(bounds.outWidth, bounds.outHeight)
        if (edge <= 0) return null
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            inSampleSize = calculateSampleSize(edge)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }

    private fun calculateSampleSize(edge: Int): Int {
        var sample = 1
        while (edge / sample > MAX_EDGE) {
            sample *= 2
        }
        return sample
    }

    private fun quote(value: String) = value.take(160).replace("\\", "\\\\").replace("\"", "\\\"")

    private fun normalized(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
            .trim()

    private companion object {
        const val MAX_EDGE = 480
        val rateLimit = Mutex()
        var previousRequest = -1_100L
        val RELEASE_ID = Regex("[a-fA-F0-9-]{36}")
        val KNOWN_GENRES = setOf(
            "rock", "pop", "hip hop", "rap", "jazz", "blues", "country", "punk", "metal", "heavy metal",
            "hard rock", "alternative rock", "indie rock", "classical", "electronic", "house", "techno",
            "dance", "disco", "soul", "funk", "reggae", "salsa", "cumbia", "bachata", "reggaeton",
            "folk", "latin", "r&b", "ambient", "soundtrack", "regional mexican", "alternative metal"
        )
        val COVER_HOSTS = setOf("coverartarchive.org", "archive.org")
    }
}
