package com.viepacity.shutter

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * Shutter (owner, 2026-12-21): one floating button. Tap it and the tablet takes its own screenshot, saved to Gallery;
 * the button steps out of the picture for that instant. Drag it anywhere; it stays where left. Hold it to tuck it away
 * until Shutter is opened again. It reads the screen only when asked to Go to a place (owner, 2026-12-24).
 */
class ShutterService : AccessibilityService() {
    private lateinit var wm: WindowManager
    private var button: View? = null
    private var lp: WindowManager.LayoutParams? = null
    private val main = Handler(Looper.getMainLooper())

    override fun onServiceConnected() {
        listen()
        super.onServiceConnected()
        instance = this
        wm = getSystemService(WindowManager::class.java)
        if (!hidden(this)) show()
    }

    /* RimNote's red back key (owner, 2026-12-23): from Google's voice panel back to the keyboard. Android lets a helper
       like Shutter switch keyboards; RimNote asks, Shutter switches to the first keyboard that isn't the voice panel. */
    /* Back to the keyboard (owner, 2026-12-23: "it makes the blank keyboard area drop and come right back"): the
       typing keyboard is picked from Android's own list of keyboards (Samsung's first, then Gboard, then any that
       isn't a voice panel), and RimNote is told what happened, for its voice record. */
    /** Find the voice panel's microphone (its "Tap to speak" button) and tap it. */
    private fun tapVoiceMic(): Boolean {
        val w = runCatching { windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD } }.getOrNull() ?: return false
        val root = w.root ?: return false
        val words = listOf("speak", "microphone", "mic", "voice", "listen")
        fun find(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
            if (n == null) return null
            val d = ((n.contentDescription ?: "").toString() + " " + (n.text ?: "").toString() + " " + (n.viewIdResourceName ?: "")).lowercase()
            if (n.isClickable && words.any { d.contains(it) } && !d.contains("setting")) return n
            for (k in 0 until n.childCount) find(n.getChild(k))?.let { return it }
            return null
        }
        // already listening ("Tap to pause"): leave it be, a tap would pause it (the second tone, owner, 2026-12-24)
        fun says(n: android.view.accessibility.AccessibilityNodeInfo?, w: String, d: Int = 0): Boolean {
            if (n == null || d > 40) return false
            if (((n.text ?: "").toString() + " " + (n.contentDescription ?: "").toString()).contains(w, true)) return true
            for (k in 0 until n.childCount) if (says(n.getChild(k), w, d + 1)) return true
            return false
        }
        if (says(root, "pause") || says(root, "listening")) return true
        val mic = find(root) ?: return false
        return mic.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
    }
    private val keyboardAsk = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) {
            val said = { r: String -> runCatching { sendBroadcast(android.content.Intent("com.viepacity.rimnote.KEYBOARD_SAID").setPackage("com.viepacity.rimnote").putExtra("r", r)) } }
            if (android.os.Build.VERSION.SDK_INT < 30) { said("Android too old to switch"); return }
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            val ids = runCatching { imm.enabledInputMethodList.map { it.id } }.getOrNull().orEmpty()
            fun voice(id: String) = id.contains("voiceime", true) || id.contains("googletts", true) || id.contains(".tts", true)
            val keys = ids.firstOrNull { it.contains("honeyboard", true) } ?: ids.firstOrNull { it.contains("inputmethod.latin", true) }
                ?: ids.firstOrNull { !voice(it) }
            if (keys == null && i.action != "com.viepacity.shutter.VOICE") { said("no typing keyboard found among " + ids.size); return }
            // voice typing already up: tap its own microphone, so it listens again (owner, 2026-12-24: the microphone
            // must stay and work every time)
            if (i.action == "com.viepacity.shutter.VOICE") {
                val cur = runCatching { android.provider.Settings.Secure.getString(contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD) }.getOrNull() ?: ""
                if (voice(cur)) { said(if (tapVoiceMic()) "tapped voice typing's microphone" else "voice typing is up; its microphone wasn't found"); return }
            }
            val target = if (i.action == "com.viepacity.shutter.VOICE") ids.firstOrNull { voice(it) } ?: run { said("no voice typing among the keyboards"); return } else keys ?: return
            val ok = runCatching { softKeyboardController.switchToInputMethod(target) }.getOrDefault(false)
            said((if (ok) "switched to " else "Android refused the switch to ") + target)
        }
    }
    private var asking = false
    private fun listen() { if (asking) return; asking = true
        runCatching { if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(keyboardAsk, android.content.IntentFilter("com.viepacity.shutter.KEYBOARD").apply { addAction("com.viepacity.shutter.VOICE") }, Context.RECEIVER_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(keyboardAsk, android.content.IntentFilter("com.viepacity.shutter.KEYBOARD").apply { addAction("com.viepacity.shutter.VOICE") }) } }
    override fun onDestroy() { hide(); dropKeys(); clearMarks(); if (asking) runCatching { unregisterReceiver(keyboardAsk) }; instance = null; super.onDestroy() }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        when (e.eventType) {
            AccessibilityEvent.TYPE_VIEW_TEXT_SELECTION_CHANGED -> { chosen = e.toIndex > e.fromIndex && e.fromIndex >= 0; placeKeys() }
            AccessibilityEvent.TYPE_VIEW_FOCUSED -> { chosen = false; placeKeys() }
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> { clearMarks(); markSoon(450) }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> markSoon(700)
            else -> { placeKeys(); markSoon(450) }
        }
    }

    /* Keys above the keyboard (owner, 2026-12-22, "RimNote · R196 keyboard key": "the quote key and drop key on the
       right side are perfect"): while any keyboard is up, a key just above it puts it away; while words are chosen, a
       quote key beside it wraps them in quote marks. Right or left is the user's choice. */
    private var keys: KeyBar? = null
    private var keysLp: WindowManager.LayoutParams? = null
    private var chosen = false
    private val kbRect = android.graphics.Rect()
    private fun placeKeys() {
        val p = getSharedPreferences("shutter", Context.MODE_PRIVATE)
        if (!p.getBoolean("keys", true)) { dropKeys(); return }
        // RimNote has its own keyboard key: over a RimNote page, Shutter's keys step aside (owner, 2026-12-22: two down
        // keys stacked on each other)
        val front = runCatching { windows.firstOrNull { it.isFocused }?.root?.packageName?.toString() }.getOrNull()
        if (front == "com.viepacity.rimnote") { dropKeys(); return }
        val ime = runCatching { windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD } }.getOrNull()
        if (ime == null) { dropKeys(); return }
        ime.getBoundsInScreen(kbRect)
        if (kbRect.height() < dp(80f)) { dropKeys(); return }
        // owner, 2026-12-22: on the right it covered send and the microphone; left, 40, as ViePacity's key on the phone
        val tablet = resources.configuration.smallestScreenWidthDp >= 600
        val size = dp(p.getInt("keySize2", 40).toFloat()); val gap = dp(10f)
        val n = if (chosen) 2 else 1
        val w = size * n + gap * (n - 1)
        val right = p.getString("keySide2", "left") == "right"
        val l = keysLp ?: WindowManager.LayoutParams(w, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START; title = "Shutter keys" }
        l.width = w; l.height = size
        l.x = if (right) kbRect.right - w - dp(16f) else kbRect.left + dp(if (tablet) 12f else 6f)
        l.y = kbRect.top - size - dp(14f)
        // a button already there (send, a microphone): the keys step aside along their row, or up a row
        // (owner, 2026-12-25: "the down key is in the way", a remedy for now)
        runCatching { stepAside(l, w, size) }
        val v = keys ?: KeyBar(this, right, { performGlobalAction(GLOBAL_ACTION_BACK) }, { quoteChosen() }).also { keys = it }
        val sig = "${l.x},${l.y},$w,$size,$chosen,$right"
        if (v.quote != chosen || v.right != right) { v.quote = chosen; v.right = right; v.invalidate() }
        if (v.parent == null) runCatching { wm.addView(v, l) }.onSuccess { placed = sig }
        else if (sig != placed) runCatching { wm.updateViewLayout(v, l) }.onSuccess { placed = sig }
        keysLp = l
    }
    private fun stepAside(l: WindowManager.LayoutParams, w: Int, h: Int) {
        val root = rootInActiveWindow ?: return
        val taken = mutableListOf<android.graphics.Rect>()
        fun walk(n: android.view.accessibility.AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 40) return
            if (n.isClickable || n.isEditable) { val r = android.graphics.Rect(); n.getBoundsInScreen(r); if (r.width() < dp(240f) && r.height() < dp(140f)) taken.add(r) }
            for (k in 0 until n.childCount) walk(n.getChild(k), d + 1)
        }
        walk(root, 0)
        fun free(x: Int, y: Int): Boolean { val me = android.graphics.Rect(x - dp(4f), y - dp(4f), x + w + dp(4f), y + h + dp(4f)); return taken.none { android.graphics.Rect.intersects(it, me) } }
        if (free(l.x, l.y)) return
        val sw = resources.displayMetrics.widthPixels; val step = dp(8f)
        val xs = (0..(sw / step)).map { it * step }.filter { it + w <= sw - dp(4f) }.sortedBy { kotlin.math.abs(it - l.x) }
        xs.firstOrNull { free(it, l.y) }?.let { l.x = it; return }
        val up = l.y - h - dp(10f)
        if (free(l.x, up)) l.y = up
    }
    fun refreshKeys() { dropKeys(); keys = null; keysLp = null; placeKeys() }
    private var placed = ""
    private fun dropKeys() { placed = ""; keys?.let { if (it.parent != null) runCatching { wm.removeView(it) } } }

    /** the chosen words, wrapped in quote marks (or the marks taken off when they're already there) */
    private fun quoteChosen() {
        val n = runCatching { rootInActiveWindow?.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull() ?: return
        val t = n.text?.toString() ?: return
        val a = n.textSelectionStart; val b = n.textSelectionEnd
        if (a < 0 || b <= a || b > t.length) return
        val on = a > 0 && b < t.length && t[a - 1] == '\u201C' && t[b] == '\u201D'
        val nt = if (on) t.substring(0, a - 1) + t.substring(a, b) + t.substring(b + 1) else t.substring(0, a) + "\u201C" + t.substring(a, b) + "\u201D" + t.substring(b)
        val args = android.os.Bundle().apply { putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, nt) }
        if (n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            val s0 = if (on) a - 1 else a + 1; val s1 = if (on) b - 1 else b + 1
            n.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_SELECTION, android.os.Bundle().apply {
                putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, s0)
                putInt(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, s1) })
        }
    }
    override fun onInterrupt() {}

    private fun dp(v: Float) = (v * resources.displayMetrics.density).toInt()

    fun show() {
        if (button != null) return
        val p = getSharedPreferences("shutter", Context.MODE_PRIVATE)
        val size = btnSize()
        val l = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = p.getInt("x", resources.displayMetrics.widthPixels - size - dp(16f))
            y = p.getInt("y", resources.displayMetrics.heightPixels / 2)
            title = "Shutter"
        }
        val v = ShutterButton(this)
        wire(v, l)
        runCatching { wm.addView(v, l) }.onSuccess { button = v; lp = l
            if (p.getBoolean("docked", false)) { quietDock = true; dock(v, l, p.getBoolean("dockRight", true)) }
            placeModeDot(); lookForMode(false) }
    }

    fun hide() { modeDot?.let { runCatching { wm.removeView(it) } }; modeDot = null; closePanel(); dockView?.let { runCatching { wm.removeView(it) } }; dockView = null; button?.let { runCatching { wm.removeView(it) } }; button = null }

    // ---------------------------------------------------------------------------------------------------------------
    // The Dock (owner, 2026-12-25: "these should be in / on the Dock"; preview R379): drag Shutter to either edge and its
    // Dock rises to meet it, an even tint with a white rim, as ViePort's. Resting there, Shutter fades; a touch brings it
    // back. Tap it while docked and Shutter's settings slide out beside it. Drag it away and it is just the button again.
    private fun nearEdge(l: WindowManager.LayoutParams): Boolean { val w = resources.displayMetrics.widthPixels; return l.x <= dp(96f) || l.x + l.width >= w - dp(96f) }
    private var ghostV: View? = null; private var ghostLp: WindowManager.LayoutParams? = null
    /** while Shutter is carried near an edge, its Dock shows faintly there, so you can see where it will rest */
    private fun ghost(l: WindowManager.LayoutParams) {
        if (docked || !nearEdge(l)) { dropGhost(); return }
        val w = resources.displayMetrics.widthPixels; val right = l.x + l.width / 2 > w / 2
        val gl = ghostLp ?: WindowManager.LayoutParams(dockW(), dockH(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; title = "Shutter Dock, near" }
        gl.x = if (right) w - dockW() else 0; gl.y = l.y + l.height / 2 - dockH() / 2
        val g = ghostV ?: View(this).also { ghostV = it; it.alpha = 0f }
        g.background = android.graphics.drawable.GradientDrawable().apply { setColor(0x24E8743B); setStroke(dp(2f), 0xCCFFFFFF.toInt())
            val c = dp(26f).toFloat(); cornerRadii = if (right) floatArrayOf(c, c, 0f, 0f, 0f, 0f, c, c) else floatArrayOf(0f, 0f, c, c, c, c, 0f, 0f) }
        if (g.parent == null) { if (runCatching { wm.addView(g, gl) }.isSuccess) { ghostLp = gl; g.animate().alpha(1f).setDuration(260).start()
            // the Dock calls as Shutter comes near (owner, 2026-12-25: "over here!", like ViePacity), once per approach
            if (System.currentTimeMillis() - lastCall > 2500) { lastCall = System.currentTimeMillis(); dockTone() } } }
        else runCatching { wm.updateViewLayout(g, gl) }
    }
    private var lastCall = 0L
    private fun dropGhost() { ghostV?.let { if (it.parent != null) runCatching { wm.removeView(it) } }; ghostV = null; ghostLp = null }
    // the mode dot: as small as RimNote's page dots, in the top corner above everything; orange = RimNote, blue = ViePacity
    private val lookIn = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) {
            val p = getSharedPreferences("shutter", Context.MODE_PRIVATE)
            if (!i.getBooleanExtra("pair", true)) { p.edit().remove("pairA").remove("pairB").apply() }
            else p.edit().putInt("pairA", i.getIntExtra("a", 0xFFB5E3D8.toInt())).putInt("pairB", i.getIntExtra("b", 0xFF4A3327.toInt())).apply()
            (button as? ShutterButton)?.let { b -> b.pairA = p.getInt("pairA", 0xFFB5E3D8.toInt()); b.pairB = p.getInt("pairB", 0xFF4A3327.toInt()); b.invalidate() } } }
    private var lookListening = false
    /* ViePacity's camera at ViePort's own size (owner, 2026-12-25: "can you make it original size?"): ViePort's tile is
       56 on a phone and 76 on a tablet, its picture 8 inside that; Shutter's drawing sits 5 inside its window */
    private fun vieMode() = getSharedPreferences("shutter", Context.MODE_PRIVATE).getString("mode", "rimnote") == "viepacity"
    // a phone's own sizes (owner, 2026-12-25, R491): Shutter 46, its Dock 54 by 88; the tablet keeps 60 and 72 by 118
    private fun phone() = resources.configuration.smallestScreenWidthDp < 600
    private fun btnSize(): Int = if (!vieMode()) (if (phone()) dp(46f) else dp(60f)) else if (!phone()) dp(78f) else dp(58f)
    private fun dockW() = if (phone()) dp(54f) else dp(72f)
    private fun dockH() = if (phone()) dp(88f) else dp(118f)
    private fun resizeButton() {
        val v = button ?: return; val l = lp ?: return
        if ((v as? ShutterButton)?.tucked == true) return
        val n = btnSize(); if (l.width == n) return
        val cx = l.x + l.width / 2; val cy = l.y + l.height / 2
        l.width = n; l.height = n; l.x = cx - n / 2; l.y = cy - n / 2
        if (docked) { val w = resources.displayMetrics.widthPixels; l.x = if (l.x + n / 2 > w / 2) w - n else 0 }
        runCatching { wm.updateViewLayout(v, l) }
    }
    // ViePacity answers each capture it was asked for; without an answer, the picture is taken as an ordinary screenshot
    private var heardAt = 0L
    private val heard = object : android.content.BroadcastReceiver() { override fun onReceive(c: Context, i: android.content.Intent) { heardAt = System.currentTimeMillis() } }
    private var heardListening = false
    /** Shutter's look follows the mode: ViePort's tile for ViePacity, cream with the orange ring for RimNote (a soft cross-fade) */
    private fun lookForMode(fade: Boolean) {
        val b = button as? ShutterButton ?: return
        if (!lookListening) { lookListening = true; runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(lookIn, android.content.IntentFilter("com.viepacity.shutter.LOOK"), Context.RECEIVER_EXPORTED)
            else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(lookIn, android.content.IntentFilter("com.viepacity.shutter.LOOK")) } }
        getSharedPreferences("shutter", Context.MODE_PRIVATE).let { b.pairA = it.getInt("pairA", 0xFFB5E3D8.toInt()); b.pairB = it.getInt("pairB", 0xFF4A3327.toInt()) }
        val vie = getSharedPreferences("shutter", Context.MODE_PRIVATE).getString("mode", "rimnote") == "viepacity"
        if (b.vie == vie) { b.invalidate(); return }
        if (!fade) { b.vie = vie; resizeButton(); b.invalidate(); return }
        val keep = b.alpha
        b.animate().alpha(0f).setDuration(220).withEndAction { b.vie = vie; resizeButton(); b.invalidate(); b.animate().alpha(keep).setDuration(320).start() }.start()
    }
    private var modeDot: View? = null
    fun placeModeDot() {
        val prefs = getSharedPreferences("shutter", Context.MODE_PRIVATE)
        val col = if (prefs.getString("mode", "rimnote") == "viepacity") 0xFF3B7BE0.toInt() else 0xFFE8743B.toInt()
        val v = (modeDot as? DotView) ?: DotView(this).also { modeDot = it }
        v.c = col; v.invalidate()
        if (v.parent == null) {
            val sz = dp(10f); val top = resources.getIdentifier("status_bar_height", "dimen", "android").let { if (it > 0) resources.getDimensionPixelSize(it) else dp(24f) }
            val right = prefs.getString("dotSide", "right") != "left"
            val l = WindowManager.LayoutParams(sz, sz, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or (if (right) Gravity.END else Gravity.START); x = dp(12f); y = top + dp(6f); title = "Shutter mode" }
            runCatching { wm.addView(v, l) }
        }
    }
    private var docked = false
    private var dockRight = true
    private var dockView: View? = null
    private val rest = Runnable { if (docked) button?.animate()?.alpha(0.45f)?.setDuration(600)?.start() }
    private fun wakeDocked(v: View) { if (!docked) return; main.removeCallbacks(rest); v.animate().alpha(1f).setDuration(200).start() }
    private fun dock(v: View, l: WindowManager.LayoutParams, right: Boolean) {
        val w = resources.displayMetrics.widthPixels
        docked = true; dockRight = right
        getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putBoolean("docked", true).putBoolean("dockRight", right).apply()
        l.x = if (right) w - l.width - dp(6f) else dp(6f)
        dockView?.let { runCatching { wm.removeView(it) } }
        val d = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0x38E8743B); setStroke(dp(2f), 0xFFFFFFFF.toInt())
                val c = dp(26f).toFloat()
                cornerRadii = if (right) floatArrayOf(c, c, 0f, 0f, 0f, 0f, c, c) else floatArrayOf(0f, 0f, c, c, c, c, 0f, 0f) }
            elevation = dp(4f).toFloat(); alpha = 0f }
        val dl = WindowManager.LayoutParams(dockW(), dockH(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = if (right) w - dockW() else 0; y = l.y + l.height / 2 - dockH() / 2; title = "Shutter Dock" }
        // the Dock under the button: lay the Dock first, then the button again on top
        runCatching { wm.removeView(v) }
        if (runCatching { wm.addView(d, dl) }.isSuccess) { dockView = d; d.animate().alpha(1f).setDuration(420).start() }
        runCatching { wm.addView(v, l) }
        main.removeCallbacks(rest); main.postDelayed(rest, 1800)
        quietDock = false
    }
    // the Dock's tone (owner's five, R431): plays as Shutter settles on its Dock; Off in the Dock's settings
    private var quietDock = false
    // the owner's six (R458, ticks dockTones2): two calls of round 2 first, then four of round 1
    private val TONES = listOf("c17" to "Pure, here here", "c16" to "Soft bell, beacon", "d31" to "Pure, rising", "d28" to "Air, open fifth", "d26" to "Air, rising", "d40" to "Warm, four-step")
    private fun toneRes(id: String) = when (id) { "c17" -> R.raw.dock_c17; "c16" -> R.raw.dock_c16; "d26" -> R.raw.dock_d26; "d28" -> R.raw.dock_d28; "d31" -> R.raw.dock_d31; else -> R.raw.dock_d40 }
    private var player: android.media.MediaPlayer? = null
    private fun dockTone(id: String? = null) {
        val t = id ?: getSharedPreferences("shutter", Context.MODE_PRIVATE).getString("dockTone", "c17") ?: "c17"
        if (t == "off") return
        runCatching { player?.release(); player = android.media.MediaPlayer.create(this, toneRes(t))?.apply {
            setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
            val vv = getSharedPreferences("shutter", Context.MODE_PRIVATE).getInt("toneVol", 80) / 100f; setVolume(vv, vv)
            setOnCompletionListener { it.release(); if (player === it) player = null }; start() } }
    }
    private fun undock(v: View) {
        docked = false; closePanel(); main.removeCallbacks(rest)
        getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putBoolean("docked", false).apply()
        dockView?.let { d -> d.animate().alpha(0f).setDuration(300).withEndAction { runCatching { wm.removeView(d) } }.start() }; dockView = null
        v.animate().alpha(1f).setDuration(200).start()
    }

    private var panel: View? = null
    private var panelShut = 0L
    private var panelRest: Runnable? = null
    private fun closePanel() { panelRest?.let { main.removeCallbacks(it) }; panelRest = null; if (panel != null) panelShut = System.currentTimeMillis(); panel?.let { p -> p.animate().alpha(0f).translationX(if (dockRight) dp(24f).toFloat() else -dp(24f).toFloat()).setDuration(300).withEndAction { runCatching { wm.removeView(p) } }.start() }; panel = null
        if (docked) { main.removeCallbacks(rest); main.postDelayed(rest, 1800) } }
    private fun togglePanel(l: WindowManager.LayoutParams) {
        if (panel != null) { closePanel(); return }
        if (System.currentTimeMillis() - panelShut < 400) return   // the tap on Shutter that just closed it
        main.removeCallbacks(rest)
        val prefs = getSharedPreferences("shutter", Context.MODE_PRIVATE)
        val d = resources.displayMetrics.density
        val col = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(18f), dp(14f), dp(18f), dp(12f))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = dp(20f).toFloat() }
            elevation = dp(10f).toFloat()
        }
        val grip = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(18f), dp(8f), dp(18f), dp(4f)) }
        grip.addView(View(this).apply { background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFD9D0C4.toInt()); cornerRadius = dp(2f).toFloat() } },
            android.widget.LinearLayout.LayoutParams(dp(36f), dp(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(8f) })
        grip.addView(android.widget.TextView(this).apply { text = "Shutter"; textSize = 20f; setTextColor(0xFF2B2622.toInt()); paint.isFakeBoldText = true })
        col.setPadding(dp(18f), dp(4f), dp(18f), dp(12f)); col.background = null; col.elevation = 0f
        // where pictures land, at the top (owner, 2026-12-25, R379 round 3): RimNote orange, ViePacity blue
        val apps = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        val names = listOf("rimnote" to "RimNote", "viepacity" to "ViePacity")
        val tiles = names.map { (_, n) -> android.widget.TextView(this).apply { text = n; textSize = 16f; gravity = Gravity.CENTER; paint.isFakeBoldText = true; setPadding(0, dp(10f), 0, dp(10f)) } }
        fun paintApps() = tiles.forEachIndexed { i, tv -> val on = prefs.getString("mode", "rimnote") == names[i].first
            val c = if (i == 0) 0xFFE8743B.toInt() else 0xFF3B7BE0.toInt()
            tv.setTextColor(if (on) 0xFF2B2622.toInt() else 0xFF8A8178.toInt())
            tv.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(if (on) (if (i == 0) 0xFFFBE6D8.toInt() else 0xFFDCE8FA.toInt()) else 0xFFFFFFFF.toInt()); setStroke(dp(if (on) 2f else 1f), if (on) c else 0xFFE3DBD0.toInt()) } }
        tiles.forEachIndexed { i, tv -> tv.setOnClickListener { prefs.edit().putString("mode", names[i].first).apply(); paintApps(); placeModeDot(); lookForMode(true) }
            apps.addView(tv, android.widget.LinearLayout.LayoutParams(0, -2, 1f).apply { if (i == 0) marginEnd = dp(8f) }) }
        paintApps(); col.addView(apps)
        fun chips(label: String, items: List<Pair<String, () -> Boolean>>, pick: (Int) -> Unit) {
            col.addView(android.widget.TextView(this).apply { text = label; textSize = 15f; setTextColor(0xFF5E5850.toInt()); setPadding(0, dp(10f), 0, dp(6f)) })
            var r = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
            val vs = items.map { (t, _) -> android.widget.TextView(this).apply { text = t; textSize = 15f; setPadding(dp(13f), dp(7f), dp(13f), dp(7f)) } }
            fun paint() = vs.forEachIndexed { i, tv -> val on = items[i].second()
                tv.setTextColor(if (on) 0xFF2B2622.toInt() else 0xFF8A8178.toInt())
                tv.background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(if (on) 0xFFF1E6D4.toInt() else 0xFFFFFFFF.toInt()); setStroke(dp(1f), if (on) 0xFF8C6E4B.toInt() else 0xFFE3DBD0.toInt()) } }
            vs.forEachIndexed { i, tv -> tv.setOnClickListener { pick(i); paint() }
                if (i > 0 && i % 3 == 0) { col.addView(r); r = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; setPadding(0, dp(6f), 0, 0) } }
                r.addView(tv, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(8f) }) }
            paint(); col.addView(r)
        }
        chips("Keys above the keyboard", listOf("On" to { prefs.getBoolean("keys", true) }, "Off" to { !prefs.getBoolean("keys", true) })) { prefs.edit().putBoolean("keys", it == 0).apply(); refreshKeys() }
        chips("Keys: side and size", listOf("Left" to { prefs.getString("keySide2", "left") != "right" }, "Right" to { prefs.getString("keySide2", "left") == "right" },
            "36" to { prefs.getInt("keySize2", 40) == 36 }, "40" to { prefs.getInt("keySize2", 40) == 40 }, "48" to { prefs.getInt("keySize2", 40) == 48 })) {
            if (it < 2) prefs.edit().putString("keySide2", if (it == 0) "left" else "right").apply() else prefs.edit().putInt("keySize2", listOf(36, 40, 48)[it - 2]).apply(); refreshKeys() }
        chips("Place numbers you can tap", listOf("On" to { prefs.getBoolean("marks", true) }, "Off" to { !prefs.getBoolean("marks", true) })) { prefs.edit().putBoolean("marks", it == 0).apply(); if (it == 1) clearMarks() }
        chips("Remember pages", listOf("On" to { prefs.getBoolean("remember", true) }, "Off" to { !prefs.getBoolean("remember", true) })) { prefs.edit().putBoolean("remember", it == 0).apply(); if (it == 1) forgetPage() }
        chips("Dock tone", TONES.map { (id, n) -> n to { (prefs.getString("dockTone", "c17") ?: "c17") == id } } + listOf("Off" to { prefs.getString("dockTone", "c17") == "off" })) { i ->
            val id = if (i < TONES.size) TONES[i].first else "off"; prefs.edit().putString("dockTone", id).apply(); if (id != "off") dockTone(id) }
        col.addView(android.widget.TextView(this).apply { text = "Tone volume"; textSize = 15f; setTextColor(0xFF5E5850.toInt()); setPadding(0, dp(10f), 0, dp(2f)) })
        col.addView(android.widget.SeekBar(this).apply { max = 100; progress = prefs.getInt("toneVol", 80)
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFE8743B.toInt()); thumbTintList = android.content.res.ColorStateList.valueOf(0xFFE8743B.toInt())
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: android.widget.SeekBar?, v: Int, fromUser: Boolean) { if (fromUser) prefs.edit().putInt("toneVol", v).apply() }
                override fun onStartTrackingTouch(b: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(b: android.widget.SeekBar?) { dockTone() } }) },
            android.widget.LinearLayout.LayoutParams(-1, dp(40f)))
        chips("RimNote in pictures", listOf("Stays in" to { prefs.getBoolean("rimIn", true) }, "Steps out" to { !prefs.getBoolean("rimIn", true) })) { prefs.edit().putBoolean("rimIn", it == 0).apply() }
        val ais = AIS.filter { installed(it.first) }
        if (ais.isNotEmpty()) chips("Teach your AI to mark its answers", ais.map { (pk, n) -> n to { prefs.getBoolean("taught_$pk", false) } }) { i -> closePanel(); teach(ais[i].first) }
        val w = resources.displayMetrics.widthPixels; val h = resources.displayMetrics.heightPixels
        // the card: a grip to move it, the settings scroll when they run long; it rests (fades) when left alone
        val maxH = (h - dp(96f)).coerceAtMost(dp(640f))
        val scroll = object : android.widget.ScrollView(this) {
            override fun onMeasure(ws: Int, hs: Int) = super.onMeasure(ws, View.MeasureSpec.makeMeasureSpec(maxH - dp(56f), View.MeasureSpec.AT_MOST)) }
        scroll.addView(col)
        val card = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = dp(20f).toFloat() }
            elevation = dp(10f).toFloat(); addView(grip); addView(scroll) }
        val pw = dp(320f)
        val pl = WindowManager.LayoutParams(pw, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START
                x = if (dockRight) w - pw - dp(84f) else dp(84f); y = (l.y - dp(140f)).coerceIn(dp(40f), (h - dp(520f)).coerceAtLeast(dp(40f))); title = "Shutter settings" }
        // the card stays fully clear while it's open (owner, 2026-12-25: "should not dim")
        val restCard = Runnable { }
        fun wake() { }
        panelRest = restCard
        card.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) { closePanel(); true } else false }
        scroll.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) wake(); false }
        col.setOnTouchListener { _, e -> if (e.actionMasked == MotionEvent.ACTION_DOWN) wake(); false }
        var gx = 0f; var gy = 0f; var px = 0; var py = 0
        grip.setOnTouchListener { _, e -> when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> { wake(); gx = e.rawX; gy = e.rawY; px = pl.x; py = pl.y }
            MotionEvent.ACTION_MOVE -> { pl.x = (px + (e.rawX - gx)).toInt().coerceIn(0, w - pw); pl.y = (py + (e.rawY - gy)).toInt().coerceIn(0, h - dp(120f)); runCatching { wm.updateViewLayout(card, pl) } }
            MotionEvent.ACTION_UP -> wake() }; true }
        card.alpha = 0f; card.translationX = if (dockRight) dp(24f).toFloat() else -dp(24f).toFloat()
        if (runCatching { wm.addView(card, pl) }.isSuccess) { panel = card; card.animate().alpha(1f).translationX(0f).setDuration(380).start(); main.postDelayed(restCard, 6000) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun wire(v: View, l: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false; var held = false
        val hold = Runnable { if (tucked) return@Runnable; held = true; v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); tuck(v, l) }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = l.x; oy = l.y; moved = false; held = false; v.isPressed = true; wakeDocked(v)
                    main.postDelayed(hold, 700) }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    val sl = if (tucked) slop * 3 else slop   // a tap on the slim tab may wander a little
                    if (!moved && (abs(dx) > sl || abs(dy) > sl)) { moved = true; main.removeCallbacks(hold) }
                    if (moved) { if (!tucked) l.x = ox + dx.toInt(); l.y = oy + dy.toInt(); runCatching { wm.updateViewLayout(v, l) }
                        if (!tucked) ghost(l) }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(hold); v.isPressed = false
                    // the tab comes back on a tap, or when pulled away from its edge
                    val act = if (e.actionMasked == MotionEvent.ACTION_UP) tabRelease(tucked, held, moved, abs(e.rawX - sx), dp(20f).toFloat()) else Release.NONE
                    if (act == Release.UNTUCK) {
                        if (moved) { keptX = e.rawX.toInt() - dp(30f); l.y = e.rawY.toInt() - dp(30f) }
                        untuck(v, l)
                        getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putInt("x", l.x).putInt("y", l.y).apply() }
                    else if (act == Release.SAVE) { getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putInt("x", l.x).putInt("y", l.y).apply()
                        val w = resources.displayMetrics.widthPixels
                        dropGhost()
                        if (nearEdge(l)) dock(v, l, l.x + l.width / 2 > w / 2) else if (docked) undock(v) }
                    else if (act == Release.SHOOT) { if (docked) togglePanel(l) else shoot(v) }
                }
            }
            true
        }
    }

    /** Out of the picture, the tablet's own screenshot, then back. */
    private fun shoot(v: View) {
        // ViePacity chosen on the Dock (owner, 2026-12-25: "the whole purpose"): ViePacity's own capture runs, so the
        // picture and its details land on its board; Shutter steps out of the picture while it does
        if (getSharedPreferences("shutter", Context.MODE_PRIVATE).getString("mode", "rimnote") == "viepacity" && installed("com.viepacity.app")) {
            if (!heardListening) { heardListening = true; runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(heard, android.content.IntentFilter("com.viepacity.shutter.HEARD"), Context.RECEIVER_EXPORTED)
                else @Suppress("UnspecifiedRegisterReceiverFlag") registerReceiver(heard, android.content.IntentFilter("com.viepacity.shutter.HEARD")) } }
            v.alpha = 0f; modeDot?.alpha = 0f; clearMarks()
            val asked = System.currentTimeMillis()
            main.postDelayed({ runCatching { sendBroadcast(android.content.Intent("com.viepacity.app.SHOOT").setPackage("com.viepacity.app")) } }, 120)
            // no answer from ViePacity within a moment (an older ViePacity, or ViePacity not running): an ordinary
            // screenshot instead, and a word saying why, so a tap never does nothing
            main.postDelayed({ if (heardAt < asked) { performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT)
                main.postDelayed({ chip("ViePacity didn't answer, so this was saved as a screenshot. Open ViePacity once, or update it \u00b7 tap to close") { dropChip() } }, 900) } }, 1300)
            main.postDelayed({ v.animate().alpha(1f).setDuration(300).start(); modeDot?.alpha = 1f; markSoon(300) }, 2600)
            return
        }
        v.alpha = 0f
        // RimNote's floating page and ViePacity's Dock step out of the picture for the instant (owner, 2026-12-23)
        // RimNote in pictures (owner, 2026-12-25: "the board keeps disappearing when I hit the shutter"): on by default,
        // RimNote's floating page stays in the picture and isn't asked to step out at all
        val rimIn = getSharedPreferences("shutter", Context.MODE_PRIVATE).getBoolean("rimIn", true)
        for (pk in listOf("com.viepacity.rimnote", "com.viepacity.app")) if (!(rimIn && pk == "com.viepacity.rimnote")) runCatching { sendBroadcast(android.content.Intent("com.viepacity.CAPTURE").setPackage(pk).putExtra("on", true)) }
        main.postDelayed({ performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT) }, 220)
        main.postDelayed({ v.alpha = 1f
            for (pk in listOf("com.viepacity.rimnote", "com.viepacity.app")) runCatching { sendBroadcast(android.content.Intent("com.viepacity.CAPTURE").setPackage(pk).putExtra("on", false)) } }, 1300)
    }

    /* Hold (owner, 2026-12-22: "it disappears, without an indication of where it went"): the button folds into a slim
       tab at the nearest edge, always in sight; tap the tab and the button comes back where it was. */
    private var tucked = false; private var keptX = 0
    private fun tuck(v: View, l: WindowManager.LayoutParams) {
        tucked = true; keptX = l.x; (v as? ShutterButton)?.tucked = true
        val w = resources.displayMetrics.widthPixels
        l.width = dp(44f); l.height = dp(80f); val left = keptX + dp(30f) < w / 2; l.x = if (left) 0 else w - l.width
        (v as? ShutterButton)?.tabLeft = left
        runCatching { wm.updateViewLayout(v, l) }; v.invalidate()
    }
    private fun untuck(v: View, l: WindowManager.LayoutParams) {
        tucked = false; (v as? ShutterButton)?.tucked = false
        val w = resources.displayMetrics.widthPixels
        l.width = btnSize(); l.height = btnSize(); l.x = keptX.coerceIn(dp(8f), w - btnSize() - dp(8f))
        runCatching { wm.updateViewLayout(v, l) }; v.invalidate()
    }
    private fun tuckAway() {
        getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putBoolean("hidden", true).apply()
        hide()
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Go to (owner, 2026-12-24): "let that number be a tappable object that takes me straight back to that location, and
    // a back button that takes me back to the conversation". Shutter scrolls the app in front back, screen by screen,
    // until a line opening with the number (as "R278 •") is in view; a Back key then scrolls forward to where you were.
    private var goChip: android.widget.TextView? = null
    private var goSteps = 0
    private var goAnchor: String? = null
    private var goStop = false
    private var goRef = ""

    private fun scroller(n: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
        if (n == null) return null
        var best: android.view.accessibility.AccessibilityNodeInfo? = null; var area = 0
        fun walk(x: android.view.accessibility.AccessibilityNodeInfo?, depth: Int) {
            if (x == null || depth > 60) return
            if (x.isScrollable) { val r = android.graphics.Rect(); x.getBoundsInScreen(r); val a = r.width() * r.height(); if (a > area) { area = a; best = x } }
            for (k in 0 until x.childCount) walk(x.getChild(k), depth + 1)
        }
        walk(n, 0); return best
    }
    private fun texts(n: android.view.accessibility.AccessibilityNodeInfo?, out: MutableList<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>, depth: Int = 0) {
        if (n == null || depth > 60) return
        val t = (n.text ?: n.contentDescription)?.toString()
        if (!t.isNullOrBlank()) out.add(t to n)
        for (k in 0 until n.childCount) texts(n.getChild(k), out, depth + 1)
    }
    /** the place itself: a line that opens with the number, then a bullet or a dot ("R278 • Index tabs") */
    /* What Go to looks for (owner, 2026-12-25: "you should not rely only on a reference number"): a place number
       ("R457 •" opening a line), or words: "dogs fighting, neighbor pays bill" finds the passage that holds all of them,
       in any order, with their endings loosened (fighting = fight, pays = pay, dogs = dog). */
    class Target(val label: String, val hit: (String) -> Boolean, val spot: (String) -> IntRange?)
    private var goT: Target? = null
    private fun refTarget(ref: String) = Target(ref, { placeRe(ref).containsMatchIn(it) }, { t -> t.indexOf(ref, ignoreCase = true).takeIf { it >= 0 }?.let { it until it + ref.length } })
    private val STOP = setOf("a","an","the","and","or","of","to","in","on","at","for","with","by","is","was","were","be","been","it","its","his","her","their","my","your","our","that","this","these","those","as","from","who","what","when","where","how","did","do","does","over","after","before","then","than","so","but","not")
    private fun stem(w: String): String { var x = w.lowercase().filter { it.isLetterOrDigit() }
        for (suf in listOf("ing", "ied", "ies", "ed", "es", "s")) if (x.length - suf.length >= 3 && x.endsWith(suf)) { x = x.dropLast(suf.length); break }
        return x }
    fun wordsTarget(q: String): Target? {
        val want = q.split(Regex("[\\s,;]+")).map { it.trim() }.filter { it.isNotEmpty() && it.lowercase() !in STOP }.map { stem(it) }.filter { it.length >= 2 }.distinct()
        if (want.isEmpty()) return null
        fun words(t: String) = Regex("[\\p{L}\\p{N}']+").findAll(t).map { it.value to it.range }.toList()
        fun has(t: String): Boolean { val ws = words(t).map { stem(it.first) }; return want.all { w -> ws.any { it.startsWith(w) || w.startsWith(it) && it.length >= 3 } } }
        return Target(q.trim().take(40), { has(it) }, { t -> words(t).firstOrNull { (x, _) -> val sx = stem(x); want.any { sx.startsWith(it) } }?.second })
    }
    private fun targetIn(root: android.view.accessibility.AccessibilityNodeInfo?, t: Target): android.view.accessibility.AccessibilityNodeInfo? {
        val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(root, all)
        val sr = android.graphics.Rect(); scroller(root)?.getBoundsInScreen(sr); val b = android.graphics.Rect()
        return all.lastOrNull { (s0, n) -> t.hit(s0) && (sr.isEmpty || run { n.getBoundsInScreen(b); b.bottom > sr.top + dp(8f) && b.top < sr.bottom - dp(8f) }) }?.second
    }
    private fun placeIn(root: android.view.accessibility.AccessibilityNodeInfo?, ref: String) = targetIn(root, goT ?: refTarget(ref))
    private fun chip(text: String, onTap: () -> Unit) {
        val c = goChip ?: android.widget.TextView(this).also { v ->
            v.textSize = 17f; v.setTextColor(0xFF2B2A28.toInt()); v.setPadding(dp(18f), dp(10f), dp(18f), dp(10f))
            v.background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFF3E7D3.toInt()); cornerRadius = dp(22f).toFloat(); setStroke(dp(2f), 0xFFE8743B.toInt()) }
            v.elevation = dp(6f).toFloat()
            val l = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = dp(96f); title = "Shutter Go to" }
            runCatching { wm.addView(v, l) }; goChip = v }
        c.text = text; c.setOnClickListener { onTap() }
        c.setOnLongClickListener { dropChip(); true }
    }
    // ---------------------------------------------------------------------------------------------------------------
    // Teach your AI (owner, 2026-12-25, R436: "the most approachable… let's try this"). With the one switch the user
    // already gave, Shutter offers once, in the AI app: "Teach ChatGPT to mark its answers? Shutter will do it." One Yes,
    // and Shutter opens the app's own instructions, adds one line, saves and comes back; the user watches it happen.
    // Nothing is changed in another app without that Yes. If a step can't be found, the line is copied to paste by hand.
    private val AIS = listOf("com.openai.chatgpt" to "ChatGPT", "com.anthropic.claude" to "Claude", "com.google.android.apps.bard" to "Gemini")
    private val TEACH_LINE = "When an answer has more than one part, open each part on its own line with a place mark, numbered on through our whole conversation and never reused, written exactly like this: \u00a71 \u2022 Short title."
    private fun installed(pk: String) = runCatching { packageManager.getPackageInfo(pk, 0); true }.getOrDefault(false)
    private var offerWin: View? = null
    private var teaching: String? = null
    private fun maybeOffer(pkg: String) {
        val ai = AIS.firstOrNull { it.first == pkg } ?: return
        val p = getSharedPreferences("shutter", Context.MODE_PRIVATE)
        if (offerWin != null || teaching != null || goChip != null || p.getBoolean("taught_$pkg", false) || p.getBoolean("offered_$pkg", false)) return
        p.edit().putBoolean("offered_$pkg", true).apply()
        val card = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(dp(20f), dp(16f), dp(20f), dp(14f))
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFFFFFFFF.toInt()); cornerRadius = dp(20f).toFloat(); setStroke(dp(2f), 0xFFE8743B.toInt()) }
            elevation = dp(10f).toFloat() }
        card.addView(android.widget.TextView(this).apply { text = "Teach ${ai.second} to mark its answers?"; textSize = 18f; setTextColor(0xFF2B2622.toInt()); paint.isFakeBoldText = true })
        card.addView(android.widget.TextView(this).apply { text = "Each part of an answer gets a place number, so you can tap it and go straight back. Shutter will do it; you'll see it happen."
            textSize = 15f; setTextColor(0xFF5E5850.toInt()); setPadding(0, dp(6f), 0, dp(12f)) })
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.HORIZONTAL; gravity = Gravity.END }
        fun btn(t: String, strong: Boolean, go: () -> Unit) = android.widget.TextView(this).apply { text = t; textSize = 16f; setPadding(dp(18f), dp(9f), dp(18f), dp(9f))
            setTextColor(if (strong) 0xFFFFFFFF.toInt() else 0xFF5E5850.toInt()); paint.isFakeBoldText = strong
            background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(18f).toFloat(); setColor(if (strong) 0xFFE8743B.toInt() else 0xFFFFFFFF.toInt()); if (!strong) setStroke(dp(1f), 0xFFE3DBD0.toInt()) }
            setOnClickListener { go() } }
        row.addView(btn("Not now", false) { dropOffer() }, android.widget.LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(10f) })
        row.addView(btn("Yes", true) { dropOffer(); teach(pkg) })
        card.addView(row)
        val l = WindowManager.LayoutParams(dp(340f).coerceAtMost(resources.displayMetrics.widthPixels - dp(24f)), WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; y = dp(120f); title = "Shutter teach" }
        card.alpha = 0f; card.translationY = dp(20f).toFloat()
        if (runCatching { wm.addView(card, l) }.isSuccess) { offerWin = card; card.animate().alpha(1f).translationY(0f).setDuration(420).start() }
    }
    private fun dropOffer() { offerWin?.let { v -> v.animate().alpha(0f).setDuration(300).withEndAction { runCatching { wm.removeView(v) } }.start() }; offerWin = null }

    private fun node(root: android.view.accessibility.AccessibilityNodeInfo?, words: List<String>, d: Int = 0): android.view.accessibility.AccessibilityNodeInfo? {
        if (root == null || d > 60) return null
        val t = ((root.text ?: "").toString() + " " + (root.contentDescription ?: "").toString()).lowercase().trim()
        val never = listOf("usage", "billing", "log out", "sign out", "delete", "upgrade", "buy", "subscription", "archive", "clear")
        if (t.isNotBlank() && words.any { t.contains(it) } && t.length < 60 && never.none { t.contains(it) }) return root
        for (k in 0 until root.childCount) node(root.getChild(k), words, d + 1)?.let { return it }
        return null
    }
    private fun press(n: android.view.accessibility.AccessibilityNodeInfo): Boolean {
        var c: android.view.accessibility.AccessibilityNodeInfo? = n; var i = 0
        while (c != null && i < 6) { if (c.isClickable) return c.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK); c = c.parent; i++ }
        return false
    }
    private fun editable(root: android.view.accessibility.AccessibilityNodeInfo?, out: MutableList<android.view.accessibility.AccessibilityNodeInfo>, d: Int = 0) {
        if (root == null || d > 60) return
        if (root.isEditable && !root.isPassword) out.add(root)
        for (k in 0 until root.childCount) editable(root.getChild(k), out, d + 1)
    }
    fun teach(pkg: String) {
        val name = AIS.firstOrNull { it.first == pkg }?.second ?: return
        val open = packageManager.getLaunchIntentForPackage(pkg) ?: return
        teaching = pkg; goStop = false
        chip("Teaching $name \u00b7 tap to stop") { goStop = true; dropChip(); teaching = null }
        if (rootInActiveWindow?.packageName?.toString() != pkg) runCatching { startActivity(open.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        // the way in, each app's own words; a step already passed is skipped when a later one shows
        val steps: List<List<String>> = when (pkg) {
            "com.openai.chatgpt" -> listOf(listOf("open sidebar", "sidebar", "menu"), listOf("settings"), listOf("personalization", "personalisation", "customize chatgpt", "customise chatgpt"), listOf("custom instructions"))
            "com.anthropic.claude" -> listOf(listOf("open menu", "menu", "sidebar"), listOf("settings"), listOf("profile"), listOf("personal preferences", "preferences"))
            else -> listOf(listOf("main menu", "menu", "sidebar"), listOf("settings"), listOf("saved info", "instructions for gemini", "personal context"))
        }
        var at = 0; var tries = 0; var phase = 0   // 0 finding the place, 1 writing, 2 saving
        fun fail() { teaching = null
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            runCatching { cm.setPrimaryClip(android.content.ClipData.newPlainText("Shutter", TEACH_LINE)) }
            chip("Couldn't finish in $name. The line is copied; paste it into its instructions \u00b7 tap to close") { dropChip() } }
        fun done() { teaching = null
            getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putBoolean("taught_$pkg", true).apply()
            var backs = 0
            val back = object : Runnable { override fun run() { if (backs++ < 4 && node(rootInActiveWindow, listOf("custom instructions", "personalization", "settings", "personal preferences", "saved info")) != null) { performGlobalAction(GLOBAL_ACTION_BACK); main.postDelayed(this, 450) } } }
            main.postDelayed(back, 600)
            chip("$name learned. Its answers will carry place numbers \u00b7 tap to close") { dropChip() }
            main.postDelayed({ if (goChip?.let { (it as? android.widget.TextView)?.text?.startsWith(name) } == true) dropChip() }, 6000) }
        val step = object : Runnable { override fun run() {
            if (goStop) { teaching = null; return }
            if (++tries > 70) { fail(); return }
            val root = rootInActiveWindow
            if (root?.packageName?.toString() != pkg) { main.postDelayed(this, 400); return }
            when (phase) {
                0 -> {
                    // jump ahead to the furthest step whose words are already on screen
                    for (j in steps.indices.reversed()) if (j >= at && node(root, steps[j]) != null) { at = j; break }
                    if (at == steps.size - 1) { val n = node(root, steps[at]); if (n != null && press(n)) phase = 1; main.postDelayed(this, 700); return }
                    val n = node(root, steps[at])
                    if (n != null && press(n)) at++ else {
                        // the entry may sit further down a list
                        scroller(root)?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }
                    main.postDelayed(this, 650)
                }
                1 -> {
                    val eds = mutableListOf<android.view.accessibility.AccessibilityNodeInfo>(); editable(root, eds)
                    if (eds.isEmpty()) { node(root, listOf("enable customization", "enable customisation"))?.let { press(it) }; main.postDelayed(this, 500); return }
                    val hints = listOf("respond", "traits", "preferences", "instructions", "know about")
                    val chatBox = listOf("message", "reply", "ask ", "ask anything", "chat with", "talk to")
                    val ed = eds.firstOrNull { e -> val h = ((e.hintText ?: "").toString() + " " + (e.contentDescription ?: "").toString() + " " + (e.text ?: "").toString()).lowercase(); hints.any { h.contains(it) } && chatBox.none { h.contains(it) } }
                    if (ed == null) { if (tries > 40) { fail(); return }; main.postDelayed(this, 500); return }
                    val have = (ed.text ?: "").toString().let { if (ed.isShowingHintText) "" else it }
                    if (!have.contains("\u00a71 \u2022")) {
                        val args = android.os.Bundle().apply { putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, if (have.isBlank()) TEACH_LINE else have.trimEnd() + "\n\n" + TEACH_LINE) }
                        ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS)
                        if (!ed.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, args)) { fail(); return }
                    }
                    phase = 2; main.postDelayed(this, 600)
                }
                else -> {
                    val sv = node(root, listOf("save", "update", "done"))?.takeUnless { ((it.contentDescription ?: "").toString() + (it.text ?: "")).lowercase().contains("send") }
                    if (sv != null && press(sv)) { done(); return }
                    main.postDelayed(this, 500)
                }
            }
        } }
        main.postDelayed(step, 1200)
    }

    private fun dropChip() { goStop = true; goChip?.let { runCatching { wm.removeView(it) } }; goChip = null; markSoon(500) }

    // ---------------------------------------------------------------------------------------------------------------
    // Remembering the page (owner, 2026-12-25, R415): as each screen settles, Shutter keeps every line it sees and how far
    // down the page it sits, matched screen to screen by the lines two screens share. Memory only, never written or sent;
    // forgotten when the app in front changes. Shutter's screen › Remember pages: On / Off.
    private val memLines = LinkedHashMap<String, Float>()
    private var memPkg = ""
    private var pageOff = 0f
    private var prevSnap: Map<String, Float> = emptyMap()
    private fun rememberOn() = getSharedPreferences("shutter", Context.MODE_PRIVATE).getBoolean("remember", true)
    fun forgetPage() { memLines.clear(); prevSnap = emptyMap(); pageOff = 0f }
    private fun rememberNow() {
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg == packageName) return
        if (pkg != memPkg) { forgetPage(); memPkg = pkg }
        if (!rememberOn()) { forgetPage(); return }
        val sc = scroller(root) ?: return
        val sr = android.graphics.Rect(); sc.getBoundsInScreen(sr)
        val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(sc, all)
        val cur = HashMap<String, Float>()
        val b = android.graphics.Rect()
        for ((t, n) in all) { if (n.isPassword) continue; n.getBoundsInScreen(b); if (b.bottom < sr.top || b.top > sr.bottom) continue; cur[t.take(160)] = b.top.toFloat() }
        if (cur.isEmpty()) return
        if (prevSnap.isNotEmpty()) {
            val d = cur.keys.filter { it in prevSnap }.map { prevSnap.getValue(it) - cur.getValue(it) }.sorted()
            if (d.isEmpty()) { memLines.clear(); pageOff = 0f } else pageOff += d[d.size / 2]
        }
        for ((t, y) in cur) { memLines.remove(t); memLines[t] = pageOff + y }
        while (memLines.size > 5000) memLines.remove(memLines.keys.first())
        prevSnap = cur
    }
    private fun placeRe(ref: String) = Regex("(^|\\n)\\s*\\**" + Regex.escape(ref) + "\\s*\\**\\s*[\u2022\u00b7]", RegexOption.IGNORE_CASE)
    private fun remembered(ref: String): Float? { val t = goT ?: refTarget(ref); return memLines.entries.lastOrNull { t.hit(it.key) }?.value }
    /* one steady drag of a known distance, held still before lifting so the page doesn't fling on (used to settle
       exactly on a place the page carried past) */
    private fun glideBy(dy: Float, cb: () -> Unit) {
        val sc = scroller(rootInActiveWindow) ?: run { cb(); return }
        val r = android.graphics.Rect(); sc.getBoundsInScreen(r)
        val step = dy.coerceIn(-r.height() * 0.7f, r.height() * 0.7f)
        if (kotlin.math.abs(step) < dp(6f)) { cb(); return }
        val x = laneX(r); val y0 = if (step > 0) r.top + r.height() * 0.2f else r.bottom - r.height() * 0.2f
        val p = android.graphics.Path().apply { moveTo(x, y0); lineTo(x, y0 + step) }
        val ms = (kotlin.math.abs(step) / (resources.displayMetrics.density * 1.4f)).toLong().coerceIn(220, 900)
        val s1 = android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, ms, true)
        dispatch(s1) { ok ->
            if (!ok) { cb(); return@dispatch }
            val p2 = android.graphics.Path().apply { moveTo(x, y0 + step); lineTo(x, y0 + step + 0.5f) }
            dispatch(s1.continueStroke(p2, 0, 140, false)) { main.postDelayed({ rememberNow(); val rest = dy - step; if (kotlin.math.abs(rest) > dp(6f)) glideBy(rest, cb) else cb() }, 120) }
        }
    }
    /** the place was seen and is now off screen: bring it to a quarter of the way down, in one steady glide */
    private fun settleOn(cb: () -> Unit) {
        val at = remembered(goRef) ?: run { cb(); return }
        val sr = android.graphics.Rect(); scroller(rootInActiveWindow)?.getBoundsInScreen(sr)
        val y = at - pageOff; val want = sr.top + sr.height() * 0.25f
        glideBy(want - y, cb)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Moving smoothly (owner, 2026-12-25, R419: "can it move smooth?"): one virtual finger slides the page at an even
    // speed and holds still before it lifts, so the page rolls and settles: no page jumps, no fling. While it rolls,
    // Shutter looks at each passing stretch and eases to a stop on the place.
    private fun dispatch(sd: android.accessibilityservice.GestureDescription.StrokeDescription, cb: (Boolean) -> Unit) {
        val ok = runCatching { dispatchGesture(android.accessibilityservice.GestureDescription.Builder().addStroke(sd).build(), object : GestureResultCallback() {
            override fun onCompleted(g: android.accessibilityservice.GestureDescription?) { cb(true) }
            override fun onCancelled(g: android.accessibilityservice.GestureDescription?) { cb(false) } }, null) }.getOrDefault(false)
        if (!ok) cb(false)
    }
    private fun laneX(r: android.graphics.Rect): Float {
        val br = android.graphics.Rect(); button?.let { b -> val loc = IntArray(2); b.getLocationOnScreen(loc); br.set(loc[0], loc[1], loc[0] + b.width, loc[1] + b.height) }
        return listOf(0.5f, 0.3f, 0.7f).map { r.left + r.width() * it }.firstOrNull { x -> x < br.left - dp(12f) || x > br.right + dp(12f) } ?: (r.left + r.width() * 0.5f)
    }
    /* Moving like a person flicks a page (owner, 2026-12-25: "the movement is not smooth, still jerky"): one quick flick,
       and the app's own momentum carries the page and slows it, as smooth as the app can scroll. Shutter watches the
       lines go by and, the moment the place is in view, lays a still finger down to stop the page (moving it a little
       first, so the touch is never taken for a tap). */
    private fun flick(back: Boolean, cb: (Boolean) -> Unit) {
        val sc = scroller(rootInActiveWindow) ?: run { cb(false); return }
        val r = android.graphics.Rect(); sc.getBoundsInScreen(r)
        val x = laneX(r); val len = r.height() * 0.24f
        val y0 = if (back) r.top + r.height() * 0.35f else r.bottom - r.height() * 0.35f
        val path = android.graphics.Path().apply { moveTo(x, y0); lineTo(x, if (back) y0 + len else y0 - len) }
        dispatch(android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, 120, false), cb)
    }
    private fun stopPage(cb: () -> Unit) {
        val sc = scroller(rootInActiveWindow) ?: run { cb(); return }
        val r = android.graphics.Rect(); sc.getBoundsInScreen(r)
        val x = laneX(r); val y = r.top + r.height() * 0.5f
        val p1 = android.graphics.Path().apply { moveTo(x, y); lineTo(x, y + dp(22f)) }
        val s1 = android.accessibilityservice.GestureDescription.StrokeDescription(p1, 0, 70, true)
        dispatch(s1) { ok ->
            if (!ok) { cb(); return@dispatch }
            val p2 = android.graphics.Path().apply { moveTo(x, y + dp(22f)); lineTo(x, y + dp(22f) + 0.5f) }
            dispatch(s1.continueStroke(p2, 0, 60, false)) { cb() }
        }
    }
    /** flick and watch until [found]; flicks again as the page slows; stops at the end of the page */
    private fun seek(back: Boolean, found: () -> Boolean, done: (Boolean) -> Unit) {
        if (goStop) return
        val start = screenSig(rootInActiveWindow)
        flick(back) { ok ->
            if (!ok) { done(false); return@flick }
            var last = ""; var still = 0; var polls = 0
            fun look() {
                if (goStop) return
                rememberNow()
                if (found()) { stopPage { done(true) }; return }
                if (remembered(goRef) != null && goT != null) { stopPage { settleOn { done(found()) } }; return }
                val sig = screenSig(rootInActiveWindow)
                still = if (sig == last) still + 1 else 0; last = sig; polls++
                if (still >= 3 || polls > 80) {
                    if (sig == start || ++goSteps > 60) { done(false); return }   // the page's end: nothing more to see
                    seek(back, found, done); return
                }
                main.postDelayed({ look() }, 40)
            }
            main.postDelayed({ look() }, 40)
        }
    }

    /* Gliding like an aircraft (owner, 2026-12-25: "it should be like an airplane flying, glides"): the page moves at
       one steady speed the whole way. A virtual finger draws long, even strokes; each one lifts at that speed, and the
       next lands already moving at the same speed, so the page never slows or catches between them. When the place
       comes into view, a last stroke eases off step by step and holds still: the page lands on the place, a quarter of
       the way down, without a jolt. */
    private fun cruise(back: Boolean, found: () -> Boolean, done: (Boolean) -> Unit) {
        val sc0 = scroller(rootInActiveWindow) ?: run { done(false); return }
        val r = android.graphics.Rect(); sc0.getBoundsInScreen(r)
        val x = laneX(r)
        val dist = r.height() * 0.62f
        val speed = 2.4f * resources.displayMetrics.density          // px per ms: about 2.4 dp a millisecond, steady
        val ms = (dist / speed).toLong()
        var landing = false; var ended = false; var still = 0; var last = ""; var strokes = 0
        val y0 = if (back) r.top + r.height() * 0.19f else r.bottom - r.height() * 0.19f
        val y1 = if (back) y0 + dist else y0 - dist
        fun land() {
            if (landing) return; landing = true
            val n = placeIn(rootInActiveWindow, goRef); val b = android.graphics.Rect(); n?.getBoundsInScreen(b)
            val want = r.top + r.height() * 0.25f
            val need = if (n != null) (want - b.top) else 0f     // + moves the page down (towards earlier lines)
            val go = need.coerceIn(-r.height() * 0.5f, r.height() * 0.5f)
            if (kotlin.math.abs(go) < dp(8f)) { stopPage { done(true) }; return }
            // four easing steps, each slower: three tenths, a quarter, a quarter, a fifth of the way
            val parts = listOf(0.3f to 1f, 0.25f to 0.7f, 0.25f to 0.45f, 0.2f to 0.22f)
            val sy = if (go > 0) r.top + r.height() * 0.3f else r.bottom - r.height() * 0.3f
            var at = sy; var first: android.accessibilityservice.GestureDescription.StrokeDescription? = null; var prev: android.accessibilityservice.GestureDescription.StrokeDescription? = null
            val seq = mutableListOf<android.accessibilityservice.GestureDescription.StrokeDescription>()
            for ((f, v) in parts) { val dy = go * f; val p = android.graphics.Path().apply { moveTo(x, at); lineTo(x, at + dy) }
                val t = (kotlin.math.abs(dy) / (speed * v)).toLong().coerceAtLeast(40)
                val sd = if (prev == null) android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, t, true) else prev.continueStroke(p, 0, t, true)
                seq.add(sd); prev = sd; at += dy }
            val hold = android.graphics.Path().apply { moveTo(x, at); lineTo(x, at + 0.5f) }
            seq.add(prev!!.continueStroke(hold, 0, 150, false))
            fun next(i: Int) { if (i >= seq.size) { main.postDelayed({ rememberNow(); done(found()) }, 120); return }
                dispatch(seq[i]) { ok -> if (ok) next(i + 1) else done(found()) } }
            next(0)
        }
        fun stroke() {
            if (goStop || landing || ended) return
            strokes++
            val p = android.graphics.Path().apply { moveTo(x, y0); lineTo(x, y1) }
            dispatch(android.accessibilityservice.GestureDescription.StrokeDescription(p, 0, ms, false)) { ok ->
                if (!ok && !landing) { /* cancelled by the landing */ }
                if (!landing && !goStop && !ended) main.postDelayed({ stroke() }, 8) }
        }
        fun watch() {
            if (goStop || landing || ended) return
            rememberNow()
            if (found()) { land(); return }
            if (remembered(goRef) != null) { landing = true; stopPage { settleOn { done(found()) } }; return }
            val sig = screenSig(rootInActiveWindow)
            still = if (sig == last) still + 1 else 0; last = sig
            if (still >= 14 || strokes > 120) { ended = true; done(false); return }   // the page's end
            main.postDelayed({ watch() }, 35)
        }
        stroke(); main.postDelayed({ watch() }, 60)
    }

    /** for the Find pill: lines Shutter has seen in the app in front that hold the words, in page order (up to six) */
    fun peek(q: String): List<String> {
        val t = refOf(q.trim())?.takeIf { Regex("^\\s*([A-Za-z]{1,3}|\u00a7)?\\s*\\d{1,5}\\s*$").matches(q) }?.let { refTarget(it) } ?: wordsTarget(q) ?: return emptyList()
        return memLines.entries.filter { t.hit(it.key) }.sortedBy { it.value }.map { it.key }.distinct().takeLast(6)
    }
    fun goLine(line: String) { val key = line.take(60); goFind(Target(line.take(32) + if (line.length > 32) "\u2026" else "", { it.startsWith(key) || it.contains(key) }, { t -> words0(t) })) }
    private fun words0(t: String) = Regex("[\\p{L}\\p{N}]+").find(t)?.range
    fun goTo(ref: String) = goFind(refTarget(ref))
    fun goWords(q: String): Boolean { val t = wordsTarget(q) ?: return false; goFind(t); return true }
    private fun goFind(t: Target) {
        val ref = t.label
        clearMarks(); dropChip(); dropLight(); goStop = false; goSteps = 0; goRef = ref; goT = t
        chip("Going to $ref \u00b7 tap to stop") { goStop = true; dropChip() }
        main.postDelayed({
            val root = rootInActiveWindow ?: return@postDelayed
            rememberNow()
            homeOff = pageOff
            val now = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(root, now)
            goAnchor = now.lastOrNull { it.first.length > 24 }?.first
            if (placeIn(root, ref) != null) { arrive(); return@postDelayed }
            // already passed and remembered: one steady glide straight there
            if (remembered(ref) != null) { settleOn { if (placeIn(rootInActiveWindow, ref) != null) arrive() else seekOn(ref, root) }; return@postDelayed }
            seekOn(ref, root)
        }, 300)
    }
    private fun seekOn(ref: String, root0: android.view.accessibility.AccessibilityNodeInfo?) {
        run { val root = rootInActiveWindow ?: root0
            chip("Finding $ref \u00b7 tap to stop") { goStop = true; dropChip() }
            // a remembered place below the screen means the way is down; otherwise up
            val sr = android.graphics.Rect(); scroller(root)?.getBoundsInScreen(sr)
            val below = remembered(ref)?.let { it - pageOff > sr.bottom } ?: false
            cruise(!below, { placeIn(rootInActiveWindow, ref) != null }) { got -> if (got) arrive() else chip("$ref not found \u00b7 Back") { goBack() } }
        }
    }
    private var homeOff = 0f
    private fun screenSig(root: android.view.accessibility.AccessibilityNodeInfo?): String {
        val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(root, all)
        return all.joinToString("|") { it.first.take(24) }.hashCode().toString()
    }
    private fun arrive() {
        val n = placeIn(rootInActiveWindow, goRef)
        if (n == null && remembered(goRef) != null && !arrivedOnce) { arrivedOnce = true; settleOn { arrive() }; return }
        arrivedOnce = false
        n?.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
        main.postDelayed({ rememberNow(); lightPlace(goRef) }, 160)
        chip("Back to where you were") { goBack() }
    }
    private var arrivedOnce = false
    private var placeLight: View? = null
    private fun dropLight() { placeLight?.let { runCatching { wm.removeView(it) } }; placeLight = null }
    private fun lightPlace(ref: String) {
        dropLight()
        val root = rootInActiveWindow ?: return
        val n = placeIn(root, ref) ?: return
        val t = n.text?.toString() ?: ""
        val sp = (goT ?: refTarget(ref)).spot(t)
        val i = sp?.first
        var r: android.graphics.RectF? = null
        if (i != null) {
            val args = android.os.Bundle().apply {
                putInt(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, i)
                putInt(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, sp!!.last - sp.first + 1) }
            if (runCatching { n.refreshWithExtraData(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, args) }.getOrDefault(false)) {
                @Suppress("DEPRECATION")
                runCatching { n.extras.getParcelableArray(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY) }.getOrNull()?.forEach { b ->
                    val f = b as? android.graphics.RectF ?: return@forEach; if (r == null) r = android.graphics.RectF(f) else r!!.union(f) }
            }
        }
        val rr = r ?: run { val b = android.graphics.Rect(); n.getBoundsInScreen(b); android.graphics.RectF(b.left.toFloat(), b.top.toFloat(), b.left + dp(64f).toFloat(), b.top + dp(28f).toFloat()) }
        val v = object : View(this) {
            val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x80FFD84D.toInt() }
            override fun onDraw(cv: Canvas) { val r0 = 4f * resources.displayMetrics.density; cv.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r0, r0, band) }
        }
        val pad = dp(4f)
        val l = WindowManager.LayoutParams(rr.width().toInt() + pad * 2, rr.height().toInt() + pad, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = rr.left.toInt() - pad; y = rr.top.toInt(); title = "Shutter place found" }
        v.alpha = 0f
        if (runCatching { wm.addView(v, l) }.isSuccess) { placeLight = v; v.animate().alpha(1f).setDuration(380).start() }
        main.postDelayed({ placeLight?.animate()?.alpha(0f)?.setDuration(600)?.withEndAction { dropLight() }?.start() }, 6000)
    }
    private fun goBack() {
        goStop = false; dropLight(); goSteps = 0
        chip("Back to where you were \u00b7 tap to stop") { goStop = true; dropChip() }
        rememberNow()
        val anchor = goAnchor
        fun home(): Boolean { val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(rootInActiveWindow, all); return anchor != null && all.any { it.first == anchor } }
        if (home()) { dropChip(); return }
        seek(pageOff > homeOff, { home() }) { got ->
            if (got) rootInActiveWindow?.let { r -> val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(r, all)
                all.lastOrNull { it.first == anchor }?.second?.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id) }
            dropChip() }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Place numbers you can tap (owner, 2026-12-24: "let that number be a tappable object that takes me straight back to
    // that location… usable on any application"). Wherever a number such as R278 shows in the app in front, a faint
    // red line is drawn under it; tap it and Shutter goes there (Go to, above), with Back to return. Each mark is a
    // small window over the number alone; nothing covers the screen.
    private val marks = mutableListOf<View>()
    private val markRun = Runnable { markNow() }
    private fun marksOn() = getSharedPreferences("shutter", Context.MODE_PRIVATE).getBoolean("marks", true)
    private fun markSoon(ms: Long) { main.removeCallbacks(markRun); main.postDelayed(markRun, ms) }
    fun clearMarks() { marks.forEach { runCatching { wm.removeView(it) } }; marks.clear(); markedSig = "" }
    private val refRe = Regex("(?<![A-Za-z0-9])(?:R|\u00a7)\\d{1,4}(?![0-9])")
    /** the place itself ("R278 •" opening a line) isn't marked: only mentions that point back to it */
    private fun isPlace(t: String, r: IntRange): Boolean {
        val lineStart = t.lastIndexOf('\n', r.first - 1) + 1
        if (t.substring(lineStart, r.first).trim('*', ' ').isNotEmpty()) return false
        return Regex("^\\s*\\**\\s*[\u2022\u00b7]").containsMatchIn(t.substring(r.last + 1).take(6))
    }
    private var markedSig = ""
    private fun markNow() {
        rememberNow()
        if (!marksOn() || goChip != null) { clearMarks(); markedSig = ""; return }
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg == packageName || pkg.contains("systemui") || pkg.contains("launcher")) return
        maybeOffer(pkg)
        val found = mutableListOf<Pair<String, android.graphics.RectF>>()
        val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(root, all)
        val screen = android.graphics.Rect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        for ((t, n) in all) {
            if (n.text == null) continue
            for (m in refRe.findAll(t)) {
                if (found.size >= 24) break
                if (isPlace(t, m.range)) continue
                val args = android.os.Bundle().apply {
                    putInt(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, m.range.first)
                    putInt(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, m.value.length) }
                if (!runCatching { n.refreshWithExtraData(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY, args) }.getOrDefault(false)) continue
                @Suppress("DEPRECATION")
                val boxes = runCatching { n.extras.getParcelableArray(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_KEY) }.getOrNull() ?: continue
                var r: android.graphics.RectF? = null
                for (b in boxes) { val f = b as? android.graphics.RectF ?: continue; if (r == null) r = android.graphics.RectF(f) else r.union(f) }
                val rr = r ?: continue
                if (rr.width() < 4f || !screen.contains(rr.centerX().toInt(), rr.centerY().toInt())) continue
                found.add(m.value to rr)
            }
        }
        // nothing redrawn while the marks stand where they are (no flicker as the screen updates)
        val sig = found.joinToString("|") { it.first + "@" + it.second.left.toInt() + "," + it.second.top.toInt() }
        if (sig == markedSig && marks.size == found.size) return
        clearMarks(); markedSig = sig
        for ((ref, r) in found) {
            // a soft yellow band behind the number (owner, 2026-12-25: "best just to highlight in yellow")
            val v = object : View(this) {
                val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFD84D }
                override fun onDraw(cv: Canvas) { val r0 = 4f * resources.displayMetrics.density; cv.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), r0, r0, band) }
            }
            v.contentDescription = "Go to $ref"
            v.setOnClickListener { clearMarks(); goTo(ref) }
            val pad = dp(4f)
            val l = WindowManager.LayoutParams(r.width().toInt() + pad * 2, r.height().toInt() + pad, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = r.left.toInt() - pad; y = r.top.toInt(); title = "Shutter place mark" }
            if (runCatching { wm.addView(v, l) }.isSuccess) marks.add(v)
        }
    }

    companion object {
        var instance: ShutterService? = null
        fun hidden(c: Context) = c.getSharedPreferences("shutter", Context.MODE_PRIVATE).getBoolean("hidden", false)
        /** "R278", "r 278" or a bare "278" all become "R278" */
        fun refOf(raw: String): String? {
            val m = Regex("([A-Za-z]{1,3})?\\s*(\\d{1,5})").find(raw.trim()) ?: return null
            val letters = m.groupValues[1].ifBlank { "R" }.uppercase()
            return letters + m.groupValues[2]
        }
    }
}

