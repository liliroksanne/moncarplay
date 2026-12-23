package com.lilyroksanne.mon

import kotlin.math.max
import kotlin.math.min

/** Encuadre del avatar, sin Android: proporción real de los gifs y cuerpo completo en pantalla. */
internal object AvatarFraming {
    /** Todos los gifs son verticales 9:16. La cuadrícula guardada no: por eso la celda es más alta que ancha. */
    private const val GIF_RATIO = 9f / 16f
    private const val MARGIN = 0.03f

    /** Renglones y columnas que ocupa el cuerpo en todo el clip, de 0 a 1. */
    data class Body(val left: Float, val top: Float, val right: Float, val bottom: Float)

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
        return Body(left.toFloat() / cols, top.toFloat() / rows, right.toFloat() / cols, bottom.toFloat() / rows)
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

    enum class Shot(val zoom: Float, val holdMs: LongRange) {
        FULL(1f, 5_000L..9_000L),
        MEDIUM(1.35f, 2_600L..4_200L),
        FACE(1.75f, 2_200L..3_400L)
    }

    /** Después de cada acercamiento siempre regresa al cuerpo completo. [roll] va de 0 a 1. */
    fun nextShot(previous: Shot, talking: Boolean, roll: Float): Shot = when {
        previous != Shot.FULL -> Shot.FULL
        roll < (if (talking) 0.40f else 0.60f) -> Shot.FULL
        roll < 0.88f -> Shot.MEDIUM
        else -> Shot.FACE
    }

    /** El zoom que elige Lily manda en los acercamientos, pero el cuerpo completo siempre vuelve. [chosen] 0 = automático. */
    fun zoomOf(shot: Shot, chosen: Float): Float = if (shot == Shot.FULL || chosen <= 0f) shot.zoom else chosen

    /** Cuánto se puede mover a los lados sin que el cuerpo se salga. */
    fun panRoom(body: Body, cols: Int, layout: Layout, w: Float): Float =
        ((w - (body.right - body.left) * cols * layout.cellW) / 2).coerceAtLeast(0f) * 0.5f
}
