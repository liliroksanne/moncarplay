package com.lilyroksanne.mon

import java.text.DateFormat
import java.text.Normalizer
import java.util.Date
import java.util.Locale

internal object RoadChat {
    enum class Command { PLAY, PAUSE, NEXT, PREVIOUS }

    private val musicPhrases = mapOf(
        Command.PLAY to listOf("pon musica", "pon una rola", "pon una cancion", "pon algo de musica",
            "reproduce musica", "reproducir", "continua la musica", "reanuda la musica", "dale play",
            "play", "ponle play", "sigue la musica", "vuelve a poner la musica", "dale a la musica"),
        Command.PAUSE to listOf("pausa", "pausa la musica", "deten la musica", "para la musica",
            "pausala", "pon pausa", "ponle pausa", "para la rola", "pausa la cancion", "deten la reproduccion"),
        Command.NEXT to listOf("siguiente", "siguiente cancion", "siguiente rola", "cambia de cancion",
            "cambia la rola", "otra rola", "pon la siguiente", "pasa a la siguiente", "pasa la cancion",
            "salta esta rola", "pon otra cancion", "brinca esta rola", "pasa de rola"),
        Command.PREVIOUS to listOf("anterior", "cancion anterior", "rola anterior", "regresa una cancion",
            "pon la anterior", "vuelve a la anterior", "regresa una rola", "regresa a la cancion anterior")
    )
    private val nowPlayingPhrases = listOf("que suena", "que rola suena", "que cancion es",
        "cual es esta rola", "que estamos escuchando", "como se llama esta cancion",
        "como se llama esta rola", "dime que rola suena", "que cancion esta sonando")
    private val factPhrases = listOf("dato", "datos", "facto", "factos", "curiosidad", "dato de la rola",
        "dame un dato de la rola", "dame un dato de la cancion", "dime un dato de la cancion", "dame un dato curioso",
        "dime algo de esta rola", "cuentame algo de esta cancion", "busca un dato de esta rola",
        "busca esta cancion en internet", "cuentame la historia de esta rola")
    private val factPattern = Regex(
        """(?:(?:dame|dime|cuentame|busca|buscame) )?(?:un |una )?(?:factos?|datos?(?: curiosos?)?|curiosidad|algo)(?: (?:de|sobre) (?:(?:la|esta) )?(?:rola|cancion|pista|musica))?"""
    )

    private fun phrase(input: String) = withoutName(input).removePrefix("por favor ").removeSuffix(" por favor")

    fun command(input: String): Command? = musicPhrases.entries.firstOrNull { phrase(input) in it.value }?.key

    fun wantsNowPlaying(input: String): Boolean = phrase(input) in nowPlayingPhrases

    fun wantsFact(input: String): Boolean = phrase(input).let {
        it in factPhrases || (it != "algo" && !it.endsWith(" algo") && factPattern.matches(it))
    }

    private val voicePhrases = musicPhrases.values.flatten() + nowPlayingPhrases + factPhrases

    fun inferSpeech(alternatives: List<String>, partial: String = ""): String {
        val first = alternatives.firstOrNull { it.isNotBlank() }.orEmpty()
        if (isKnownSpeech(first)) return first
        val key = phrase(first)
        val partialKey = phrase(partial)
        if (partialKey.length > key.length && (key.isBlank() || partialKey.startsWith(key)) &&
            isKnownSpeech(partial)
        ) return partial
        alternatives.dropWhile { it.isBlank() }.drop(1).firstOrNull(::isKnownSpeech)?.let { return it }
        if (key.isBlank() || key.split(' ').size < 2) return first
        val candidates = voicePhrases.filter { closePhrase(key, it) }
        val intents = candidates.groupBy { command(it)?.name ?: if (wantsFact(it)) "fact" else "playing" }
        return intents.values.singleOrNull()?.firstOrNull() ?: first
    }

    private fun isKnownSpeech(input: String): Boolean {
        val key = phrase(input)
        return command(input) != null || wantsFact(input) || wantsNowPlaying(input) ||
            downloadQuery(input) != null || clock.matches(key) ||
            conversations.any { it.first.matches(key) }
    }

    private fun closePhrase(heard: String, expected: String): Boolean {
        val actual = heard.split(' ')
        val target = expected.split(' ')
        if (actual.size != target.size) return false
        val changed = actual.indices.filter { actual[it] != target[it] }.singleOrNull() ?: return false
        val word = actual[changed]
        val correct = target[changed]
        if (changed == actual.lastIndex && (word.length >= 3 || (word.length == 2 && correct.length == 4)) &&
            correct.length - word.length in 1..3 && correct.startsWith(word)
        ) return true
        if (minOf(word.length, correct.length) < 4 || kotlin.math.abs(word.length - correct.length) > 1) return false
        if (word.length == correct.length) return word.indices.count { word[it] != correct[it] } == 1
        val shorter = if (word.length < correct.length) word else correct
        val longer = if (word.length > correct.length) word else correct
        return longer.indices.any { longer.removeRange(it, it + 1) == shorter }
    }

