package com.lilyroksanne.mon

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView

/**
 * Lightweight Linux-terminal boot screen displayed immediately on launch
 * so low-RAM CarPlay head units never show a blank/black screen while
 * subsystems (audio, TTS, Matrix avatar, Drive sync) initialize progressively.
 */
internal class CyberBootOverlay(context: Context) : LinearLayout(context) {

    private val neonGreen = Color.rgb(57, 255, 20)
    private val neonCyan = Color.rgb(0, 240, 255)
    private val neonMagenta = Color.rgb(255, 42, 133)

    private val tvTitle: TextView
    private val tvSubtitle: TextView
    private val tvBootLog: TextView
    private val tvAsciiBar: TextView
    private val progressBar: ProgressBar
    private val logLines = ArrayList<String>(10)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(Color.rgb(4, 3, 10))
        val padH = dp(28)
        val padV = dp(20)
        setPadding(padH, padV, padH, padV)

        val terminalBox = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(18))
            background = GradientDrawable().apply {
                setColor(Color.rgb(7, 5, 16))
                setStroke(dp(2), neonGreen)
                cornerRadius = dp(8).toFloat()
            }
        }

        tvTitle = TextView(context).apply {
            text = "> BOTEANDO APP..."
            textSize = 28f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(neonGreen)
        }

        tvSubtitle = TextView(context).apply {
            text = "MON-CARPLAY LINUX KERNEL // LOW-RAM MODE"
            textSize = 13f
            typeface = Typeface.MONOSPACE
            setTextColor(neonCyan)
        }

        tvBootLog = TextView(context).apply {
            textSize = 14f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.rgb(205, 245, 215))
            setLineSpacing(dp(4).toFloat(), 1f)
            minLines = 6
            maxLines = 8
        }

        tvAsciiBar = TextView(context).apply {
            text = "[░░░░░░░░░░░░░░░░░░░░]   0%"
            textSize = 16f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(neonMagenta)
        }

        progressBar = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = ColorStateList.valueOf(neonGreen)
            progressBackgroundTintList = ColorStateList.valueOf(Color.argb(80, 0, 240, 255))
        }

        terminalBox.addView(tvTitle)
        terminalBox.addView(
            tvSubtitle,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(4)
                bottomMargin = dp(12)
            }
        )
        terminalBox.addView(
            tvBootLog,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        )
        terminalBox.addView(tvAsciiBar)
        terminalBox.addView(
            progressBar,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(10)).apply {
                topMargin = dp(8)
            }
        )

        addView(
            terminalBox,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
    }

    fun addRecoveryButton(onTap: () -> Unit = {}, onRecovery: () -> Unit) {
        addView(Button(context).apply {
            var taps = 0
            text = "RECUPERAR INICIO · 3 TOQUES"
            setOnClickListener {
                onTap()
                taps++
                if (taps >= 3) {
                    isEnabled = false
                    onRecovery()
                } else {
                    text = "RECUPERAR INICIO · $taps/3"
                }
            }
        }, LayoutParams(LayoutParams.MATCH_PARENT, dp(52)))
    }

    fun pushStep(percent: Int, line: String) {
        val clamped = percent.coerceIn(0, 100)
        logLines.add(line)
        if (logLines.size > 7) logLines.removeAt(0)
        tvBootLog.text = logLines.joinToString("\n")
        progressBar.progress = clamped

        val totalSlots = 20
        val filled = (clamped * totalSlots) / 100
        val bar = buildString(totalSlots + 10) {
            append('[')
            repeat(filled) { append('█') }
            repeat(totalSlots - filled) { append('░') }
            append("] ")
            if (clamped < 10) append("  ") else if (clamped < 100) append(' ')
            append(clamped).append('%')
        }
        tvAsciiBar.text = bar
        if (clamped >= 100) {
            tvTitle.text = "> SISTEMA LISTO"
            tvTitle.setTextColor(neonCyan)
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()
}
