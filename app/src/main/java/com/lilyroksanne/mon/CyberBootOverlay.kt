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
internal class CyberBootOverlay(context: Context, isDark: Boolean = true) : LinearLayout(context) {

    private val neonGreen = Color.parseColor(if (isDark) "#39FF14" else "#0A9C6D")
    private val neonCyan = Color.parseColor(if (isDark) "#00F0FF" else "#007B8A")
    private val neonMagenta = Color.parseColor(if (isDark) "#FF2A6D" else "#D91B5C")
    private val bgMain = Color.parseColor(if (isDark) "#0D0A1A" else "#F2EFFA")
    private val boxBg = Color.parseColor(if (isDark) "#141028" else "#FFFFFF")
    private val logColor = Color.parseColor(if (isDark) "#CDF5D7" else "#19142C")

    private val tvTitle: TextView
    private val tvSubtitle: TextView
    private val tvBootLog: TextView
    private val tvAsciiBar: TextView
    private val progressBar: ProgressBar
    private val logLines = ArrayList<String>(10)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(bgMain)
        val compact = resources.displayMetrics.widthPixels < dp(420) || resources.displayMetrics.heightPixels < dp(420)
        val padH = dp(if (compact) 14 else 28)
        val padV = dp(if (compact) 12 else 20)
        setPadding(padH, padV, padH, padV)

        val terminalBox = LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(dp(if (compact) 12 else 20), dp(if (compact) 12 else 18), dp(if (compact) 12 else 20), dp(if (compact) 12 else 18))
            background = GradientDrawable().apply {
                setColor(boxBg)
                setStroke(dp(2), neonGreen)
                cornerRadius = 0f
            }
        }

        tvTitle = TextView(context).apply {
            text = "> BOTEANDO APP..."
            textSize = if (compact) 21f else 28f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(neonGreen)
        }

        tvSubtitle = TextView(context).apply {
            text = "MON-CARPLAY LINUX KERNEL // LOW-RAM MODE"
            textSize = if (compact) 11f else 13f
            typeface = Typeface.MONOSPACE
            setTextColor(neonCyan)
        }

        tvBootLog = TextView(context).apply {
            textSize = if (compact) 11.5f else 14f
            typeface = Typeface.MONOSPACE
            setTextColor(logColor)
            setLineSpacing(dp(if (compact) 2 else 4).toFloat(), 1f)
            minLines = if (compact) 5 else 6
            maxLines = 8
        }

        tvAsciiBar = TextView(context).apply {
            text = "[░░░░░░░░░░░░░░░░░░░░]   0%"
            textSize = if (compact) 13f else 16f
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