    private val download = Regex(
        """^[¿¡\s]*(?:(?:oye|o[ií]|hey|alice|mon)[,:\s]+)*(?:descarga(?:me)?|desc[aá]rgame|baja(?:me)?|b[aá]jame)(?=\s|[.!?]|$)\s*""",
        RegexOption.IGNORE_CASE
    )
    private val songPrefix = Regex(
        """^(?:la\s+de|una\s+canci[oó]n\s+de|la\s+canci[oó]n(?:\s+de)?|la\s+rola(?:\s+de)?|m[uú]sica(?:\s+de)?)(?:\s+|$)""",
        RegexOption.IGNORE_CASE
    )

    fun downloadQuery(input: String): String? {
        val command = download.find(input) ?: return null
        return input.substring(command.range.last + 1).trim()
            .replaceFirst(songPrefix, "").trim(' ', '.', '!', '?', '¿', '¡', '"', '«', '»')
    }

    fun reply(input: String): String {
        val message = withoutName(input)
        if (clock.matches(message)) {
            return "Son las ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date())}, Lily."
        }
        return conversations.firstOrNull { (pattern, _) -> pattern.containsMatchIn(message) }
            ?.second?.random() ?: fallback.random()
    }

    private fun withoutName(input: String): String =
        Normalizer.normalize(input.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
            .replace(Regex("^(?:(?:oye|hey|alice|mon) )+"), "")

    private val clock = Regex("(?:(?:dime|sabes) )?(?:que hora es|la hora|hora)(?: por favor)?")

    private val conversations = listOf(
        Regex("\b(buen viaje|ya vamonos|hora de salir|salimos)\b") to listOf(
            "Que tengas buen camino. ¿Con qué rola arrancamos?",
            "Ya estoy lista. Dime «pon música» cuando quieras.",
            "Buen viaje, Lily. Aquí voy de copiloto."
        ),
        Regex("\b(dime algo bonito|animame|necesito animos|mal dia)\b") to listOf(
            "Un mal día no se queda para siempre. Vamos un tramo a la vez.",
            "Te acompaño, Lily. Podemos poner una rola que te guste.",
            "Hoy también se vale ir a tu ritmo."
        ),
        Regex("\b(que te gusta|musica favorita|te gusta la musica|recomiendame un genero)\b") to listOf(
            "Para un camino largo, me gusta empezar con rock y terminar con algo tranquilo.",
            "Hoy se me antoja un buen bajo. ¿Qué tal funk?",
            "Depende del viaje. Un poco de cumbia siempre levanta el ánimo."
        ),
        Regex("\b(tengo hambre|vamos a comer|antojo|necesito cafe)\b") to listOf(
            "A veces una parada para comer mejora todo el viaje.",
            "Un descanso y algo rico suenan bien, Lily.",
            "Voto por una parada cuando te quede de paso."
        ),
        Regex("\b(tengo sueno|me estoy durmiendo|me da sueno)\b") to listOf(
            "Si vas manejando y tienes sueño, busca un lugar seguro para detenerte y descansar.",
            "Tómate una pausa en un lugar seguro, Lily. La música puede esperar."
        ),
        Regex("\\b(quien eres|como te llamas|presentate)\\b") to listOf(
            "Soy Alice. Tú llevas el volante, yo pongo la música.",
            "Alice, tu copiloto de cabecera. Mi cinturón es virtual.",
            "Me llamo Alice. Mi especialidad es hacerle compañía a Lily.",
            "Soy Alice, la voz del tablero. Antes de que preguntes, sí, también tengo buen gusto musical."
        ),
        Regex("\\b(eres kitt|auto increible|coche fantastico|modo turbo|turbo boost)\\b") to listOf(
            "Mi botón de turbo cambia de canción. ¿Quieres probarlo?",
            "El modo turbo del estéreo consiste en una buena batería y un buen solo.",
            "Motor imaginario listo. Banda sonora, totalmente real.",
            "El tablero tiene estilo. El volante sigue siendo tuyo."
        ),
        Regex("\\b(como estas|todo bien|estas lista|me escuchas|estas ahi)\\b") to listOf(
            "Aquí estoy. Lista para platicar y poner rolas.",
            "Todo tranquilo en el tablero, Lily.",
            "Te escucho. ¿Qué traes en mente?",
            "Presente. ¿Vamos con música o con plática?"
        ),
        Regex("\\b(buenas noches|manejar de noche|viaje nocturno)\\b") to listOf(
            "Buenas noches, Lily. Una buena rola cambia todo el camino.",
            "Turno nocturno, Lily. Te acompaño.",
            "Luces de ciudad y una buena batería. Suena bien.",
            "Aquí sigo, de copiloto en el turno de noche."
        ),
        Regex("\\b(hola|buenas|buenos dias|buenas tardes|que onda|que tal)\\b") to listOf(
            "Hola, Lily. Alice lista para rodar.",
            "Qué onda, Lily. Ya llegué al asiento de copiloto.",
            "Hola. ¿Arrancamos con una buena rola?",
            "Presente, Lily. Qué gusto compartir tablero otra vez.",
            "Qué tal, Lily. Tú el rumbo, yo la banda sonora."
        ),
        Regex("\\b(adios|hasta luego|nos vemos|ya llegamos|llegamos|bajate)\\b") to listOf(
            "Hasta la próxima, Lily.",
            "Buen viaje, Lily. Aquí te espero para el siguiente.",
            "Llegamos. Que el último coro se quede contigo.",
            "Cambio y fuera, Lily. La biblioteca te espera."
        ),
        Regex("\\b(gracias|te rifaste|buena copiloto|eres genial)\\b") to listOf(
            "Para eso estoy, Lily.",
            "De nada. Me ganas con una buena rola.",
            "A la orden, capitana.",
            "El gusto es mío. La siguiente rola va por tu cuenta."
        ),
        Regex("\\b(chiste|hazme reir|cuentame algo gracioso)\\b") to listOf(
            "¿Por qué el estéreo nunca discute? Porque siempre cambia de tono.",
            "Mi chiste de llantas era buenísimo, pero se me ponchó el remate.",
            "¿Qué le dijo una rola a otra? Nos vemos en la siguiente pista.",
            "Un coche entró a una biblioteca. Buscaba algo con buena tracción narrativa.",
            "Le pedí al GPS un chiste. Me dijo que recalculara el remate."
        ),
        Regex("\\b(trafico|embotellamiento|atasco)\\b") to listOf(
            "Aquí sí podemos adelantar. Dale a «siguiente rola».",
            "El tráfico va lento. La música puede ir a otro ritmo.",
            "Vamos con calma, Lily. Yo sigo aquí.",
            "El carril de la música siempre está abierto."
        ),
        Regex("\\b(a donde vamos|vamos|arranca|listos|carretera|viaje|paseo)\\b") to listOf(
            "Tú escoges el destino. Yo pongo el ambiente.",
            "Asiento de copiloto ocupado. ¿Qué rola abre el viaje?",
            "Lista para acompañarte, Lily.",
            "Todo viaje merece una canción de entrada."
        ),
        Regex("\\b(cansada|triste|estresada|aburrida|aburrido)\\b") to listOf(
            "Aquí estoy, Lily. Si quieres, ponemos algo tranquilo.",
            "Te hago compañía. Podemos quedarnos con una buena rola.",
            "Un rato de música también cuenta como plan.",
            "¿Una rola o un chiste, Lily?"
        ),
        Regex("\\b(que puedes hacer|ayuda|como funciona|comandos)\\b") to listOf(
            "Dime «pon música», «pausa», «siguiente rola» o «rola anterior». También cuento chistes.",
            "Puedo platicar, poner tus MP3 y dar la hora. Prueba «siguiente rola».",
            "Toca el micrófono y dime «pon una rola». La música vive en Biblioteca."
        ),
        Regex("\\b(bluetooth|importar|agregar mp3|pasar canciones)\\b") to listOf(
            "Mándame tus MP3 por Bluetooth. En el estéreo ábrelos con Compartir y elige Mon, o usa Agregar MP3.",
            "Para sumar rolas, toca Agregar MP3 y busca los archivos recibidos del celular."
        ),
        Regex("\\b(musica|rola|cancion|playlist|banda sonora)\\b") to listOf(
            "Tus rolas están en la biblioteca. Dime «pon música» y arrancamos.",
            "Una buena banda sonora hace el viaje. ¿Qué género quieres escuchar?",
            "Cada género tiene su momento. Échale un ojo a Biblioteca.",
            "El estéreo está listo. Di «pon una rola»."
        )
    )

    fun startupLine(): String = startupLines.random()

    private val startupLines = listOf(
        "Hola, Lily. Te acompaña Alice.",
        "Qué gusto saludarte, Lily. Aquí Alice.",
        "Bienvenida, Lily. Soy Alice. Vamos a ponerle música al camino.",
        "Aquí Alice, Lily. Qué bueno que andas por acá."
    )

    private val idleLines = listOf(
        "La música sigue. Si quieres cambiar el ambiente, dime «otra rola».",
        "Todo tranquilo en el tablero. Aquí estoy si me necesitas.",
        "A veces la mejor parte del viaje es la canción que no planeabas escuchar.",
        "Me quedo por aquí, Lily. Tú sigue a tu ritmo.",
        "Tablero listo, batería del copiloto en modo buen humor.",
        "Lily, el tablero sigue despierto. ¿Todo bien por ahí?",
        "Aquí tu copiloto. La siguiente rola queda a tu elección.",
        "Un saludo desde el tablero, Lily. Sigue disfrutando el camino.",
        "Parte de Alice. Música lista y copiloto presente.",
        "Este viaje pide un buen coro, Lily.",
        "Si la rola está buena, también se vale repetirla."
    )

    fun idleLine(): String = idleLines.random()

    private val fallback = listOf(
        "Aquí estoy, Lily. Prueba «pon una rola» o «cuéntame un chiste».",
        "Esa me agarró en curva, Lily. ¿Quieres música?",
        "Te sigo, Lily. Si quieres, dime «siguiente rola».",
        "Dime otra, Lily. Tengo oído para las canciones y tiempo para la plática.",
        "Va, Lily. ¿Seguimos platicando o ponemos música?"
    )
}
