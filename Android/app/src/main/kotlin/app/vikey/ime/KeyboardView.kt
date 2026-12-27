package app.vikey.ime

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import app.vikey.R
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** What a key does. */
sealed class KeyKind {
    data class Char(val c: String) : KeyKind()     // inserts this (letters stored lowercase; a longer string types every character)
    object Shift : KeyKind(); object Backspace : KeyKind(); object Space : KeyKind(); object Return : KeyKind()
    object Globe : KeyKind(); object Language : KeyKind(); object Emoji : KeyKind()
    data class Layer(val l: KeyboardView.Layer) : KeyKind()
}

/** One cell of the suggestion strip: a word for the one being typed, or a next word after a space. */
data class Suggestion(val text: String, val quoted: Boolean = false, val highlighted: Boolean = false, val kind: Kind = Kind.WORD) {
    enum class Kind { WORD, NEXT }
}

/**
 * The iOS 26.5 system keyboard, measured on iOS (iPhone 17 Pro 402 pt, Pro Max 440 pt) and copied in dp: key 43 tall
 * (45 on Pro Max-size phones), rows 54 apart (56), 6 gaps, the side margin and the gaps fixed, the function keys
 * growing with the width, a 44 strip on top with the VI/EN element in its corner. One canvas, handling its own
 * touches, so fast typing between keys never gets lost. Port of iOS/Keyboard/KeyboardView.swift.
 */
class KeyboardView(ctx: Context) : View(ctx) {
    enum class Layer { LETTERS, NUMBERS, SYMBOLS, NUMPAD }   // NUMPAD: number, phone and decimal fields
    enum class Shift { OFF, ON, LOCKED }
    /** The text field's kind, like iOS's UIKeyboardType: email and web fields get @ and . keys, number fields a pad. */
    enum class Field { DEFAULT, EMAIL, URL, NUMBER_PAD, PHONE_PAD, DECIMAL_PAD, NUMBERS_PUNCTUATION }

    interface Listener {
        fun keyboardDidTap(kind: KeyKind)
        fun keyboardInsertAlternate(text: String)
        fun keyboardBackspaceRepeat(count: Int)
        fun keyboardMoveCursor(by: Int)
        fun keyboardCursorModeEnded()
        fun keyboardPickSuggestion(index: Int)
        fun keyboardGlobeHold()
        fun keyboardSelectLanguage(language: Int)
    }

    var listener: Listener? = null
    var layer: Layer = Layer.LETTERS
        set(v) { if (field != v) { field = v; rebuild() } }
    var shift: Shift = Shift.OFF
        set(v) { if (field != v) { field = v; invalidate() } }
    var dark = false
        set(v) { if (field != v) { field = v; mark.dark = v; nudge.dark = v; mark.keyFill = keyColor; invalidate() } }
    var showsGlobe = false
        set(v) { if (field != v) { field = v; rebuild() } }
    var fieldType = Field.DEFAULT
        set(v) { if (field != v) { field = v; rebuild() } }
    /** The decimal pad's separator. */
    var decimalSeparator = "."
    /** The number pad keeps a Return key (a column on the right) when the field has an action: Android apps don't add
     *  a Done bar above the pad the way iOS apps do. */
    var numpadReturn = false
        set(v) { if (field != v) { field = v; if (layer == Layer.NUMPAD) rebuild() } }
    /** Emoji search: Return is a green checkmark ("done searching"), like the system keyboard (Tony). */
    var returnIsDone = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var languageTitle = "Tiếng Việt"
        set(v) { if (field != v) { field = v; invalidate() } }
    var languageShort = "VI"
        set(v) { if (field != v) { field = v; mark.setLanguage(v == "VI", animatesLanguage); invalidate() } }
    /** Off while the keyboard comes up (the saved language is set, not switched to), on once it's shown. */
    var animatesLanguage = false
    var returnTitle: String? = null      // null: the return arrow
        set(v) { if (field != v) { field = v; invalidate() } }
    var returnIsBlue = false
        set(v) { if (field != v) { field = v; invalidate() } }
    var haptics = false
    var diagnostics: String? = null
        set(v) { field = v; invalidate() }
    var suggestions: List<Suggestion> = emptyList()
        set(v) {
            if (field == v) return
            field = v
            // words coming in: the nudge goes at once (its fold isn't drawn under them), and a finger on it no longer acts
            if (v.isNotEmpty() && nudge.visible) { nudge.hideNow(); if (barTarget < -1) cancelBar() }
            invalidate()
        }
    /** The letters typed so far in the current word and the mode, for the fat-finger model. */
    var wordContext: (() -> Pair<String, Boolean>?)? = null   // null: no fat-finger guessing (password fields)
    /** A word under way: the chances of the next letter (a…z, then the word ending here), from the sentence
     *  (SuggestLM.nextLetters / nextKeys), and whether they are Vietnamese. Touches then go by TapModel. */
    var letterOdds: (() -> Pair<DoubleArray, Boolean>?)? = null
    /** Whether the word so far is finished and no word goes on with this letter (a touch just above the space bar
     *  then types space). */
    var wordEnds: ((String) -> Boolean)? = null
    /** Where the last typed key was touched (dp); taken (set to null) by the controller. */
    var lastTapPoint: Pair<Float, Float>? = null
    var keyRects = KeyRects(ByteArray(0), FloatArray(0)); private set
    val feedback = KeyHaptics(ctx)
    /** A nudge's button (true) or its ✕ (false). */
    var onNudge: ((Nudges.Kind, Boolean) -> Unit)? = null
    /** Called when the view's width changes so VikeyIME can update the IME window height dynamically. */
    var onDesiredHeightChanged: (() -> Unit)? = null

