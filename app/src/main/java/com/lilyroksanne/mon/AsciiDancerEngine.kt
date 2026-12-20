package com.lilyroksanne.mon

/**
 * Motor procedural de 200 movimientos de baile cuerpo completo en ASCII + movimiento de cabeza,
 * agrupados por género musical (Rock/Metal, EDM/Matrix, Urbano/Hip-Hop, Latino/Cumbia/Pop, Chill/LoFi).
 */
object AsciiDancerEngine {

    enum class DanceStyle(val label: String, val range: IntRange, val stepMs: Long) {
        ROCK("Rock / Metal", 0..39, 175L),
        EDM("Electrónica / EDM", 40..79, 165L),
        URBANO("Urbano / Hip-Hop", 80..119, 210L),
        LATINO("Latino / Cumbia / Pop", 120..159, 195L),
        CHILL("Chill / Balada", 160..199, 280L)
    }

    data class DancerFrame(
        val moveId: Int,
        val moveName: String,
        val style: DanceStyle,
        val lines: List<String>,
        val offsetX: Int,
        val offsetY: Int
    )

    private val headsNormal = arrayOf(
        "  ( ◉_◉ )  ", "  (◉_◉  )  ", "  (  ◉_◉)  ", "  ( ^‿^ )  ",
        "  ( ⌐■_■)  ", "  ( ★_★ )  ", "  ( °O° )  ", "  ( ◡_◡ )  ",
        "  ( >‿< )  ", "  ( ~_~ )  ", "  (\\ _ /)  ", "  ( @ _ @) "
    )

    private val headsRock = arrayOf(
        "  \\(▼皿▼)/ ", "  ( ▼_▼ )  ", "  (\\ _ /)  ", "  ( Ò_Ó )  ",
        "  ( ★Д★ )  ", "  ( >Д< )  ", "  /(@_@)\\  ", "  ( ⌐■_■)  "
    )

    private val upperBodies = arrayOf(
        "  \\|###|/  ", "   |###|   ", "  /|###|\\  ", "  ~|###|~  ",
        "  <|###|>  ", "  _|###|_  ", "  \\|###|   ", "   |###|/  ",
        "  /|###|   ", "   |###|\\  ", "  \\|###|\\  ", "  /|###|/  ",
        "  o|###|o  ", "  =|###|=  ", "  *|###|*  ", "  (|###|)  "
    )

    private val waists = arrayOf(
        "    | |    ", "   /| |\\   ", "   \\| |/   ", "    )|(    ",
        "   <| |>   ", "    |_|    ", "   /| |    ", "    | |\\   ",
        "   (| |)   ", "    ===    "
    )

    private val legs = arrayOf(
        "   /   \\   ", "  _/   \\   ", "   /   \\_  ", "  <|   |>  ",
        "   |   |   ", "   /   /   ", "   \\   \\   ", "   >   <   ",
        "  _/   \\_  ", "  ^/   \\^  ", "   |  /    ", "    \\  |   "
    )

    private val shoes = arrayOf(
        "  _|   |_  ", " _/     |_ ", " _|     \\_ ", "  |     |  ",
        " _/    _/  ", "  \\_    \\_ ", "  ^     ^  ", " ==     == "
    )

    private val styleNames = mapOf(
        DanceStyle.ROCK to arrayOf(
            "Headbang Brutal", "Guitarra Aérea", "Mosh Pit", "Cuernos Metal",
            "Molino de Cabeza", "Solo de Batería", "Salto Punk", "Bajo Pesado"
        ),
        DanceStyle.EDM to arrayOf(
            "Robot Lock", "Shuffle Step", "Láser Matrix", "Drop de Bass",
            "Onda Cyber", "Glowstick Spin", "Freeze Glitch", "Synth Bounce"
        ),
        DanceStyle.URBANO to arrayOf(
            "Flow Urbano", "Dab Cypher", "Bounce Bajo", "Hombro Pop",
            "Swag Lean", "Mic Drop", "Paso Callejero", "Vibra Trap"
        ),
        DanceStyle.LATINO to arrayOf(
            "Cumbia Sway", "Vuelta Salsa", "Zapateado", "Cadera Latina",
            "Palmas Fiesta", "Onda Tropical", "Paso Sabroso", "Brinco Pop"
        ),
        DanceStyle.CHILL to arrayOf(
            "Cabeceo Chill", "Moonwalk Suave", "Chasquido Jazz", "Flote LoFi",
            "Inclinación Smooth", "Vibra Nocturna", "Respiro Ritmo", "Paso Tranquilo"
        )
    )

