package com.lilyroksanne.mon

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.text.Html
import android.util.Xml
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlin.math.roundToInt

internal fun hasOnlineConnection(context: Context): Boolean {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    return manager.getNetworkCapabilities(manager.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
}

internal fun hasInternetRoute(context: Context): Boolean {
    val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    return manager.getNetworkCapabilities(manager.activeNetwork)
        ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
}

internal class RoadBulletin(private val state: MonStateStore) {
    val city: String? get() = state.get("weatherCity")

    fun radioWeather(): String? = weatherReport(null, brief = true)

    fun weather(query: String?): String =
        weatherReport(query, brief = false) ?: "No encontré esa ciudad. Prueba con el municipio más cercano."

    private fun weatherReport(query: String?, brief: Boolean): String? {
        val name = query ?: city ?: return if (brief) null else "Dime «clima en» y el nombre de tu ciudad."
        val geocoding = Uri.parse("https://geocoding-api.open-meteo.com/v1/search").buildUpon()
            .appendQueryParameter("name", name.take(120))
            .appendQueryParameter("count", "5")
            .appendQueryParameter("language", "es").build()
        val places = JSONObject(fetch(geocoding.toString())).optJSONArray("results")
            ?: return null
        val place = (0 until places.length()).mapNotNull { places.optJSONObject(it) }
            .firstOrNull() ?: return null
        val forecast = Uri.parse("https://api.open-meteo.com/v1/forecast").buildUpon()
            .appendQueryParameter("latitude", place.getDouble("latitude").toString())
            .appendQueryParameter("longitude", place.getDouble("longitude").toString())
            .appendQueryParameter("current", "temperature_2m,weather_code")
            .appendQueryParameter("timezone", "auto").build()
        val current = JSONObject(fetch(forecast.toString())).getJSONObject("current")
        if (query != null) state.put("weatherCity", name)
        val temperature = current.getDouble("temperature_2m").roundToInt()
        val condition = when (current.getInt("weather_code")) {
            0 -> "cielo despejado"
            1, 2 -> "nubes y claros"
            3 -> "cielo cubierto"
            45, 48 -> "niebla"
            in 51..57 -> "llovizna"
            in 61..67, 80, 81, 82 -> "lluvia"
            in 71..77, 85, 86 -> "nieve"
            in 95..99 -> "tormenta"
            else -> ""
        }
        val location = listOf(place.getString("name"), place.optString("country"))
            .filter { it.isNotBlank() }.joinToString(", ")
        val detail = if (condition.isBlank()) "" else ", con $condition"
        if (brief) {
            val localName = place.getString("name")
            return "En $localName estamos a $temperature grados$detail."
        }
        return "En $location hay $temperature grados$detail, según Open-Meteo."
    }

    fun headlines(): String {
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(fetch("https://feeds.bbci.co.uk/mundo/rss.xml").reader())
        val briefs = mutableListOf<String>()
        var insideItem = false
        var headline = ""
        var description = ""
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT && briefs.size < 2) {
            if (event == XmlPullParser.START_TAG && parser.name == "item") {
                insideItem = true
                headline = ""
                description = ""
            } else if (insideItem && event == XmlPullParser.START_TAG && parser.name == "title") {
                headline = clean(parser.nextText()).take(150)
            } else if (insideItem && event == XmlPullParser.START_TAG && parser.name == "description") {
                description = clean(parser.nextText())
                    .split(Regex("(?<=[.!?])\\s+"), limit = 2).first().take(120)
            } else if (event == XmlPullParser.END_TAG && parser.name == "item") {
                insideItem = false
                if (headline.isNotBlank()) {
                    val brief = if (description.isBlank() || description == headline) headline
                    else "${headline.trimEnd('.')}. $description"
                    briefs.add(brief.trimEnd('.'))
                }
            }
            event = parser.next()
        }
        return if (briefs.isEmpty()) "No encontré titulares recientes." else {
            "Resumen de BBC Mundo. " + briefs.joinToString(". ") + "."
        }
    }

    private fun clean(value: String): String = Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY)
        .toString().replace(Regex("\\s+"), " ").trim()

    private fun fetch(address: String): String {
        val connection = URL(address).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 5_000
            connection.readTimeout = 6_000
            connection.setRequestProperty("User-Agent", "MonEstereo/2.9")
            check(connection.responseCode in 200..299)
            return connection.inputStream.bufferedReader().use { input ->
                val text = StringBuilder()
                val buffer = CharArray(4096)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(text.length + count <= 256 * 1024)
                    text.append(buffer, 0, count)
                }
                text.toString()
            }
        } finally {
            connection.disconnect()
        }
    }
}
