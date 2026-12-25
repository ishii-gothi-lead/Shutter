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
        val v = keys ?: KeyBar(this, right, { performGlobalAction(GLOBAL_ACTION_BACK) }, { quoteChosen() }).also { keys = it }
        val sig = "${l.x},${l.y},$w,$size,$chosen,$right"
        if (v.quote != chosen || v.right != right) { v.quote = chosen; v.right = right; v.invalidate() }
        if (v.parent == null) runCatching { wm.addView(v, l) }.onSuccess { placed = sig }
        else if (sig != placed) runCatching { wm.updateViewLayout(v, l) }.onSuccess { placed = sig }
        keysLp = l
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
        val size = dp(60f)
        val l = WindowManager.LayoutParams(size, size, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = p.getInt("x", resources.displayMetrics.widthPixels - size - dp(16f))
            y = p.getInt("y", resources.displayMetrics.heightPixels / 2)
            title = "Shutter"
        }
        val v = ShutterButton(this)
        wire(v, l)
        runCatching { wm.addView(v, l) }.onSuccess { button = v; lp = l }
    }

    fun hide() { button?.let { runCatching { wm.removeView(it) } }; button = null }

    @SuppressLint("ClickableViewAccessibility")
    private fun wire(v: View, l: WindowManager.LayoutParams) {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false; var held = false
        val hold = Runnable { if (tucked) return@Runnable; held = true; v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); tuck(v, l) }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; ox = l.x; oy = l.y; moved = false; held = false; v.isPressed = true
                    main.postDelayed(hold, 700) }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    val sl = if (tucked) slop * 3 else slop   // a tap on the slim tab may wander a little
                    if (!moved && (abs(dx) > sl || abs(dy) > sl)) { moved = true; main.removeCallbacks(hold) }
                    if (moved) { if (!tucked) l.x = ox + dx.toInt(); l.y = oy + dy.toInt(); runCatching { wm.updateViewLayout(v, l) } }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(hold); v.isPressed = false
                    // the tab comes back on a tap, or when pulled away from its edge
                    val act = if (e.actionMasked == MotionEvent.ACTION_UP) tabRelease(tucked, held, moved, abs(e.rawX - sx), dp(20f).toFloat()) else Release.NONE
                    if (act == Release.UNTUCK) {
                        if (moved) { keptX = e.rawX.toInt() - dp(30f); l.y = e.rawY.toInt() - dp(30f) }
                        untuck(v, l)
                        getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putInt("x", l.x).putInt("y", l.y).apply() }
                    else if (act == Release.SAVE) getSharedPreferences("shutter", Context.MODE_PRIVATE).edit().putInt("x", l.x).putInt("y", l.y).apply()
                    else if (act == Release.SHOOT) shoot(v)
                }
            }
            true
        }
    }

    /** Out of the picture, the tablet's own screenshot, then back. */
    private fun shoot(v: View) {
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
        l.width = dp(60f); l.height = dp(60f); l.x = keptX.coerceIn(dp(8f), w - dp(68f))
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
    private fun placeIn(root: android.view.accessibility.AccessibilityNodeInfo?, ref: String): android.view.accessibility.AccessibilityNodeInfo? {
        val re = Regex("(^|\\n)\\s*\\**" + Regex.escape(ref) + "\\s*[\u2022\u00b7\\-\u2013\u2014:]", RegexOption.IGNORE_CASE)
        val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(root, all)
        return all.lastOrNull { re.containsMatchIn(it.first) }?.second
    }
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
    private fun placeRe(ref: String) = Regex("(^|\\n)\\s*\\**" + Regex.escape(ref) + "\\s*[\u2022\u00b7\\-\u2013\u2014:]", RegexOption.IGNORE_CASE)
    private fun remembered(ref: String): Float? { val re = placeRe(ref); return memLines.entries.lastOrNull { re.containsMatchIn(it.key) }?.value }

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
    /** one stroke from y0 to y1 in [n] continued stretches; after each, [check] may stop it; then a still hold, and lift */
    private fun stroke(x: Float, y0: Float, y1: Float, n: Int, speed: Float, check: () -> Boolean, end: (stopped: Boolean, ok: Boolean) -> Unit) {
        val seg = (y1 - y0) / n
        val dur = (kotlin.math.abs(seg) / speed).toLong().coerceAtLeast(16L)
        var prev: android.accessibilityservice.GestureDescription.StrokeDescription? = null
        var y = y0; var i = 0
        fun next() {
            val ya = y; val yb = y + seg
            val path = android.graphics.Path().apply { moveTo(x, ya); lineTo(x, yb) }
            val sd = prev?.continueStroke(path, 0, dur, true) ?: android.accessibilityservice.GestureDescription.StrokeDescription(path, 0, dur, true)
            prev = sd; y = yb; i++
            dispatch(sd) { ok ->
                if (!ok) { end(false, false); return@dispatch }
                val stop = goStop || check()
                if (stop || i >= n) {
                    val hold = android.graphics.Path().apply { moveTo(x, yb); lineTo(x, yb + 0.5f) }
                    dispatch(sd.continueStroke(hold, 0, 40, false)) { end(stop, true) }
                } else next()
            }
        }
        next()
    }
    /** a glide of a known distance: positive = the page moves down (back up the page), negative = on down the page */
    private fun glideBy(dist: Float, done: (Boolean) -> Unit) {
        val sc = scroller(rootInActiveWindow) ?: run { done(false); return }
        val r = android.graphics.Rect(); sc.getBoundsInScreen(r)
        val x = laneX(r); val h = r.height() * 0.76f
        val speed = r.height() * 3.2f / 1000f
        var left = dist
        fun go() {
            if (goStop || kotlin.math.abs(left) < dp(6f)) { done(true); return }
            val len = left.coerceIn(-h, h)
            val y0 = if (len > 0) r.top + r.height() * 0.12f else r.bottom - r.height() * 0.12f
            stroke(x, y0, y0 + len, 3, speed, { rememberNow(); false }) { _, ok -> if (!ok) { done(false); return@stroke }; left -= len; go() }
        }
        go()
    }

    fun goTo(ref: String) {
        clearMarks(); dropChip(); dropLight(); goStop = false; goSteps = 0; goRef = ref
        main.postDelayed({
            val root = rootInActiveWindow ?: return@postDelayed
            rememberNow()
            homeOff = pageOff
            val now = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(root, now)
            goAnchor = now.lastOrNull { it.first.length > 24 }?.first
            if (placeIn(root, ref) != null) { arrive(); return@postDelayed }
            chip("Finding $ref \u00b7 tap to stop") { goStop = true; dropChip() }
            val known = remembered(ref)
            val sc = scroller(root)
            if (known != null && sc != null) {
                val r = android.graphics.Rect(); sc.getBoundsInScreen(r)
                val want = r.top + r.height() * 0.28f
                glideBy(want - (known - pageOff)) { if (placeIn(rootInActiveWindow, ref) != null) arrive() else rollUp() }
            } else rollUp()
        }, 300)
    }
    private var homeOff = 0f
    private var stillCount = 0
    private fun screenSig(root: android.view.accessibility.AccessibilityNodeInfo?): String {
        val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(root, all)
        return all.joinToString("|") { it.first.take(24) }.hashCode().toString()
    }
    /** not yet seen: roll up the page smoothly, looking as it goes */
    private fun rollUp() {
        if (goStop) return
        val sc = scroller(rootInActiveWindow) ?: run { chip("$goRef not found \u00b7 Back") { goBack() }; return }
        val r = android.graphics.Rect(); sc.getBoundsInScreen(r)
        val x = laneX(r); val speed = r.height() * 2.4f / 1000f
        val before = screenSig(rootInActiveWindow)
        stroke(x, r.top + r.height() * 0.1f, r.top + r.height() * 0.9f, 5, speed, { rememberNow(); placeIn(rootInActiveWindow, goRef) != null }) { stopped, ok ->
            if (stopped && !goStop) { arrive(); return@stroke }
            if (goStop) return@stroke
            val after = screenSig(rootInActiveWindow)
            stillCount = if (!ok || after == before) stillCount + 1 else 0
            if (stillCount >= 2 || ++goSteps > 400) { chip("$goRef not found \u00b7 Back") { goBack() }; return@stroke }
            rollUp()
        }
    }
    private fun arrive() {
        placeIn(rootInActiveWindow, goRef)?.performAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN.id)
        main.postDelayed({ rememberNow(); lightPlace(goRef) }, 160)
        chip("Back to where you were") { goBack() }
    }
    private var placeLight: View? = null
    private fun dropLight() { placeLight?.let { runCatching { wm.removeView(it) } }; placeLight = null }
    private fun lightPlace(ref: String) {
        dropLight()
        val root = rootInActiveWindow ?: return
        val n = placeIn(root, ref) ?: return
        val t = n.text?.toString() ?: ""
        val i = t.indexOf(ref).takeIf { it >= 0 }
        var r: android.graphics.RectF? = null
        if (i != null) {
            val args = android.os.Bundle().apply {
                putInt(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_START_INDEX, i)
                putInt(android.view.accessibility.AccessibilityNodeInfo.EXTRA_DATA_TEXT_CHARACTER_LOCATION_ARG_LENGTH, ref.length) }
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
        goStop = false; dropLight(); stillCount = 0
        chip("Back to where you were \u00b7 tap to stop") { goStop = true; dropChip() }
        rememberNow()
        val anchor = goAnchor
        fun home(): Boolean { val all = mutableListOf<Pair<String, android.view.accessibility.AccessibilityNodeInfo>>(); texts(rootInActiveWindow, all); return anchor != null && all.any { it.first == anchor } }
        // one glide of the distance travelled, then a short roll on if the spot isn't in view yet
        glideBy(pageOff - homeOff) { _ ->
            if (home() || goStop) { dropChip(); return@glideBy }
            var tries = 0
            fun on() { glideBy(-(scroller(rootInActiveWindow)?.let { val r = android.graphics.Rect(); it.getBoundsInScreen(r); r.height() * 0.5f } ?: 300f)) { if (home() || ++tries > 8 || goStop) dropChip() else on() } }
            on()
        }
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
    private val refRe = Regex("(?<![A-Za-z0-9])R\\d{1,4}(?![0-9])")
    /** the place itself ("R278 •" opening a line) isn't marked: only mentions that point back to it */
    private fun isPlace(t: String, r: IntRange): Boolean {
        val lineStart = t.lastIndexOf('\n', r.first - 1) + 1
        if (t.substring(lineStart, r.first).trim('*', ' ').isNotEmpty()) return false
        return Regex("^\\s*\\**\\s*[\u2022\u00b7:\\-\u2013\u2014]").containsMatchIn(t.substring(r.last + 1).take(6))
    }
    private var markedSig = ""
    private fun markNow() {
        rememberNow()
        if (!marksOn() || goChip != null) { clearMarks(); markedSig = ""; return }
        val root = rootInActiveWindow ?: return
        val pkg = root.packageName?.toString() ?: return
        if (pkg == packageName || pkg.contains("systemui") || pkg.contains("launcher")) return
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
    override fun onDraw(cv: Canvas) {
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