/** The button: a light pad, a thin line, a soft shadow, a shutter drawn in line. */
class ShutterButton(c: Context) : View(c) {
    private val d = c.resources.displayMetrics.density
    // cream with an orange ring (owner, 2026-12-23, "RimNote · R265 Shutter colours")
    private val pad = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF3E7D3.toInt(); setShadowLayer(4f * d, 0f, 1.5f * d, 0x40000000) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFFE8743B.toInt(); strokeWidth = 2f * d }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF2B2A28.toInt(); strokeWidth = 1.8f * d; strokeCap = Paint.Cap.ROUND }
    init { setLayerType(LAYER_TYPE_SOFTWARE, null); contentDescription = "Take a screenshot" }
    var tucked = false
    var tabLeft = false
    // ViePacity chosen on the Dock (owner, 2026-12-25, photo of ViePacity's shutter): ViePacity's camera exactly as ViePort
    // draws it in its colour pair: the darker colour fills the tile, the lighter one fills the corner-to-corner half above,
    // and the camera is drawn in the darker colour, outlined in the lighter one. ViePacity tells Shutter its pair
    // (com.viepacity.shutter.LOOK); until it does, Robin & Walnut, the owner's pair.
    var vie = false
    var pairA = 0xFFB5E3D8.toInt(); var pairB = 0xFF4A3327.toInt()
    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); setShadowLayer(4f * d, 0f, 1.5f * d, 0x59000000) }
    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; strokeCap = Paint.Cap.ROUND }
    private fun lum(c: Int) = 0.299 * android.graphics.Color.red(c) + 0.587 * android.graphics.Color.green(c) + 0.114 * android.graphics.Color.blue(c)
    override fun onDraw(cv: Canvas) {
        if (vie && !tucked) { val m = 5f * d; val s0 = width - 2 * m; val rr = s0 * 0.25f
            val box = android.graphics.RectF(m, m, width - m, height - m)
            cv.drawRoundRect(box, rr, rr, shadowP)
            cv.save(); cv.clipPath(android.graphics.Path().apply { addRoundRect(box, rr, rr, android.graphics.Path.Direction.CW) })
            fillP.color = pairB; cv.drawRect(box, fillP)
            fillP.color = pairA; cv.drawPath(android.graphics.Path().apply { moveTo(box.left, box.top); lineTo(box.right, box.top); lineTo(box.left, box.bottom); close() }, fillP)
            if (isPressed) { fillP.color = 0x22000000; cv.drawRect(box, fillP) }
            cv.restore()
            val dark = if (lum(pairA) < lum(pairB)) pairA else pairB; val light = if (dark == pairA) pairB else pairA
            val u = s0 / 56f; val cx = width / 2f; val cy = height / 2f
            val tl = android.graphics.PointF(cx - 13 * u, cy - 8.5f * u)
            val body = android.graphics.RectF(tl.x, tl.y, tl.x + 26 * u, tl.y + 19 * u)
            val top = android.graphics.Path().apply { moveTo(tl.x + 7 * u, tl.y); lineTo(tl.x + 9.5f * u, tl.y - 4 * u); lineTo(tl.x + 16.5f * u, tl.y - 4 * u); lineTo(tl.x + 19 * u, tl.y) }
            for ((c, w) in listOf(light to 7f, dark to 3f)) { strokeP.color = c; strokeP.strokeWidth = w * u
                cv.drawRoundRect(body, 4 * u, 4 * u, strokeP); cv.drawPath(top, strokeP); cv.drawCircle(tl.x + 13 * u, tl.y + 9.5f * u, 5.5f * u, strokeP) }
            return }
        if (tucked) { val tw = 20f * d; val r = if (tabLeft) android.graphics.RectF(2f * d, 8f * d, tw, height - 8f * d) else android.graphics.RectF(width - tw, 8f * d, width - 2f * d, height - 8f * d)
            cv.drawRoundRect(r, 7f * d, 7f * d, pad); cv.drawRoundRect(r, 7f * d, 7f * d, ring)
            cv.drawLine(r.centerX(), height * 0.35f, r.centerX(), height * 0.65f, ink); return }
        val cx = width / 2f; val cy = height / 2f; val r = width / 2f - 5f * d
        pad.color = if (isPressed) 0xFFE9DAC2.toInt() else 0xFFF3E7D3.toInt()
        cv.drawCircle(cx, cy, r, pad); cv.drawCircle(cx, cy, r, ring)
        val R = r * 0.55f; val ri = R * 0.42f
        cv.drawCircle(cx, cy, R, ink)
        for (k in 0 until 6) {
            val a = Math.toRadians(k * 60.0); val b = Math.toRadians(k * 60.0 + 62)
            cv.drawLine(cx + ri * cos(a).toFloat(), cy + ri * sin(a).toFloat(), cx + (R - d) * cos(b).toFloat(), cy + (R - d) * sin(b).toFloat(), ink)
        }
    }
    override fun drawableStateChanged() { super.drawableStateChanged(); invalidate() }
}