    fun styleForGenre(genre: String?): DanceStyle {
        val g = genre?.lowercase().orEmpty()
        return when {
            g.contains("rock") || g.contains("metal") || g.contains("punk") || g.contains("grunge") || g.contains("alternat") -> DanceStyle.ROCK
            g.contains("elect") || g.contains("edm") || g.contains("house") || g.contains("techno") || g.contains("trance") || g.contains("dubstep") || g.contains("synth") -> DanceStyle.EDM
            g.contains("hip") || g.contains("rap") || g.contains("trap") || g.contains("reggaet") || g.contains("urban") || g.contains("r&b") -> DanceStyle.URBANO
            g.contains("cumbia") || g.contains("salsa") || g.contains("banda") || g.contains("norte") || g.contains("latin") || g.contains("pop") || g.contains("disco") || g.contains("funk") -> DanceStyle.LATINO
            else -> DanceStyle.CHILL
        }
    }

    fun pickMoveForGenre(genre: String?, tickSeed: Int): Int {
        val style = styleForGenre(genre)
        val count = style.range.last - style.range.first + 1
        val offset = ((tickSeed and 0x7FFFFFFF) % count)
        return style.range.first + offset
    }

    fun styleOfMove(moveId: Int): DanceStyle {
        val id = moveId.coerceIn(0, 199)
        return DanceStyle.entries.first { id in it.range }
    }

    /**
     * Genera el frame exacto (cuerpo completo de 7 líneas + desplazamiento de cabeza/cuerpo)
     * para cualquiera de los 200 movimientos (0..199) en la fase de ritmo (0..3).
     */
    fun frame(moveIdRaw: Int, phaseRaw: Int): DancerFrame {
        val id = ((moveIdRaw % 200) + 200) % 200
        val phase = ((phaseRaw % 4) + 4) % 4
        val style = styleOfMove(id)
        val localIdx = id - style.range.first

        val names = styleNames[style]!!
        val moveName = "${names[localIdx % names.size]} #${id + 1}"

        // Cada moveId combina de forma determinística cabeza, brazos, torso, piernas y pies
        val headPool = if (style == DanceStyle.ROCK) headsRock else headsNormal
        val headIdx = (id * 3 + (if (phase % 2 == 1) 1 else 0) + (if (phase == 2) 2 else 0)) % headPool.size
        val armIdx = (id * 5 + phase * (1 + (id % 3))) % upperBodies.size
        val waistIdx = (id * 7 + phase) % waists.size
        val legIdx = (id * 11 + phase * (1 + (id % 2))) % legs.size
        val shoeIdx = (id * 13 + phase) % shoes.size

        // Movimiento de cabeza y cuerpo según estilo y fase
        val headTilt = when (phase) {
            1 -> " "
            3 -> ""
            else -> ""
        }
        val headLine = if (phase == 3) headPool[headIdx].trimStart() else headTilt + headPool[headIdx]

        val crown = when {
            style == DanceStyle.ROCK && phase % 2 == 0 -> "    \\m/    "
            style == DanceStyle.EDM && phase == 1 -> "   *   *   "
            style == DanceStyle.LATINO && phase == 2 -> "   ♪   ♫   "
            style == DanceStyle.URBANO && phase == 0 -> "   [===]   "
            else -> "           "
        }

        val lines = listOf(
            crown,
            headLine,
            "   .-^-.   ",
            upperBodies[armIdx],
            waists[waistIdx],
            legs[legIdx],
            shoes[shoeIdx]
        )

        val offsetX = when (phase) {
            0 -> -1 - (id % 2)
            1 -> 0
            2 -> 1 + (id % 2)
            else -> 0
        }
        val offsetY = when {
            style == DanceStyle.ROCK && phase % 2 == 1 -> 2 // headbang down
            phase % 2 == 1 -> -1 // bounce up
            else -> 1
        }

        return DancerFrame(id, moveName, style, lines, offsetX, offsetY)
    }
}
