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
import android.widget.EditText
import android.widget.LinearLayout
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
        val itemContainers = ArrayList<LinearLayout>(options.size)
        val itemBadges = ArrayList<TextView>(options.size)

        fun styleItem(idx: Int) {
            val isSel = idx == selectedIndex
            val box = itemContainers[idx]
            val badge = itemBadges[idx]
            box.background = GradientDrawable().apply {
                cornerRadius = dp(6).toFloat()
                setColor(if (isSel) bgItemSelected else bgItem)
                setStroke(dp(if (isSel) 2 else 1), if (isSel) neonMagenta else Color.argb(120, 0, 240, 255))
            }
            badge.text = if (isSel) "▶" else "·"
            badge.setTextColor(if (isSel) neonMagenta else neonCyan)
        }

        val listLayout = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        options.forEachIndexed { index, opt ->
            val badge = TextView(context).apply {
                textSize = 15f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
                minWidth = dp(20)
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply {
                    text = opt.title
                    textSize = 14f
                    typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                    setTextColor(textPrimary)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (!opt.subtitle.isNullOrBlank()) {
                    addView(TextView(context).apply {
                        text = opt.subtitle
                        textSize = 11f
                        typeface = Typeface.MONOSPACE
                        setTextColor(textSub)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isClickable = true
                isFocusable = true
                addView(badge, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                })
                addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener {
                    val prev = selectedIndex
                    selectedIndex = index
                    if (prev in itemContainers.indices) styleItem(prev)
                    styleItem(index)
                    onSelectionChanged(index)
                    onItemInstantClick?.invoke(index, dialog)
                }
            }
            itemContainers.add(row)
            itemBadges.add(badge)
            styleItem(index)
            listLayout.addView(
                row,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
            )
        }

        val maxListHeight = (context.resources.displayMetrics.heightPixels * 0.56f).toInt().coerceAtLeast(dp(180))
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(listLayout)
        }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
            topMargin = dp(8)
            bottomMargin = dp(10)
        })
        root.addView(createActionsRow(context, dialog, actions, dp))

        dialog.setContentView(root)
        dialog.setOnDismissListener { onDismiss() }
        showSized(dialog, context, maxHeight = maxListHeight + dp(140))
        return dialog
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
        actions.forEachIndexed { idx, action ->
            val btn = monButton(context, action.label, action.label, action.accent) {
                action.onClick(dialog)
                if (action.dismissOnClick) dialog.dismiss()
            }.apply {
                textSize = 12.5f
                setPadding(dp(12), 0, dp(12), 0)
            }
            addView(
                btn,
                LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                    if (idx > 0) marginStart = dp(8)
                }
            )
        }
    }

    private fun showSized(dialog: Dialog, context: Context, maxHeight: Int) {
        dialog.show()
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val widthPx = (metrics.widthPixels * 0.62f).toInt().coerceIn((300 * density).toInt(), (560 * density).toInt())
        dialog.window?.setLayout(widthPx, maxHeight)
    }
}