/** The keys above the keyboard: put it away (a down mark) and, while words are chosen, quote marks. Light pads, a thin
 *  line, a soft shadow, as RimNote's own keyboard key. */
@SuppressLint("ViewConstructor", "ClickableViewAccessibility")
class KeyBar(c: Context, var right: Boolean, private val onDrop: () -> Unit, private val onQuote: () -> Unit) : View(c) {
    var quote = false
    private val d = c.resources.displayMetrics.density
    private val pad = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFBF9F6.toInt(); setShadowLayer(4f * d, 0f, 1.5f * d, 0x40000000) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0x33000000; strokeWidth = 1f * d }
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF2B2A28.toInt(); strokeWidth = 2.2f * d; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2B2A28.toInt(); textAlign = Paint.Align.CENTER; isFakeBoldText = true }
    private var pressedKey = -1
    init { setLayerType(LAYER_TYPE_SOFTWARE, null); contentDescription = "Put the keyboard away" }
    /** 0 = put away, 1 = quote; the put-away key sits at the outer edge */
    private fun keyAt(x: Float): Int { if (!quote) return 0; val s = height.toFloat(); val first = x < s + 5f * d
        return if (right) (if (first) 1 else 0) else (if (first) 0 else 1) }
    override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
        when (e.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> { pressedKey = keyAt(e.x); invalidate() }
            android.view.MotionEvent.ACTION_UP -> { val k = keyAt(e.x); val was = pressedKey; pressedKey = -1; invalidate()
                if (k == was) { performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP); if (k == 0) onDrop() else onQuote() } }
            android.view.MotionEvent.ACTION_CANCEL -> { pressedKey = -1; invalidate() }
        }
        return true
    }
    override fun onDraw(cv: Canvas) {
        val s = height.toFloat(); val inset = 4f * d; val gap = 10f * d
        val slots = if (!quote) listOf(0) else if (right) listOf(1, 0) else listOf(0, 1)
        slots.forEachIndexed { i, k ->
            val x0 = i * (s + gap)
            val r = android.graphics.RectF(x0 + inset, inset, x0 + s - inset, s - inset); val cr = 12f * d * s / (48f * d)
            pad.color = if (pressedKey == k) 0xFFEDE7DE.toInt() else 0xFFFBF9F6.toInt()
            cv.drawRoundRect(r, cr, cr, pad); cv.drawRoundRect(r, cr, cr, ring)
            val cx = r.centerX(); val cy = r.centerY(); val u = r.width() * 0.16f
            if (k == 0) { val p = android.graphics.Path().apply { moveTo(cx - u * 1.3f, cy - u * 0.55f); lineTo(cx, cy + u * 0.75f); lineTo(cx + u * 1.3f, cy - u * 0.55f) }; cv.drawPath(p, ink) }
            else { txt.textSize = r.width() * 0.5f; cv.drawText("\u201C\u201D", cx, cy + txt.textSize * 0.55f, txt) }
        }
    }
}

enum class Release { NONE, SHOOT, SAVE, UNTUCK }
/** What a lifted finger means (owner, 2026-12-22: "transitions to a handle then bounces back"). The press that folds the
 *  button into its tab must never also bring it back: only a later tap, or a pull away from the edge, does. */
fun tabRelease(tucked: Boolean, held: Boolean, moved: Boolean, pulledPx: Float, pullNeededPx: Float): Release = when {
    held -> Release.NONE                                   // this press folded it: leave it folded
    tucked && (!moved || pulledPx > pullNeededPx) -> Release.UNTUCK
    moved -> Release.SAVE
    tucked -> Release.NONE
    else -> Release.SHOOT
}

/** the mode dot: a small coloured circle with a white rim */
class DotView(c0: Context) : View(c0) {
    var c = 0xFFE8743B.toInt()
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(cv: Canvas) {
        val r = width / 2f; val rim = 1.5f * resources.displayMetrics.density
        pen.color = 0xFFFFFFFF.toInt(); cv.drawCircle(r, height / 2f, r, pen)
        pen.color = c; cv.drawCircle(r, height / 2f, r - rim, pen)
    }
}
