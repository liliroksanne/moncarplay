package com.lilyroksanne.mon

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.widget.Button

internal fun monButton(context: Context, title: String, description: String, accent: Int, action: () -> Unit) =
    Button(context).apply {
        text = title
        textSize = 11.5f
        isAllCaps = false
        typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        contentDescription = description
        setTextColor(Color.WHITE)
        background = monControlBackground(context, accent)
        stateListAnimator = null
        minWidth = 0
        minimumWidth = 0
        minHeight = 0
        minimumHeight = 0
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        val padding = (4 * resources.displayMetrics.density + 0.5f).toInt()
        setPadding(padding, 0, padding, 0)
        setOnClickListener { action() }
    }

internal fun monControlBackground(context: Context, accent: Int): RippleDrawable {
    val density = context.resources.displayMetrics.density
    val fill = GradientDrawable().apply {
        cornerRadius = 6 * density
        color = ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.rgb(20, 12, 32), Color.rgb(14, 7, 30))
        )
        setStroke(density.toInt().coerceAtLeast(1), accent)
    }
    val feedback = ColorStateList.valueOf((accent and 0x00FFFFFF) or 0x33000000)
    return RippleDrawable(feedback, fill, null)
}
