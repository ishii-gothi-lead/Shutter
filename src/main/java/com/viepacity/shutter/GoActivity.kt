package com.viepacity.shutter

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * Go to (owner, 2026-12-24): a reference such as "R278" taken straight back to where it stands in the app in front.
 * Choose the words and pick "Go to" in the menu over them, or open Go to from Shutter's icon and type the number.
 * Shutter then scrolls the app back until the place is in view, and leaves a Back key to return to where you were.
 */
class GoActivity : Activity() {
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val chosen = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        if (!chosen.isNullOrBlank()) { go(chosen); return }
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * d).toInt(), (22 * d).toInt(), (24 * d).toInt(), (18 * d).toInt()); setBackgroundColor(0xFFFAF8F5.toInt())
        }
        col.addView(TextView(this).apply { text = "Go to"; textSize = 24f; setTextColor(0xFF2B2A28.toInt()); paint.isFakeBoldText = true })
        col.addView(TextView(this).apply { text = "The number of the place, such as R278"; textSize = 17f; setTextColor(0xFF5E5850.toInt()); setPadding(0, (6 * d).toInt(), 0, (12 * d).toInt()) })
        val field = EditText(this).apply { hint = "R278"; textSize = 22f; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS; imeOptions = EditorInfo.IME_ACTION_GO; setSingleLine() }
        col.addView(field)
        val btn = Button(this).apply { text = "Go"; textSize = 18f; isAllCaps = false }
        col.addView(btn)
        val run = { val t = field.text.toString(); if (t.isNotBlank()) go(t) }
        btn.setOnClickListener { run() }
        field.setOnEditorActionListener { _, a, e -> if (a == EditorInfo.IME_ACTION_GO || e?.keyCode == KeyEvent.KEYCODE_ENTER) { run(); true } else false }
        setContentView(col)
        field.requestFocus()
    }

    private fun go(raw: String) {
        val ref = ShutterService.refOf(raw)
        val s = ShutterService.instance
        when {
            ref == null -> Toast.makeText(this, "No place number in \u201C${raw.take(30)}\u201D", Toast.LENGTH_SHORT).show()
            s == null -> Toast.makeText(this, "Turn Shutter on first, in its own screen", Toast.LENGTH_LONG).show()
            else -> s.goTo(ref)
        }
        finish()
    }
}