    companion object {
        /** The strip is shown when suggestions or auto-correct are on; without it the keys start right away. */
        var barOn = false
        const val BAR_H = 44f
        const val PILL_H = 38f
        const val LANG_TOP_W = 50f
        /** The corner element's opening plays at most once every 10 minutes (Tony). */
        var markIntroEvery = 600.0
        var tapModelOn = true   // tests: off measures the engine's pick alone
        /** Emoji search: the search field and a row of results take the top instead of the strip (dp). */
        var searchTop: Float? = null
        /** The phone's width in portrait (dp): Pro Max-size phones (428 dp and up) get taller keys, as on iOS. */
        var portraitWidth = 400f
        val tallKeys get() = portraitWidth >= 428
        fun diagH(compact: Boolean) = IosLayout.diagH(compact, Diag.on)
        /** Keyboard height in dp, adapting to the live keyboard width (phone, Pro Max, foldable, tablet, split-screen, landscape). */
        fun keyboardHeight(compact: Boolean, widthDp: Float = portraitWidth): Float =
            IosLayout.metrics(widthDp, compact, barOn, Diag.on, searchTop).totalHeight
        /** The height with the strip on, whatever the setting: the emoji keyboard's grid needs that room. */
        fun keyboardHeightWithStrip(compact: Boolean, widthDp: Float = portraitWidth): Float =
            IosLayout.metrics(widthDp, compact, barOn = true, diagOn = Diag.on, searchTop = searchTop).totalHeight

        val alternateTable: Map<String, List<String>> = mapOf(
            "a" to listOf("a", "ă", "â", "á", "à", "ả", "ã", "ạ"), "e" to listOf("e", "ê", "é", "è", "ẻ", "ẽ", "ẹ"),
            "o" to listOf("o", "ô", "ơ", "ó", "ò", "ỏ", "õ", "ọ"), "u" to listOf("u", "ư", "ú", "ù", "ủ", "ũ", "ụ"),
            "i" to listOf("i", "í", "ì", "ỉ", "ĩ", "ị"), "y" to listOf("y", "ý", "ỳ", "ỷ", "ỹ", "ỵ"), "d" to listOf("d", "đ"),
            "." to listOf(".", "…"), "-" to listOf("-", "–", "—", "•"), "'" to listOf("'", "’", "‘", "`"), "\"" to listOf("\"", "“", "”", "„", "«", "»"),
            "!" to listOf("!", "¡"), "?" to listOf("?", "¿"), "$" to listOf("$", "₫", "€", "£", "¥", "₩", "¢"), "0" to listOf("0", "°"), "&" to listOf("&", "§"),
            "/" to listOf("/", "\\"), "%" to listOf("%", "‰"),
        )
    }

    private class Key(val kind: KeyKind) { val frame = RectF(); var pressed = false }
    private var keys: List<Key> = emptyList()
    private val letterKeys = HashMap<Char, Key>()
    private val d get() = resources.displayMetrics.density
    private val compact get() = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && resources.configuration.smallestScreenWidthDp < 600
    private var currentMetrics: IosLayout.DeviceMetrics = IosLayout.metrics(402f, false, false)
    private var currentAltCellW = 34f
    /** Top-left VI/EN pill is disabled in custom build (long-press Space switches VI/EN). */
    private val langTop get() = false
    val mark = LangMark(this, resources.displayMetrics.density)
    val nudge = NudgeView(this, ctx, resources.displayMetrics.density)

    // touches
    private var pointerId = -1                 // the touch that owns the current key
    private var touchKey: Key? = null
    private var touchStartX = 0f; private var touchStartY = 0f
    private var slideFromLayer = false
    private val handler = Handler(Looper.getMainLooper())
    private var hold: Runnable? = null
    private var repeatCount = 0
    private var cursorMode = false
    private var cursorAnchor = 0f
    private var lastHaptic = 0L
    private var lastLetterUpMs = 0L
    // popup + alternates + spacebar language switcher
    private var popupKey: Key? = null
    private var alternatesFor: Key? = null
    private var alternates: List<String> = emptyList()
    private var alternateIndex = 0
    private val alternatesRect = RectF()
    private var langPickerOpen = false
    private var langPickerMoved = false
    private var langPickerIndex = 0
    private val langPickerRect = RectF()
    private val langOptions = listOf("Tiếng Việt" to 1, "English" to 0)

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tmp = RectF()
    private val path = Path()
    private val icons = HashMap<Int, Drawable>()
    /** iOS .semibold (600); Roboto has it from Android 9, medium before. */
    private val semibold: Typeface = if (android.os.Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false) else Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private var lastX = 0f

    init { mark.keyFill = keyColor; rebuild() }

    private fun icon(id: Int): Drawable = icons.getOrPut(id) { ContextCompat.getDrawable(context, id)!!.mutate() }

    // MARK: layout

