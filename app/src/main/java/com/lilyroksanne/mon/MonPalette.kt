package com.lilyroksanne.mon

/** Colores de toda la pantalla. Los manda Alice; sin ella se usan los dos de siempre. */
internal data class MonPalette(
    val dark: Boolean,
    val bg: Int, val card: Int, val border: Int, val text: Int,
    val muted: Int, val accent: Int, val hot: Int, val avatar: Int
) {
    private fun colors() = intArrayOf(bg, card, border, text, muted, accent, hot, avatar)

    fun encode(): String = (if (dark) "1" else "0") + "|" + colors().joinToString(",") { "%06X".format(it and 0xFFFFFF) }

    companion object {
        val DARK = decode("1|0D0A1A,141028,2C244F,F0EDFF,8A82B0,2DE2E6,FF2A6D,A82D6C")!!
        val LIGHT = decode("0|F2EFFA,FFFFFF,CFC6E6,19142C,625A85,0097A7,D91B5C,8F265C")!!

        fun of(dark: Boolean) = if (dark) DARK else LIGHT

        fun decode(raw: String?): MonPalette? {
            val (mode, list) = raw?.split("|")?.takeIf { it.size == 2 } ?: return null
            val c = list.split(",").map { hex -> hex.trim().toIntOrNull(16)?.takeIf { hex.trim().length == 6 }?.let { it or (0xFF shl 24) } ?: return null }
            if (c.size != 8) return null
            return MonPalette(mode == "1", c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7])
        }

        /** Un color entre los dos; claro u oscuro cambia a la mitad del camino. */
        fun mix(a: MonPalette, b: MonPalette, t: Float): MonPalette {
            val from = a.colors()
            val to = b.colors()
            val c = IntArray(8) { blend(from[it], to[it], t) }
            return MonPalette(if (t < 0.5f) a.dark else b.dark, c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7])
        }

        private fun blend(a: Int, b: Int, t: Float): Int {
            fun part(shift: Int): Int {
                val x = a shr shift and 0xFF
                val y = b shr shift and 0xFF
                return (x + ((y - x) * t).toInt()) shl shift
            }
            return (0xFF shl 24) or part(16) or part(8) or part(0)
        }
    }
}
