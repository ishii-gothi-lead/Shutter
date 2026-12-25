package com.viepacity.shutter

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Shutter's one screen: turn it on once, or bring the button back after it was tucked away. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var go: Button

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val d = resources.displayMetrics.density
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
            setPadding((32 * d).toInt(), (48 * d).toInt(), (32 * d).toInt(), (48 * d).toInt()); setBackgroundColor(0xFFFAF8F5.toInt())
        }
        col.addView(TextView(this).apply { text = "Shutter"; textSize = 34f; setTextColor(0xFF2B2A28.toInt()); paint.isFakeBoldText = true })
        col.addView(TextView(this).apply {
            text = "One button that floats over everything. Tap it for a screenshot; it steps out of the picture. Drag it anywhere. Hold it and it folds into a slim tab at the edge; tap the tab to bring it back."
            textSize = 19f; setTextColor(0xFF5E5850.toInt()); setPadding(0, (12 * d).toInt(), 0, (28 * d).toInt()); setLineSpacing(0f, 1.25f)
        })
        status = TextView(this).apply { textSize = 18f; setTextColor(0xFF2B2A28.toInt()); setPadding(0, 0, 0, (16 * d).toInt()) }
        col.addView(status)
        go = Button(this).apply { textSize = 19f; isAllCaps = false }
        col.addView(go)
        // keys above the keyboard (owner, 2026-12-22): on or off, which side, which size
        val p = getSharedPreferences("shutter", MODE_PRIVATE)
        col.addView(TextView(this).apply { text = "Keys above the keyboard"; textSize = 21f; setTextColor(0xFF2B2A28.toInt()); paint.isFakeBoldText = true
            setPadding(0, (34 * d).toInt(), 0, (8 * d).toInt()) })
        fun row(items: List<Pair<String, () -> Boolean>>, pick: (Int) -> Unit) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val bs = items.map { (t, _) -> Button(this).apply { text = t; textSize = 18f; isAllCaps = false } }
            fun paint() = bs.forEachIndexed { i, b -> b.alpha = if (items[i].second()) 1f else 0.55f; b.text = (if (items[i].second()) "\u2713 " else "") + items[i].first }
            bs.forEachIndexed { i, b -> b.setOnClickListener { pick(i); paint(); ShutterService.instance?.refreshKeys() }; r.addView(b) }
            paint(); col.addView(r)
        }
        row(listOf("On" to { p.getBoolean("keys", true) }, "Off" to { !p.getBoolean("keys", true) })) { p.edit().putBoolean("keys", it == 0).apply() }
        row(listOf("Left" to { p.getString("keySide2", "left") != "right" }, "Right" to { p.getString("keySide2", "left") == "right" })) { p.edit().putString("keySide2", if (it == 0) "left" else "right").apply() }
        row(listOf(36, 40, 48).map { n -> "Size $n" to { p.getInt("keySize2", 40) == n } }) { p.edit().putInt("keySize2", listOf(36, 40, 48)[it]).apply() }
        // place numbers you can tap (owner, 2026-12-24)
        col.addView(TextView(this).apply { text = "Place numbers you can tap"; textSize = 21f; setTextColor(0xFF2B2A28.toInt()); paint.isFakeBoldText = true
            setPadding(0, (34 * d).toInt(), 0, (4 * d).toInt()) })
        col.addView(TextView(this).apply { text = "When a number such as R278 points back to a place, it gets a soft yellow highlight in any app. Tap it to go there; Back returns you."
            textSize = 17f; setTextColor(0xFF5E5850.toInt()); setPadding(0, 0, 0, (8 * d).toInt()) })
        row(listOf("On" to { p.getBoolean("marks", true) }, "Off" to { !p.getBoolean("marks", true) })) { p.edit().putBoolean("marks", it == 0).apply(); if (it == 1) ShutterService.instance?.clearMarks() }
        col.addView(TextView(this).apply { text = "Remember pages"; textSize = 21f; setTextColor(0xFF2B2A28.toInt()); paint.isFakeBoldText = true
            setPadding(0, (34 * d).toInt(), 0, (4 * d).toInt()) })
        col.addView(TextView(this).apply { text = "Shutter remembers the lines it has seen on the page in front, so going to a place is one smooth glide. Kept in memory only, never saved or sent, forgotten when you leave the app. Password fields and private screens are never read."
            textSize = 17f; setTextColor(0xFF5E5850.toInt()); setPadding(0, 0, 0, (8 * d).toInt()) })
        row(listOf("On" to { p.getBoolean("remember", true) }, "Off" to { !p.getBoolean("remember", true) })) { p.edit().putBoolean("remember", it == 0).apply(); if (it == 1) ShutterService.instance?.forgetPage() }
        col.addView(TextView(this).apply { text = "RimNote in pictures"; textSize = 21f; setTextColor(0xFF2B2A28.toInt()); paint.isFakeBoldText = true
            setPadding(0, (34 * d).toInt(), 0, (8 * d).toInt()) })
        row(listOf("Stays in" to { p.getBoolean("rimIn", true) }, "Steps out" to { !p.getBoolean("rimIn", true) })) { p.edit().putBoolean("rimIn", it == 0).apply() }
        setContentView(col)
    }

    override fun onResume() {
        super.onResume()
        val svc = ShutterService.instance
        if (svc == null) {
            status.text = "To turn it on: Settings › Accessibility › Installed apps › Shutter, then switch it on."
            go.text = "Open Accessibility settings"
            go.setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        } else {
            // opening Shutter brings the button back if it was tucked away
            getSharedPreferences("shutter", MODE_PRIVATE).edit().putBoolean("hidden", false).apply()
            svc.show()
            val bn = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
            status.text = "Shutter is on. The button is on your screen.\nBuild $bn"
            go.text = "Done"
            go.setOnClickListener { finish() }
        }
    }
}