    private fun rowKinds(): List<List<KeyKind>> {
        fun chars(s: String) = s.map { KeyKind.Char(it.toString()) as KeyKind }
        // The same row in every text field, email and web addresses too (D77, Tony 2026-12-17: the @ . rows dropped
        // the emoji key, and in address bars a tap meant for the space bar typed a dot); @ . / are on the 123 page.
        val bottom = ArrayList<KeyKind>()
        bottom.add(if (layer == Layer.LETTERS) KeyKind.Layer(Layer.NUMBERS) else KeyKind.Layer(Layer.LETTERS))
        // Email field swaps Emoji for @ 1-for-1 so Space stays full-width; Globe & VI/EN removed.
        if (layer == Layer.LETTERS && fieldType == Field.EMAIL) bottom.add(KeyKind.Char("@"))
        else bottom.add(KeyKind.Emoji)
        bottom.add(KeyKind.Space)
        bottom.add(KeyKind.Return)
        return when (layer) {
            Layer.NUMPAD -> {
                val left: KeyKind? = when (fieldType) { Field.DECIMAL_PAD -> KeyKind.Char(decimalSeparator); Field.PHONE_PAD -> KeyKind.Char("+"); else -> null }
                listOf(chars("123") + (if (numpadReturn) listOf(KeyKind.Return) else emptyList()), chars("456"), chars("789"), listOfNotNull(left) + listOf(KeyKind.Char("0"), KeyKind.Backspace))
            }
            Layer.LETTERS -> listOf(chars("qwertyuiop"), chars("asdfghjkl"), listOf(KeyKind.Shift) + chars("zxcvbnm") + listOf(KeyKind.Backspace), bottom)
            Layer.NUMBERS -> listOf(chars("1234567890"), chars("-/:;()$&@\""), listOf<KeyKind>(KeyKind.Layer(Layer.SYMBOLS)) + chars(".,?!'") + listOf(KeyKind.Backspace), bottom)
            Layer.SYMBOLS -> listOf(chars("[]{}#%^*+="), chars("_\\|~<>€£¥•"), listOf<KeyKind>(KeyKind.Layer(Layer.NUMBERS)) + chars(".,?!'") + listOf(KeyKind.Backspace), bottom)
        }
    }

    private fun rebuild() {
        keys = rowKinds().flatten().map { Key(it) }
        touchKey = null; popupKey = null; alternatesFor = null
        langPickerOpen = false; langPickerMoved = false
        layoutKeys()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val wDp = if (w > 0) w / d else portraitWidth
        val wantH = (keyboardHeight(compact, wDp) * d).toInt()
        val h = when (MeasureSpec.getMode(heightMeasureSpec)) {
            MeasureSpec.EXACTLY -> MeasureSpec.getSize(heightMeasureSpec)
            MeasureSpec.AT_MOST -> min(wantH, MeasureSpec.getSize(heightMeasureSpec))
            else -> wantH
        }
        setMeasuredDimension(w, h)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        layoutKeys()
        if (w != ow && w > 0) post { onDesiredHeightChanged?.invoke() }
    }
    fun relayout() { layoutKeys(); invalidate() }

    /** Positions in dp via IosLayout, matching iOS 26.5 / 27 across phones, foldables, tablets, landscape & split-screen. */
    private fun layoutKeys() {
        if (width <= 0) return
        val W = width / d
        val H = height / d
        val (m, boxes) = IosLayout.layoutFrames(
            rows = rowKinds(),
            widthDp = W,
            availHeightDp = H,
            compactHeight = compact,
            barOn = barOn,
            diagOn = Diag.on,
            searchTop = searchTop,
            layer = layer,
            numpadReturn = numpadReturn,
        )
        currentMetrics = m
        letterKeys.clear()
        val letters = ArrayList<Byte>(); val rects = ArrayList<Float>()
        for ((i, k) in keys.withIndex()) {
            if (i >= boxes.size) break
            val b = boxes[i]
            k.frame.set(b.x * d, b.y * d, (b.x + b.w) * d, (b.y + b.h) * d)
            val kind = k.kind
            if (layer == Layer.LETTERS && kind is KeyKind.Char && kind.c.length == 1 && kind.c[0].isLetter() && kind.c[0].code < 128) {
                letters.add(kind.c[0].code.toByte())
                rects.addAll(listOf(b.x, b.y, b.w, b.h))
                letterKeys[kind.c[0]] = k
            }
        }
        keyRects = KeyRects(letters.toByteArray(), rects.toFloatArray())
        tapKeys = keys.map { k -> k.kind to RectF(k.frame.left / d, k.frame.top / d, k.frame.right / d, k.frame.bottom / d) }
    }
    private var tapKeys: List<Pair<KeyKind, RectF>> = emptyList()

    val sideInset get() = currentMetrics.side * d
    private val barVisible get() = barOn && searchTop == null && layer != Layer.NUMPAD
    /** The strip: aligned edge-for-edge with Row 1 across every device width (phone, landscape, foldable, tablet). */
    private fun barRect(): RectF {
        val dh = diagH(compact); val side = currentMetrics.side
        val barX = side + (if (langTop) LANG_TOP_W + 8 else 0f)
        val barY = if (langTop) dh + side + PILL_H / 2 - (BAR_H - 4) / 2 else dh + 2
        return RectF(barX * d, barY * d, width - side * d, (barY + BAR_H - 4) * d)
    }

    /** The keyboard is up: the mark plays its opening, at most once every 10 minutes (Tony: opening the keyboard many
     *  times in a row, switching apps, must not replay it). Saved, since Android may end the keyboard's process. */
    fun playMarkIntro() {
        if (!langTop) return
        val p = Settings.prefs(context); val now = System.currentTimeMillis()
        if (now - p.getLong("markIntroLastMs", 0L) < markIntroEvery * 1000) return
        p.edit().putLong("markIntroLastMs", now).apply()
        mark.playIntro()
    }

    /** A nudge on the empty strip, opening as the corner mark does. False when it can't show (words in the strip, no strip). */
    fun showNudge(k: Nudges.Kind): Boolean {
        if (suggestions.isNotEmpty() || !barVisible || width == 0 || !isShown) return false   // isShown: not under the emoji keyboard
        nudge.show(k); invalidate(); return true
    }
    val nudgeShown get() = nudge.visible

    // MARK: drawing

