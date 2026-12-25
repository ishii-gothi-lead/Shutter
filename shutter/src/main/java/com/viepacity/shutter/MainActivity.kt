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
        // Shutter's settings live on its Dock (owner, 2026-12-25)
        col.addView(TextView(this).apply { text = "Settings"; textSize = 21f; setTextColor(0xFF2B2A28.toInt()); paint.isFakeBoldText = true
            setPadding(0, (34 * d).toInt(), 0, (4 * d).toInt()) })
        col.addView(TextView(this).apply { text = "Shutter's settings live on its Dock. Drag the button to either edge of the screen: the Dock rises to meet it. Tap Shutter while it rests there and its settings slide out beside it."
            textSize = 17f; setTextColor(0xFF5E5850.toInt()); setLineSpacing(0f, 1.2f) })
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
