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
        // Find rises from the bottom edge and rides just above the keyboard (owner, 2026-12-25: "should never be under
        // the fold"); what matches drops in above the box as each letter lands (R457, the search pill)
        val d = resources.displayMetrics.density
        fun px(v: Float) = (v * d).toInt()
        window.setGravity(Gravity.BOTTOM)
        window.setLayout(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0x00000000))
        window.setDimAmount(0.12f)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(14f), px(8f), px(14f), px(10f)) }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(px(6f), px(6f), px(6f), px(6f))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = 18 * d }; elevation = 6 * d; visibility = android.view.View.GONE }
        col.addView(list, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(8f) })
        val pill = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(px(16f), px(4f), px(6f), px(4f))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = 28 * d; setStroke(px(2f), 0xFFE8743B.toInt()) }; elevation = 8 * d }
        val field = EditText(this).apply { hint = "Find: R278, or words such as dogs fighting"; textSize = 19f; background = null
            inputType = InputType.TYPE_CLASS_TEXT; imeOptions = EditorInfo.IME_ACTION_GO; setSingleLine() }
        pill.addView(field, LinearLayout.LayoutParams(0, -2, 1f))
        val btn = TextView(this).apply { text = "Go"; textSize = 18f; setTextColor(0xFFFFFFFF.toInt()); paint.isFakeBoldText = true; setPadding(px(20f), px(10f), px(20f), px(10f))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFE8743B.toInt()); cornerRadius = 22 * d } }
        pill.addView(btn)
        col.addView(pill, LinearLayout.LayoutParams(-1, -2))
        val run = { val t = field.text.toString(); if (t.isNotBlank()) go(t) }
        btn.setOnClickListener { run() }
        field.setOnEditorActionListener { _, a, e -> if (a == EditorInfo.IME_ACTION_GO || e?.keyCode == KeyEvent.KEYCODE_ENTER) { run(); true } else false }
        field.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b0: Int, c: Int, e: Int) {}
            override fun onTextChanged(a: CharSequence?, b0: Int, c: Int, e: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                val q = e?.toString().orEmpty(); list.removeAllViews()
                val hits = if (q.trim().length >= 2) ShutterService.instance?.peek(q).orEmpty() else emptyList()
                list.visibility = if (hits.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                for (h in hits) list.addView(TextView(this@GoActivity).apply { text = h.take(110); textSize = 16f; maxLines = 2; setTextColor(0xFF2B2622.toInt())
                    setPadding(px(12f), px(9f), px(12f), px(9f)); setOnClickListener { ShutterService.instance?.goLine(h); finish() } })
            }
        })
        setContentView(col)
        field.requestFocus()
    }

    private fun go(raw0: String) {
        val raw = raw0.trim().trim(':', '.', ',', ';', '\u2022', '*', ' ', '"', '\u201C', '\u201D')
        // a place number alone ("R278", "278", "\u00a712") goes to that place; anything else is words to find
        val isRef = Regex("^\\s*([A-Za-z]{1,3}|\u00a7)?\\s*\\d{1,5}\\s*$").matches(raw)
        val ref = if (isRef) ShutterService.refOf(raw.replace("\u00a7", "\u00a7")) else null
        val s = ShutterService.instance
        when {
            s == null -> Toast.makeText(this, "Turn Shutter on first, in its own screen", Toast.LENGTH_LONG).show()
            ref != null -> s.goTo(if (raw.trim().startsWith("\u00a7")) "\u00a7" + ref.drop(1) else ref)
            !s.goWords(raw) -> Toast.makeText(this, "Nothing to find in \u201C${raw.take(30)}\u201D", Toast.LENGTH_SHORT).show()
        }
        finish()
    }
}
