package com.lilyroksanne.mon

import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView

/**
 * Cyberpunk-themed lightweight modal dialogs matching Mon's neon dark terminal UI.
 * Used for Voice Picker, Equalizer, Library, Drive Diagnostics, and Track Selection.
 */
internal object CyberDialogs {

    private val bgDark = Color.rgb(9, 5, 22)
    private val bgItem = Color.rgb(16, 9, 34)
    private val bgItemSelected = Color.rgb(38, 12, 68)
    private val neonCyan = Color.rgb(0, 240, 255)
    private val neonMagenta = Color.rgb(255, 42, 133)
    private val neonPurple = Color.rgb(181, 55, 242)
    private val textPrimary = Color.WHITE
    private val textSub = Color.rgb(175, 210, 230)

    data class Option(val title: String, val subtitle: String? = null)

    data class Action(
        val label: String,
        val accent: Int = neonCyan,
        val dismissOnClick: Boolean = true,
        val onClick: (Dialog) -> Unit = {}
    )

    fun showChoiceDialog(
        context: Context,
        title: String,
        options: List<Option>,
        initialSelected: Int = -1,
        accent: Int = neonCyan,
        onSelectionChanged: (Int) -> Unit = {},
        onItemInstantClick: ((Int, Dialog) -> Unit)? = null,
        actions: List<Action>,
        onDismiss: () -> Unit = {}
    ): Dialog {
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density + 0.5f).toInt() }

        val dialog = createBaseDialog(context)
        val root = createShell(context, title, accent, dp)

        var selectedIndex = initialSelected
        val optionAdapter = object : BaseAdapter() {
            override fun getCount() = options.size
            override fun getItem(position: Int) = options[position]
            override fun getItemId(position: Int) = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = convertView as? ChoiceRow ?: ChoiceRow(context, dp)
                row.bind(getItem(position), position == selectedIndex)
                return row
            }
        }
        val maxListHeight = (context.resources.displayMetrics.heightPixels * 0.56f).toInt().coerceAtLeast(dp(180))
        val list = ListView(context).apply {
            adapter = optionAdapter
            divider = ColorDrawable(Color.TRANSPARENT)
            dividerHeight = dp(6)
            setOnItemClickListener { _, _, position, _ ->
                selectedIndex = position
                optionAdapter.notifyDataSetChanged()
                onSelectionChanged(position)
                onItemInstantClick?.invoke(position, dialog)
            }
            if (initialSelected in options.indices) setSelection(initialSelected)
        }
        root.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(8)
            bottomMargin = dp(10)
        })
        root.addView(createActionsRow(context, dialog, actions, dp))

        dialog.setContentView(root)
        dialog.setOnDismissListener { onDismiss() }
        showSized(dialog, context, maxHeight = maxListHeight + dp(140))
        return dialog
    }

    private class ChoiceRow(context: Context, dp: (Int) -> Int) : LinearLayout(context) {
        private val normalBackground = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(bgItem)
            setStroke(dp(1), Color.argb(120, 0, 240, 255))
        }
        private val selectedBackground = GradientDrawable().apply {
            cornerRadius = dp(6).toFloat()
            setColor(bgItemSelected)
            setStroke(dp(2), neonMagenta)
        }
        private val badge = TextView(context).apply {
            textSize = 15f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = dp(20)
        }
        private val titleView = TextView(context).apply {
            textSize = 14f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(textPrimary)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        private val subtitleView = TextView(context).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(textSub)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            addView(badge, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8)
            })
            val textColumn = LinearLayout(context).apply {
                orientation = VERTICAL
                addView(titleView)
                addView(subtitleView)
            }
            addView(textColumn, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        }

        fun bind(option: Option, selected: Boolean) {
            background = if (selected) selectedBackground else normalBackground
            badge.text = if (selected) "▶" else "·"
            badge.setTextColor(if (selected) neonMagenta else neonCyan)
            titleView.text = option.title
            subtitleView.text = option.subtitle
            subtitleView.visibility = if (option.subtitle.isNullOrBlank()) GONE else VISIBLE
        }
    }

    fun showMessageDialog(
        context: Context,
        title: String,
        message: String,
        accent: Int = neonCyan,
        actions: List<Action>
    ): Dialog {
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density + 0.5f).toInt() }

        val dialog = createBaseDialog(context)
        val root = createShell(context, title, accent, dp)

        val scroll = ScrollView(context).apply {
            addView(TextView(context).apply {
                text = message
                textSize = 13f
                typeface = Typeface.MONOSPACE
                setTextColor(Color.rgb(215, 235, 248))
                setLineSpacing(dp(3).toFloat(), 1f)
            })
        }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(8)
            bottomMargin = dp(12)
        })
        root.addView(createActionsRow(context, dialog, actions, dp))

        dialog.setContentView(root)
        val maxH = (context.resources.displayMetrics.heightPixels * 0.72f).toInt().coerceAtLeast(dp(220))
        showSized(dialog, context, maxHeight = maxH)
        return dialog
    }

    fun showInputDialog(
        context: Context,
        title: String,
        initialValue: String,
        hint: String,
        accent: Int = neonPurple,
        onSave: (String) -> Unit,
        onCancel: () -> Unit = {}
    ): Dialog {
        val density = context.resources.displayMetrics.density
        val dp = { v: Int -> (v * density + 0.5f).toInt() }

        val dialog = createBaseDialog(context)
        val root = createShell(context, title, accent, dp)

        val editor = EditText(context).apply {
            isSingleLine = true
            this.hint = hint
            setHintTextColor(Color.rgb(140, 125, 180))
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.MONOSPACE
            setText(initialValue)
            selectAll()
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(bgItem)
                setStroke(dp(1), neonCyan)
            }
        }
        root.addView(editor, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
            bottomMargin = dp(14)
        })
        root.addView(
            createActionsRow(
                context,
                dialog,
                listOf(
                    Action("CANCELAR", neonPurple) { onCancel() },
                    Action("GUARDAR", neonCyan) { onSave(editor.text.toString()) }
                ),
                dp
            )
        )

        dialog.setContentView(root)
        showSized(dialog, context, maxHeight = ViewGroup.LayoutParams.WRAP_CONTENT)
        return dialog
    }

    private fun createBaseDialog(context: Context): Dialog = Dialog(context).apply {
        requestWindowFeature(Window.FEATURE_NO_TITLE)
        window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
    }

    private fun createShell(
        context: Context,
        title: String,
        accent: Int,
        dp: (Int) -> Int
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(bgDark)
            setStroke(dp(2), accent)
        }
        addView(TextView(context).apply {
            text = "// ${title.uppercase()}"
            textSize = 15f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextColor(accent)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        addView(View(context).apply {
            setBackgroundColor((accent and 0x00FFFFFF) or 0x66000000)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1)).apply {
            topMargin = dp(6)
        })
    }

    private fun createActionsRow(
        context: Context,
        dialog: Dialog,
        actions: List<Action>,
        dp: (Int) -> Int
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.END
        val compact = context.resources.displayMetrics.widthPixels < dp(420)
        actions.forEachIndexed { idx, action ->
            val btn = monButton(context, action.label, action.label, action.accent) {
                action.onClick(dialog)
                if (action.dismissOnClick) dialog.dismiss()
            }.apply {
                textSize = if (compact) 11f else 12.5f
                setPadding(dp(if (compact) 6 else 12), 0, dp(if (compact) 6 else 12), 0)
            }
            addView(
                btn,
                LinearLayout.LayoutParams(0, dp(if (compact) 40 else 44), 1f).apply {
                    if (idx > 0) marginStart = dp(if (compact) 5 else 8)
                }
            )
        }
    }

    private fun showSized(dialog: Dialog, context: Context, maxHeight: Int) {
        dialog.show()
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val isPortrait = metrics.widthPixels <= metrics.heightPixels
        val maxAllowed = (metrics.widthPixels - (20 * density).toInt()).coerceAtLeast((240 * density).toInt())
        val targetFraction = if (isPortrait) 0.92f else 0.64f
        val widthPx = (metrics.widthPixels * targetFraction).toInt()
            .coerceIn(minOf((280 * density).toInt(), maxAllowed), minOf((560 * density).toInt(), maxAllowed))
        val clampedHeight = if (maxHeight > 0) {
            maxHeight.coerceAtMost((metrics.heightPixels * 0.86f).toInt())
        } else {
            maxHeight
        }
        dialog.window?.setLayout(widthPx, clampedHeight)
    }
}