    /** The system keys, measured on iOS 26.5 over the keyboard's glass: light (253,255,255) on (217,221,233), dark
     *  ≈ 16.5% white on (23,24,31); Android has no glass, so the same colours, solid. */
    val background get() = if (dark) Color.rgb(23, 24, 31) else Color.rgb(217, 221, 233)
    private val brand get() = if (dark) Color.rgb(158, 153, 255) else Color.rgb(79, 69, 229)
    private val keyColor get() = if (dark) Color.rgb(61, 62, 68) else Color.rgb(253, 255, 255)
    private val pressedColor get() = if (dark) Color.rgb(97, 98, 103) else Color.rgb(238, 240, 245)
    private val raisedColor get() = if (dark) Color.rgb(107, 107, 107) else Color.WHITE   // popups, the strip's highlighted cell
    private val fg get() = if (dark) Color.WHITE else Color.BLACK
    private val secondary get() = if (dark) Color.argb(153, 255, 255, 255) else Color.argb(153, 60, 60, 67)

    override fun onDraw(c: Canvas) {
        val W = width.toFloat()
        mark.keyFill = keyColor
        if (barVisible) drawBar(c)
        diagnostics?.let { if (searchTop == null) {
            text.color = secondary; text.typeface = Typeface.MONOSPACE; text.textSize = 11 * d
            val lines = it.split("\n")
            for ((i, l) in lines.withIndex()) c.drawText(l, W / 2, (12 + i * 14) * d, text)
        } }
        val r = currentMetrics.radius * d
        for (k in keys) {
            if (k.kind == KeyKind.Language && langTop) {   // the corner element draws it (it dims on touch); the key stays a tap area
                mark.draw(c, k.frame.left, k.frame.top, k.frame.height())
                continue
            }
            var bg = keyColor; var tint = fg
            if (k.kind == KeyKind.Return && returnIsBlue) { bg = Color.rgb(0, 122, 255); tint = Color.WHITE }
            if (k.kind == KeyKind.Return && returnIsDone) { bg = if (dark) Color.rgb(48, 209, 88) else Color.rgb(52, 199, 89); tint = Color.WHITE }
            if (k.kind == KeyKind.Language) tint = brand
            if (cursorMode) bg = if (dark) Color.rgb(82, 82, 82) else Color.rgb(237, 237, 237)
            if (k.pressed) bg = pressedColor
            // the 1 dp shadow under each key (black at 0.10: the keys are light, like iOS 26)
            fill.color = Color.argb(26, 0, 0, 0)
            tmp.set(k.frame); tmp.offset(0f, d); c.drawRoundRect(tmp, r, r, fill)
            fill.color = bg; c.drawRoundRect(k.frame, r, r, fill)
            drawLabel(c, k, tint)
        }
        popupKey?.let { drawPopup(c, it) }
        alternatesFor?.let { drawAlternates(c) }
        if (langPickerOpen) drawLangPicker(c)
    }

    private fun label(kind: KeyKind): Pair<String?, Int?> = when (kind) {
        is KeyKind.Char -> (if (shift != Shift.OFF && layer == Layer.LETTERS && kind.c.length == 1) kind.c.uppercase() else kind.c) to null
        KeyKind.Shift -> null to (if (shift == Shift.LOCKED) R.drawable.ic_capslock else if (shift == Shift.ON) R.drawable.ic_shift_fill else R.drawable.ic_shift)
        KeyKind.Backspace -> null to R.drawable.ic_delete
        KeyKind.Space -> (if (cursorMode) "" else languageTitle) to null
        KeyKind.Return -> if (returnIsDone) null to R.drawable.ic_check else if (returnTitle == null) null to R.drawable.ic_return else returnTitle to null
        KeyKind.Globe -> null to R.drawable.ic_globe
        KeyKind.Emoji -> null to R.drawable.ic_emoji
        KeyKind.Language -> languageShort to null
        is KeyKind.Layer -> (when (kind.l) { Layer.LETTERS -> "ABC"; Layer.NUMBERS, Layer.NUMPAD -> "123"; Layer.SYMBOLS -> "#+=" }) to null
    }

