package com.lilyroksanne.mon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Overlay ligero y no invasivo de lluvia, explosiones, fuentes y espirales de emojis
 * para MonCarPlay. No intercepta toques y se oculta al terminar.
 */
internal class EmojiRainOverlayView(context: Context) : View(context) {

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var emoji: String,
        var sizePx: Float,
        var rot: Float,
        var vRot: Float,
        var swayPhase: Float,
        var lifeMs: Long,
        var maxLifeMs: Long
    )

    /** 1 = todos; menos cuando el estéreo anda corto de memoria. */
    var share = 1f
    private val particles = mutableListOf<Particle>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val rng = Random(System.currentTimeMillis())
    private var lastFrameNs = 0L

    init {
        isClickable = false
        isFocusable = false
        visibility = GONE
    }

    fun launch(patternRaw: String, emojisRaw: String) {
        val list = resolveEmojis(emojisRaw)
        if (list.isEmpty()) return
        val w = (width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        val h = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels).toFloat()
        val d = resources.displayMetrics.density
        val pat = patternRaw.trim().uppercase(java.util.Locale.ROOT)
        val count = when (pat) {
            "EXPLOSION", "BURST" -> 22
            "SPIRAL", "VORTEX" -> 20
            else -> 18
        }.let { (it * share).toInt().coerceAtLeast(4) }

        if (particles.size > 36) {
            particles.subList(0, particles.size - 18).clear()
        }

        for (i in 0 until count) {
            val em = list[rng.nextInt(list.size)]
            val sz = (18f + rng.nextFloat() * 14f) * d
            val maxLife = 4200L + rng.nextLong(0L, 2600L)
            val p = when (pat) {
                "EXPLOSION", "BURST" -> {
                    val ang = rng.nextFloat() * (2f * Math.PI.toFloat())
                    val spd = (140f + rng.nextFloat() * 240f) * d
                    Particle(
                        x = w * 0.5f,
                        y = h * 0.45f,
                        vx = cos(ang) * spd,
                        vy = sin(ang) * spd - 60f * d,
                        emoji = em,
                        sizePx = sz,
                        rot = rng.nextFloat() * 40f - 20f,
                        vRot = rng.nextFloat() * 120f - 60f,
                        swayPhase = rng.nextFloat() * 6f,
                        lifeMs = 0L,
                        maxLifeMs = maxLife
                    )
                }
                "FOUNTAIN" -> {
                    val spread = (rng.nextFloat() - 0.5f) * 260f * d
                    Particle(
                        x = w * 0.5f + (rng.nextFloat() - 0.5f) * 40f * d,
                        y = h * 0.88f,
                        vx = spread,
                        vy = -(360f + rng.nextFloat() * 220f) * d,
                        emoji = em,
                        sizePx = sz,
                        rot = 0f,
                        vRot = rng.nextFloat() * 90f - 45f,
                        swayPhase = rng.nextFloat() * 6f,
                        lifeMs = 0L,
                        maxLifeMs = maxLife
                    )
                }
                "SPIRAL", "VORTEX" -> {
                    val ang = (i.toFloat() / count.toFloat()) * (2f * Math.PI.toFloat())
                    val spd = (90f + rng.nextFloat() * 120f) * d
                    Particle(
                        x = w * 0.5f,
                        y = h * 0.48f,
                        vx = cos(ang) * spd,
                        vy = sin(ang) * spd,
                        emoji = em,
                        sizePx = sz,
                        rot = 0f,
                        vRot = 110f,
                        swayPhase = ang,
                        lifeMs = 0L,
                        maxLifeMs = maxLife
                    )
                }
                "FLOAT", "HEARTS" -> {
                    Particle(
                        x = rng.nextFloat() * w,
                        y = h * (0.75f + rng.nextFloat() * 0.25f),
                        vx = (rng.nextFloat() - 0.5f) * 32f * d,
                        vy = -(85f + rng.nextFloat() * 85f) * d,
                        emoji = em,
                        sizePx = sz,
                        rot = rng.nextFloat() * 20f - 10f,
                        vRot = rng.nextFloat() * 30f - 15f,
                        swayPhase = rng.nextFloat() * 6f,
                        lifeMs = 0L,
                        maxLifeMs = maxLife + 1000L
                    )
                }
                else -> {
                    Particle(
                        x = rng.nextFloat() * w,
                        y = -rng.nextFloat() * h * 0.35f,
                        vx = (rng.nextFloat() - 0.5f) * 28f * d,
                        vy = (120f + rng.nextFloat() * 130f) * d,
                        emoji = em,
                        sizePx = sz,
                        rot = rng.nextFloat() * 26f - 13f,
                        vRot = rng.nextFloat() * 50f - 25f,
                        swayPhase = rng.nextFloat() * 6f,
                        lifeMs = 0L,
                        maxLifeMs = maxLife + 800L
                    )
                }
            }
            particles.add(p)
        }

        lastFrameNs = SystemClock.elapsedRealtimeNanos()
        visibility = VISIBLE
        postInvalidateOnAnimation()
    }

    private fun resolveEmojis(raw: String): List<String> {
        val clean = raw.trim()
        return when (clean.uppercase(java.util.Locale.ROOT)) {
            "", "PARTY" -> listOf("🎶", "✨", "🔥", "💃", "🎧")
            "LOVE", "KISS" -> listOf("❤️", "😘", "💋", "🥰", "🫂")
            "SYNTH" -> listOf("🌆", "💜", "⚡", "🕶️", "🎹")
            "ROCK" -> listOf("🤘", "⚡", "🔥", "🎸", "💥")
            "CHILL" -> listOf("🌙", "✨", "💫", "🌊", "🍃")
            "HACK" -> listOf("🤖", "👾", "⚡", "💻", "🌀")
            else -> {
                val split = clean.split(",", " ").map { it.trim() }.filter { it.isNotEmpty() }
                if (split.size >= 2) split else listOf(clean)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (particles.isEmpty()) {
            visibility = GONE
            return
        }
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val dt = ((nowNs - lastFrameNs).coerceIn(8_000_000L, 60_000_000L)) / 1_000_000_000f
        lastFrameNs = nowNs
        val dtMs = (dt * 1000f).toLong()
        val d = resources.displayMetrics.density

        val it = particles.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.lifeMs += dtMs
            if (p.lifeMs >= p.maxLifeMs) {
                it.remove()
                continue
            }
            p.swayPhase += dt * 3.2f
            p.x += (p.vx + sin(p.swayPhase) * 22f * d) * dt
            p.y += p.vy * dt
            if (p.vy < 0f || p.vx * p.vx + p.vy * p.vy > 10000f * d * d) {
                p.vy += 120f * d * dt
            }
            p.rot += p.vRot * dt

            val lifeFrac = p.lifeMs.toFloat() / p.maxLifeMs.toFloat()
            val alpha = when {
                lifeFrac < 0.12f -> (lifeFrac / 0.12f * 205f).toInt()
                lifeFrac > 0.72f -> (((1f - lifeFrac) / 0.28f) * 205f).toInt()
                else -> 205
            }.coerceIn(0, 220)

            paint.textSize = p.sizePx
            paint.alpha = alpha
            canvas.save()
            canvas.rotate(p.rot, p.x, p.y)
            canvas.drawText(p.emoji, p.x, p.y, paint)
            canvas.restore()
        }

        if (particles.isNotEmpty()) {
            postInvalidateOnAnimation()
        } else {
            visibility = GONE
        }
    }
}
