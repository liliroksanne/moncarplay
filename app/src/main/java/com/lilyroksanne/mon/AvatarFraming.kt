package com.lilyroksanne.mon

import kotlin.math.max
import kotlin.math.min

/** Encuadre del avatar, sin Android: proporción real de los gifs y cuerpo completo en pantalla. */
internal object AvatarFraming {
    /** Todos los gifs son verticales 9:16. La cuadrícula guardada no: por eso la celda es más alta que ancha. */
    private const val GIF_RATIO = 9f / 16f
    private const val MARGIN = 0.03f

    /** Renglones y columnas que ocupa el cuerpo en todo el clip, y dónde anda la cabeza a lo ancho; de 0 a 1. */
    data class Body(
        val left: Float, val top: Float, val right: Float, val bottom: Float, val headX: Float = (left + right) / 2
    )

    /** Celda del clip original en pixeles y dónde queda su esquina. */
    data class Layout(val cellW: Float, val cellH: Float, val x: Float, val y: Float)

    fun cellRatio(cols: Int, rows: Int): Float = GIF_RATIO * rows / cols

    /** El 1% de cada lado no cuenta: son manchas que dejó el recorte del fondo. */
    fun bodyOf(frames: Array<String>, cols: Int, rows: Int): Body {
        val perCol = IntArray(cols)
        var top = rows
        var bottom = 0
        var total = 0
        for (frame in frames) {
            var x = 0
            var y = 0
            for (ch in frame) {
                if (ch == '\n') {
                    x = 0
                    y++
                    continue
                }
                if (ch != ' ' && x < cols && y < rows) {
                    perCol[x]++
                    total++
                    top = min(top, y)
                    bottom = max(bottom, y + 1)
                }
                x++
            }
        }
        if (total == 0) return Body(0f, 0f, 1f, 1f)
        val skip = total / 100
        var seen = 0
        val left = perCol.indices.first { seen += perCol[it]; seen > skip }
        seen = 0
        val right = perCol.indices.last { i -> i >= left && perCol.sliceSum(i, cols) > skip } + 1
        return Body(
            left.toFloat() / cols, top.toFloat() / rows, right.toFloat() / cols, bottom.toFloat() / rows,
            headX(frames, cols, top + max(1, (bottom - top) / 7)).coerceIn(left.toFloat() / cols, right.toFloat() / cols)
        )
    }

    /** El centro de lo que hay arriba de [neck], en promedio de todos los cuadros. */
    private fun headX(frames: Array<String>, cols: Int, neck: Int): Float {
        var sum = 0L
        var count = 0
        for (frame in frames) {
            var x = 0
            var y = 0
            for (ch in frame) {
                if (ch == '\n') {
                    x = 0
                    if (++y >= neck) break
                    continue
                }
                if (ch != ' ' && x < cols) {
                    sum += x
                    count++
                }
                x++
            }
        }
        return if (count == 0) 0.5f else (sum.toFloat() / count + 0.5f) / cols
    }

    private fun IntArray.sliceSum(from: Int, to: Int): Int {
        var sum = 0
        for (i in from until to) sum += this[i]
        return sum
    }

    /** El cuerpo entero dentro de [w] x [h], parado en el piso y centrado a lo ancho, sin estirarlo nunca. */
    fun fit(body: Body, cols: Int, rows: Int, w: Float, h: Float): Layout {
        val ratio = cellRatio(cols, rows)
        val bodyRows = (body.bottom - body.top) * rows
        val bodyCols = (body.right - body.left) * cols
        val byHeight = h * (1 - 2 * MARGIN) / bodyRows
        val byWidth = w * (1 - 2 * MARGIN) / (bodyCols * ratio)
        // Acostada o en cuclillas no se agranda hasta parecer otra persona.
        val cellH = min(min(byHeight, byWidth), h * 1.25f / rows)
        val cellW = cellH * ratio
        return Layout(
            cellW, cellH,
            w / 2 - (body.left + body.right) / 2 * cols * cellW,
            h * (1 - MARGIN) - body.bottom * rows * cellH
        )
    }

    /** [weight] es qué tan seguido sale; [close] es para los acercamientos, que salen más cuando habla. */
    enum class Shot(val zoom: Float, val holdMs: LongRange, val weight: Float, val close: Boolean) {
        FAR(0.62f, 1_800L..3_000L, 0.8f, false),
        FULL(1f, 2_600L..4_600L, 1.4f, false),
        MEDIUM(1.5f, 1_800L..3_200L, 1f, true),
        FACE(2.1f, 1_600L..2_800L, 1f, true),
        CLOSE(2.9f, 1_300L..2_300L, 0.7f, true)
    }

    /**
     * Siempre cambia, nunca deja la misma toma. Tras dos acercamientos seguidos se aleja, para que el cuerpo
     * completo vuelva pronto; [closeInRow] los cuenta. [roll] va de 0 a 1.
     */
    fun nextShot(previous: Shot, closeInRow: Int, talking: Boolean, roll: Float): Shot {
        val options = Shot.entries.filter { it != previous && !(it.close && closeInRow >= 2) }
        fun weight(s: Shot) = s.weight * if (talking && s.close) 1.5f else 1f
        var left = roll.coerceIn(0f, 0.9999f) * options.sumOf { weight(it).toDouble() }.toFloat()
        return options.firstOrNull { left -= weight(it); left < 0f } ?: options.last()
    }

    /** El zoom que elige Lily dice qué tan fuertes son los acercamientos. [chosen] 0 = automático y 1 = sin moverse. */
    fun zoomOf(shot: Shot, chosen: Float): Float = when {
        chosen <= 0f -> shot.zoom
        chosen <= 1f -> 1f
        shot.zoom <= 1f -> shot.zoom
        else -> (1f + (shot.zoom - 1f) * (chosen - 1f) / 0.85f).coerceIn(1f, 3.2f)
    }

    /** Un punto de la pantalla queda en p * [scale] + ([dx], [dy]). */
    data class Camera(val scale: Float, val dx: Float, val dy: Float)

    /** Al acercarse lleva la cabeza al centro y arriba; al alejarse la deja parada en el piso. */
    fun camera(zoom: Float, headX: Float, headTop: Float, floor: Float, w: Float, h: Float): Camera {
        if (zoom <= 1f) return Camera(zoom, w / 2 * (1 - zoom), floor * (1 - zoom))
        val near = min(1f, zoom - 1f)
        val toX = headX + (w / 2 - headX) * near
        val toY = headTop + (h * 0.05f - headTop) * near
        return Camera(zoom, toX - headX * zoom, toY - headTop * zoom)
    }

    /** Cuánto se puede mover a los lados sin que el cuerpo se salga. */
    fun panRoom(body: Body, cols: Int, layout: Layout, w: Float): Float =
        ((w - (body.right - body.left) * cols * layout.cellW) / 2).coerceAtLeast(0f) * 0.5f
}