    private fun drawLabel(c: Canvas, k: Key, tint: Int) {
        var (t, ic) = label(k.kind)
        if (cursorMode && k.kind is KeyKind.Char) t = ""   // the system keyboard blanks the keys in cursor mode
        if (ic != null) {
            val dr = icon(ic); dr.setTint(tint)
            val sz = (currentMetrics.iconDp * d * 1.25f).toInt()
            val cx = k.frame.centerX().toInt(); val cy = k.frame.centerY().toInt()
            dr.setBounds(cx - sz / 2, cy - sz / 2, cx + sz / 2, cy + sz / 2); dr.draw(c)
            return
        }
        if (t.isNullOrEmpty()) return
        text.color = tint
        val m = currentMetrics
        when (val kind = k.kind) {
            is KeyKind.Char -> { text.typeface = Typeface.DEFAULT; text.textSize = (if (kind.c.length > 1) m.labelSp else if (layer == Layer.NUMPAD) m.numpadSp else if (layer == Layer.LETTERS) m.letterSp else m.numberSp) * d }
            KeyKind.Space -> { text.typeface = Typeface.DEFAULT; text.textSize = m.spaceSp * d
                val maxW = k.frame.width() - 8 * d; while (text.measureText(t) > maxW && text.textSize > 9 * d) text.textSize -= d }
            KeyKind.Language -> { text.typeface = semibold; text.textSize = m.labelSp * d }
            KeyKind.Return -> { text.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); text.textSize = m.labelSp * d }
            else -> { text.typeface = Typeface.DEFAULT; text.textSize = m.labelSp * d }
        }
        // Optical lift (-1 dp) on lowercase letters like iOS KeyCap; uppercase/digits/function keys sit optically centered
        val opticalLift = if (k.kind is KeyKind.Char && layer == Layer.LETTERS && shift == Shift.OFF && (k.kind as KeyKind.Char).c.length == 1) d else 0f
        val y = k.frame.centerY() - (text.descent() + text.ascent()) / 2 - opticalLift
        c.drawText(t, k.frame.centerX(), y, text)
    }

    private fun drawBar(c: Canvas) {
        val b = barRect()
        if (nudge.visible && suggestions.isEmpty()) { tmp.set(b); tmp.inset(2 * d, 2 * d); nudge.draw(c, tmp); return }
        val w = b.width() / 3
        val items = suggestions
        for (i in 0 until 3) {
            val it = items.getOrNull(i) ?: continue
            tmp.set(b.left + i * w + 2 * d, b.top + 2 * d, b.left + (i + 1) * w - 2 * d, b.bottom - 2 * d)
            if (it.highlighted) { fill.color = raisedColor; c.drawRoundRect(tmp, 8 * d, 8 * d, fill) }
            text.color = fg; text.typeface = Typeface.DEFAULT; text.textSize = currentMetrics.barSp * d
            var s = if (it.quoted) "“${it.text}”" else it.text
            while (text.measureText(s) > tmp.width() - 8 * d && s.length > 3) s = s.substring(0, s.length / 2 - 1) + "…" + s.substring(s.length / 2 + 1)
            c.drawText(s, tmp.centerX(), tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
        fill.color = (fg and 0xFFFFFF) or (0x2E shl 24)   // 0.18, no line next to a highlighted cell, like the system strip
        for (i in 0 until 2) {
            val hidden = items.size < 2 || (items.getOrNull(i)?.highlighted == true) || (items.getOrNull(i + 1)?.highlighted == true)
            if (!hidden) c.drawRect(b.left + (i + 1) * w - 0.5f * d, b.top + b.height() * 0.28f, b.left + (i + 1) * w + 0.5f * d, b.top + b.height() * 0.72f, fill)
        }
    }

    /** The balloon above a pressed letter: the key itself grows upward into a wider bubble. */
    private fun drawPopup(c: Canvas, key: Key) {
        val k = key.frame
        val extra = currentMetrics.popupExtra * d; val bubbleH = currentMetrics.popupH * d
        val bubble = RectF(k.left - extra, k.top - bubbleH + 6 * d, k.right + extra, k.top + 6 * d)
        if (bubble.left < d) bubble.offset(d - bubble.left, 0f)
        if (bubble.right > width - d) bubble.offset(width - d - bubble.right, 0f)
        val label = label(key.kind).first ?: return
        fill.color = raisedColor
        fill.setShadowLayer(3 * d, 0f, d, Color.argb(71, 0, 0, 0))
        if (bubble.top < 0) {
            // no room above (top row, no strip): a widened key that grows to the top edge
            tmp.set(bubble.left, 0f, bubble.right, k.bottom)
            c.drawRoundRect(tmp, 10 * d, 10 * d, fill); fill.clearShadowLayer()
            text.color = fg; text.typeface = Typeface.DEFAULT; text.textSize = (if (compact) 26f else 30f) * d
            c.drawText(label, tmp.centerX(), tmp.top + tmp.height() * 0.35f - (text.descent() + text.ascent()) / 2, text)
            return
        }
        val r = 10 * d; val rk = currentMetrics.radius * d; val neck = k.top + 4 * d
        path.reset()
        path.moveTo(bubble.left + r, bubble.top)
        path.lineTo(bubble.right - r, bubble.top)
        path.quadTo(bubble.right, bubble.top, bubble.right, bubble.top + r)
        path.lineTo(bubble.right, bubble.bottom - 10 * d)
        path.cubicTo(bubble.right, bubble.bottom, k.right, neck, k.right, neck + 8 * d)
        path.lineTo(k.right, k.bottom - rk)
        path.quadTo(k.right, k.bottom, k.right - rk, k.bottom)
        path.lineTo(k.left + rk, k.bottom)
        path.quadTo(k.left, k.bottom, k.left, k.bottom - rk)
        path.lineTo(k.left, neck + 8 * d)
        path.cubicTo(k.left, neck, bubble.left, bubble.bottom, bubble.left, bubble.bottom - 10 * d)
        path.lineTo(bubble.left, bubble.top + r)
        path.quadTo(bubble.left, bubble.top, bubble.left + r, bubble.top)
        path.close()
        c.drawPath(path, fill); fill.clearShadowLayer()
        text.color = fg; text.typeface = Typeface.DEFAULT; text.textSize = 38 * d
        c.drawText(label, bubble.centerX(), bubble.top + (bubble.height() - 8 * d) / 2 + 2 * d - (text.descent() + text.ascent()) / 2, text)
    }

    private fun drawAlternates(c: Canvas) {
        fill.color = raisedColor
        fill.setShadowLayer(4 * d, 0f, d, Color.argb(71, 0, 0, 0))
        c.drawRoundRect(alternatesRect, 10 * d, 10 * d, fill); fill.clearShadowLayer()
        val w = currentAltCellW
        for ((i, s) in alternates.withIndex()) {
            tmp.set(alternatesRect.left + 4 * d + i * w, alternatesRect.top, alternatesRect.left + 4 * d + (i + 1) * w, alternatesRect.bottom)
            if (i == alternateIndex) { fill.color = Color.rgb(0, 122, 255); tmp.inset(d, 5 * d); c.drawRoundRect(tmp, 7 * d, 7 * d, fill); tmp.inset(-d, -5 * d) }
            text.color = if (i == alternateIndex) Color.WHITE else fg; text.typeface = Typeface.DEFAULT; text.textSize = (if (s.length > 2) 16f else min(24f, w / d * 0.72f)) * d
            c.drawText(s, tmp.centerX(), tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    private fun drawLangPicker(c: Canvas) {
        fill.color = raisedColor
        fill.setShadowLayer(5 * d, 0f, 2 * d, Color.argb(80, 0, 0, 0))
        c.drawRoundRect(langPickerRect, 12 * d, 12 * d, fill); fill.clearShadowLayer()
        val pad = 4 * d
        val w = (langPickerRect.width() - 2 * pad) / langOptions.size
        for ((i, opt) in langOptions.withIndex()) {
            tmp.set(langPickerRect.left + pad + i * w, langPickerRect.top + pad, langPickerRect.left + pad + (i + 1) * w, langPickerRect.bottom - pad)
            if (i == langPickerIndex) {
                fill.color = Color.rgb(0, 122, 255)
                c.drawRoundRect(tmp, 8 * d, 8 * d, fill)
            }
            text.color = if (i == langPickerIndex) Color.WHITE else fg
            text.typeface = semibold
            text.textSize = 15 * d
            c.drawText(opt.first, tmp.centerX(), tmp.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    // MARK: touches

    private fun isBottomTightKey(kind: KeyKind): Boolean =
        kind is KeyKind.Layer || kind == KeyKind.Return || (kind is KeyKind.Char && kind.c == "@" && layer == Layer.LETTERS)

    private fun capAt(x: Float, y: Float): Key? {
        // Space gets priority with a generous hitbox so taps near removed VI/EN/Globe/dot zones stay on Space
        keys.firstOrNull { it.kind == KeyKind.Space }?.let { sp ->
            tmp.set(sp.frame); tmp.inset(-4 * d, -4 * d)
            if (tmp.contains(x, y)) return sp
        }
        for (k in keys) {
            if (k.kind == KeyKind.Space) continue
            tmp.set(k.frame)
            when {
                k.kind == KeyKind.Emoji -> tmp.inset(1.5f * d, 1.5f * d)
                isBottomTightKey(k.kind) -> tmp.inset(-0.5f * d, -1.5f * d)
                else -> tmp.inset(-3 * d, -5.5f * d)
            }
            if (tmp.contains(x, y)) return k
        }
        // the strip is not a key: a tap on an empty strip must never type the letter below
        if (barVisible && y < barRect().bottom) return null
        var best: Key? = null; var bestD = Float.MAX_VALUE
        for (k in keys) {
            if (k.kind == KeyKind.Emoji) continue   // never accidentally land on Emoji from a gap
            tmp.set(k.frame)
            if (isBottomTightKey(k.kind)) tmp.inset(-0.5f * d, -1.5f * d) else tmp.inset(-3 * d, -5.5f * d)
            val dx = max(max(tmp.left - x, 0f), x - tmp.right); val dy = max(max(tmp.top - y, 0f), y - tmp.bottom)
            val dist = dx * dx + dy * dy
            val maxR = if (isBottomTightKey(k.kind)) 10 * d else 44 * d
            if (dist < bestD && dist < maxR * maxR) { bestD = dist; best = k }
        }
        return best
    }

    /** The key a touch at (x, y) px types: the key under it (edges and gaps: the nearest); mid-word, the key the sentence
     *  makes likely (TapModel, D65/D66); just above the space bar after a finished word, space; near a letter's border
     *  the letter most likely next (fat-finger). null: no key. */
    private fun keyAt(x: Float, y: Float): Key? {
        val c = capAt(x, y) ?: return null
        val k = c.kind
        if (layer == Layer.LETTERS && tapModelOn && TapModel.competes(k)) letterOdds?.invoke()?.let { (odds, vi) ->
            if (odds.size == 27) {
                val i = TapModel.pick(x / d, y / d, tapKeys, odds, if (vi) TapModel.vietnamese else TapModel.english)
                if (i >= 0) return keys[i]
            }
        }
        // between the bottom letters and the space bar, after a finished word that no word goes on with this letter:
        // space, as on Apple's keyboard (Tony: "thank you" came out "thanknyou")
        if (layer == Layer.LETTERS && k is KeyKind.Char && k.c.length == 1 && y > c.frame.bottom) {
            val sp = keys.firstOrNull { it.kind == KeyKind.Space }
            if (sp != null && y < sp.frame.top && x >= sp.frame.left && x <= sp.frame.right && wordEnds?.invoke(k.c) == true) return sp
        }
        // only on a letter key: a symbol is never swapped for a letter (Tony: . gave n)
        if (k is KeyKind.Char && k.c.length == 1 && k.c[0].isLetter() && layer == Layer.LETTERS && !keyRects.isEmpty) wordContext?.invoke()?.let { (prefix, vi) ->
            Driver.pickLetter(x / d, y / d, prefix.lowercase(), vi, keyRects)?.let { pc -> letterKeys[pc]?.let { return it } }
        }
        return c
    }

    private fun tick() {
        val t = SystemClock.uptimeMillis()
        if (t - lastHaptic <= 40) return
        lastHaptic = t; Diag.haptics++
        feedback.tick(this)
    }
    private fun press(k: Key, late: Boolean = false) {
        k.pressed = true
        if (k.kind == KeyKind.Language && langTop) mark.pressed()
        if (late) { Diag.late++; return }
        if (haptics) tick() else feedback.click()
    }
    private fun release(k: Key) { k.pressed = false }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex; began(e.getPointerId(i), e.getX(i), e.getY(i), e.eventTime)
            }
            MotionEvent.ACTION_MOVE -> { val i = e.findPointerIndex(pointerId); if (i >= 0) moved(e.getX(i), e.getY(i)) }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = e.actionIndex
                if (e.getPointerId(i) == barPointer) barUp(e.getX(i), e.getY(i))
                else if (e.getPointerId(i) == pointerId) touchKey?.let { finish(it) } ?: run { pointerId = -1 }
            }
            MotionEvent.ACTION_CANCEL -> { touchKey?.let { release(it) }; cancelBar(); langPickerOpen = false; langPickerMoved = false; reset() }
        }
        invalidate()
        return true
    }

    private fun began(id: Int, x: Float, y: Float, eventTime: Long) {
        Diag.touches++
        Diag.touchStart = SystemClock.uptimeMillis()
        Diag.delayMs = max(Diag.delayMs, (Diag.touchStart - eventTime).toDouble())
        if (langPickerOpen) {
            val pad = 4 * d
            if (langPickerRect.contains(x, y)) {
                val w = (langPickerRect.width() - 2 * pad) / langOptions.size
                val idx = ((x - langPickerRect.left - pad) / w).toInt().coerceIn(0, langOptions.size - 1)
                langPickerOpen = false; langPickerMoved = false
                listener?.keyboardSelectLanguage(langOptions[idx].second)
                if (haptics) tick()
            } else {
                langPickerOpen = false; langPickerMoved = false
            }
            return
        }
        if (barVisible && barRect().contains(x, y) && touchKey == null) {   // the strip: picks on lift, like a UIButton
            if (nudge.interactive && suggestions.isEmpty()) {
                barTarget = when { nudge.closeRect.contains(x, y) -> -2; nudge.buttonRect.contains(x, y) -> -3; else -> -1 }
                if (barTarget == -3) nudge.press(true)
                if (barTarget != -1) barPointer = id
            } else if (suggestions.isNotEmpty()) { val i = barCell(x); if (i < suggestions.size) { barPointer = id; barTarget = i } }
            return
        }
        // a new touch while another is down: the earlier key is typed now (fast two-thumb typing). First, as it may
        // change the layer (a symbol after a slide off 123 goes back to ABC): the new touch is on those keys
        touchKey?.let { finish(it) }
        val k = keyAt(x, y) ?: return
        val kind = k.kind
        // Anti-mistap debounce: ignore accidental Emoji tap right after fast letter typing
        if (kind == KeyKind.Emoji && (SystemClock.uptimeMillis() - lastLetterUpMs) < 90L) return
        pointerId = id; touchKey = k; touchStartX = x; touchStartY = y; lastX = x; slideFromLayer = false
        press(k, late = SystemClock.uptimeMillis() - eventTime > 50)
        when (kind) {
            is KeyKind.Char -> {
                if (!currentMetrics.wide && layer != Layer.NUMPAD) popupKey = k
                startHold(450) { showAlternates(k) }
            }
            KeyKind.Backspace -> { listener?.keyboardDidTap(KeyKind.Backspace); repeatCount = 0; startHold(450) { startRepeat() } }
            KeyKind.Space -> startHold(400) { showLangPicker(k) }
            KeyKind.Shift -> listener?.keyboardDidTap(KeyKind.Shift)
            KeyKind.Globe -> startHold(500) { listener?.keyboardGlobeHold(); touchKey?.let { release(it) }; reset() }
            is KeyKind.Layer -> {
                // the system keyboard switches on touch-down and lets you slide onto a symbol
                listener?.keyboardDidTap(kind)
                slideFromLayer = true
                capAt(x, y)?.let { nc -> touchKey = nc; nc.pressed = true }
            }
            else -> {}
        }
    }

    private var barPointer = -1; private var barTarget = -1   // a cell, or -2 the nudge's ✕, -3 its button
    private fun barCell(x: Float): Int { val b = barRect(); return ((x - b.left) / (b.width() / 3)).toInt().coerceIn(0, 2) }
    private fun cancelBar() { barPointer = -1; barTarget = -1; nudge.press(false) }
    /** Lift on the strip: pick the cell the finger went down on if it is still over it (sliding off cancels). */
    private fun barUp(x: Float, y: Float) {
        val i = barTarget; cancelBar()
        val b = barRect(); b.inset(0f, -8 * d)
        when {
            // the ✕ or the button, if that nudge is still there to take it: recorded now, the fold is only the look
            i == -2 && nudge.interactive && nudge.closeRect.contains(x, y) -> { onNudge?.invoke(nudge.kind, false); nudge.fold() }
            i == -3 && nudge.interactive && nudge.buttonRect.contains(x, y) -> { onNudge?.invoke(nudge.kind, true); nudge.fold() }
            i >= 0 && b.contains(x, y) && barCell(x) == i && i < suggestions.size -> listener?.keyboardPickSuggestion(i)
        }
    }

    private fun moved(x: Float, y: Float) {
        lastX = x
        val current = touchKey ?: return
        if (langPickerOpen) {
            val pad = 4 * d
            val w = (langPickerRect.width() - 2 * pad) / langOptions.size
            langPickerIndex = ((x - langPickerRect.left - pad) / w).toInt().coerceIn(0, langOptions.size - 1)
            if (hypot(x - touchStartX, y - touchStartY) > 10 * d) langPickerMoved = true
            return
        }
        if (cursorMode) {
            val activeW = max(160f * d, width - 2f * currentMetrics.side * d)
            val step = 9f * activeW / (402f - 2f * 6.67f)   // 9 dp per character at 402 dp, like iOS (9 pt)
            val n = ((x - cursorAnchor) / step).toInt()
            if (n != 0) { listener?.keyboardMoveCursor(n); cursorAnchor += n * step }
            return
        }
        if (alternatesFor != null) { alternateIndex = (((x - alternatesRect.left - 4 * d) / max(1f, currentAltCellW)).toInt()).coerceIn(0, alternates.size - 1); return }
        val k = current.kind
        if (k == KeyKind.Space) {
            val dx = abs(x - touchStartX); val dy = abs(y - touchStartY)
            if (dx > 14 * d && dx > dy) { cancelHold(); enterCursorMode(x) }
            return
        }
        if (k == KeyKind.Backspace || k == KeyKind.Shift) return
        if (!slideFromLayer && hypot(x - touchStartX, y - touchStartY) <= 14 * d) return   // a tap wobbles
        val c = capAt(x, y) ?: return
        if (c === current) return
        tmp.set(c.frame); tmp.inset(2 * d, 2 * d)
        if (!tmp.contains(x, y)) return
        val nk = c.kind
        if (nk == KeyKind.Emoji || nk == KeyKind.Globe || nk == KeyKind.Backspace || nk == KeyKind.Shift) return
        release(current)
        touchKey = c; c.pressed = true
        cancelHold()
        popupKey = if (nk is KeyKind.Char && !currentMetrics.wide && layer != Layer.NUMPAD) c else null
        if (nk is KeyKind.Char) startHold(450) { showAlternates(c) }
    }

    /** The touch that owns a key ended (or a newer touch began): type that key. */
    private fun finish(k: Key) {
        Diag.touchUp = SystemClock.uptimeMillis()
        cancelHold()
        release(k)
        popupKey = null
        val wasSlide = slideFromLayer
        if (langPickerOpen) {
            if (langPickerMoved) {
                langPickerOpen = false; langPickerMoved = false
                listener?.keyboardSelectLanguage(langOptions[langPickerIndex].second)
            }
            reset()
            return
        }
        if (cursorMode) {
            cursorMode = false
            listener?.keyboardCursorModeEnded()
        } else if (alternatesFor != null) {
            alternates.getOrNull(alternateIndex)?.let { listener?.keyboardInsertAlternate(it) }
            alternatesFor = null
        } else when (val kind = k.kind) {
            KeyKind.Backspace, KeyKind.Shift, is KeyKind.Layer -> {}   // handled on touch-down
            else -> {
                if (kind is KeyKind.Char && kind.c.length == 1 && kind.c[0].isLetter()) lastLetterUpMs = SystemClock.uptimeMillis()
                lastTapPoint = touchStartX / d to touchStartY / d
                listener?.keyboardDidTap(kind)
                if (wasSlide && kind is KeyKind.Char) listener?.keyboardDidTap(KeyKind.Layer(Layer.LETTERS))
            }
        }
        reset()
    }

    /** A fresh start when the keyboard appears: no key held (a touch cut off when it last went away must not hold on). */
    fun resetTouches() {
        touchKey?.let { release(it) }
        cancelBar()
        langPickerOpen = false; langPickerMoved = false
        reset()
        invalidate()
    }

    private fun reset() {
        cancelHold()
        pointerId = -1; touchKey = null; slideFromLayer = false
        popupKey = null; alternatesFor = null
        if (cursorMode) { cursorMode = false; listener?.keyboardCursorModeEnded() }
    }

    private fun startHold(ms: Long, f: () -> Unit) { cancelHold(); val r = Runnable { hold = null; f(); invalidate() }; hold = r; handler.postDelayed(r, ms) }
    private fun cancelHold() { hold?.let { handler.removeCallbacks(it) }; hold = null }

    private fun startRepeat() {
        val r = object : Runnable { override fun run() { repeatCount++; listener?.keyboardBackspaceRepeat(repeatCount); handler.postDelayed(this, 90) } }
        hold = r; handler.postDelayed(r, 90)
    }

    private fun enterCursorMode(x: Float) {
        cursorMode = true
        cursorAnchor = x
        popupKey = null
        if (haptics) tick()
    }

    private fun showLangPicker(k: Key) {
        val totalW = min(width - 16 * d, 224 * d)
        val h = 46 * d
        var x = k.frame.centerX() - totalW / 2
        if (x < 8 * d) x = 8 * d
        if (x + totalW > width - 8 * d) x = width - 8 * d - totalW
        val top = max(4 * d, k.frame.top - h - 8 * d)
        langPickerRect.set(x, top, x + totalW, top + h)
        langPickerIndex = if (languageShort == "VI") 0 else 1
        langPickerOpen = true
        langPickerMoved = false
        popupKey = null
        if (haptics) tick()
    }

    private fun showAlternates(k: Key) {
        val kind = k.kind as? KeyKind.Char ?: return
        // the phone pad's + holds * and # (tone dialing), as iOS's phone pad has them
        val list = (if (layer == Layer.NUMPAD && kind.c == "+") listOf("+", "*", "#") else alternateTable[kind.c]) ?: return
        val upper = shift != Shift.OFF && layer == Layer.LETTERS
        popupKey = null
        alternates = list.map { if (upper) it.uppercase() else it }
        alternateIndex = 0
        val w = min(currentMetrics.altCellW * d, (width - 12 * d) / max(1, alternates.size))
        currentAltCellW = w
        val h = 46 * d
        val total = alternates.size * w + 8 * d
        var x = k.frame.left - 4 * d
        if (x + total > width - 2 * d) x = width - 2 * d - total
        x = max(2 * d, x)
        alternatesRect.set(x, max(0f, k.frame.top - h - 6 * d), x + total, max(0f, k.frame.top - h - 6 * d) + h)
        alternatesFor = k
        if (haptics) tick()
    }
}
