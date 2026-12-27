package app.vikey.ime

import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin iOS 26.5 / iOS 27 adaptive keyboard layout engine.
 *
 * Anchored directly to Apple's measured system keyboard geometries:
 * - iPhone 17 Pro (402 pt): keyH 43, pitch 54, side 6.67, gap 6, radius 8.5, fn 45.5, small 43.33, return 93
 * - iPhone 17 Pro Max (440 pt): keyH 45, pitch 56, side 6.67, gap 6, radius 8.5, fn 50.17, small 48, return 102.33
 * - Wide / Foldable / Tablet (654.4 pt): keyH 49.4, pitch 63.9, side 10.6, gap 8.9, radius 12.5, fn 74.7, 123 81, small 51.3, return 111.2
 * - Phone Landscape (compact): keyH 34, pitch 40, top 8 + extra, bottom 4, centered safe margins on 20:9 phones
 *
 * Smoothly adapts across all Android widths (220..1600 dp), split-screen panes, cover screens, foldables, and tablets
 * with zero Android framework dependencies so JVM unit tests verify exact geometry directly.
 */
object IosLayout {
    const val BAR_H = 44f
    const val PILL_H = 38f
    const val MIN_SPACE_W = 39f

    private const val WIDE_REF_W = 654.4f
    private const val WIDE_REF_KEY = (WIDE_REF_W - 2f * 10.6f - 9f * 8.9f) / 10f   // 55.31f
    private const val PM_REF_KEY = (440f - 2f * 6.67f - 9f * 6f) / 10f             // 37.266f

    data class KeyBox(val kind: KeyKind, val x: Float, val y: Float, val w: Float, val h: Float)

    data class DeviceMetrics(
        val width: Float,
        val compactHeight: Boolean,
        val wide: Boolean,
        val side: Float,
        val gap: Float,
        val top: Float,
        val keyH: Float,
        val pitch: Float,
        val bottom: Float,
        val radius: Float,
        val keyW: Float,
        val fnW: Float,
        val smallW: Float,
        val layerW: Float,
        val returnW: Float,
        val letterSp: Float,
        val numberSp: Float,
        val numpadSp: Float,
        val labelSp: Float,
        val spaceSp: Float,
        val barSp: Float,
        val iconDp: Float,
        val popupExtra: Float,
        val popupH: Float,
        val altCellW: Float,
    ) {
        val totalHeight: Float get() = top + 3f * pitch + keyH + bottom
    }

    fun diagH(compactHeight: Boolean, diagOn: Boolean): Float =
        if (diagOn) (if (compactHeight) 30f else 40f) else 0f

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    fun metrics(
        widthDp: Float,
        compactHeight: Boolean,
        barOn: Boolean,
        diagOn: Boolean = false,
        searchTop: Float? = null,
    ): DeviceMetrics {
        val W = widthDp.coerceAtLeast(220f)
        val extra = diagH(compactHeight, diagOn) + (if (barOn) BAR_H else 0f)

        // Case A: Phone Landscape (compact vertical height)
        if (compactHeight) {
            val u = (W / 375f).coerceIn(0.60f, 1f)
            val gap = if (W < 375f) 6f * (0.70f + 0.30f * u) else 6f
            val activeW = if (W > 560f) (560f + (W - 560f) * 0.42f).coerceAtMost(760f) else W
            val baseSide = if (W < 375f) 6.67f * (0.75f + 0.25f * u) else 6.67f
            val side = baseSide + (W - activeW) / 2f
            val top = searchTop ?: (8f + extra)
            val keyH = 34f
            val pitch = 40f
            val bottom = 4f
            val radius = 8.5f
            val keyW = (W - 2f * side - 9f * gap) / 10f
            val fnW = min(keyW * 1.35f, 1.5f * (keyW + gap) - gap)
            val smallW = keyW * 1.29f
            val returnW = keyW * 2.75f
            return DeviceMetrics(
                width = W, compactHeight = true, wide = false,
                side = side, gap = gap, top = top, keyH = keyH, pitch = pitch, bottom = bottom, radius = radius,
                keyW = keyW, fnW = fnW, smallW = smallW, layerW = smallW, returnW = returnW,
                letterSp = 20.5f, numberSp = 19.5f, numpadSp = 22f, labelSp = 14.5f, spaceSp = 14f, barSp = 15.5f,
                iconDp = 17.5f, popupExtra = 11f, popupH = 46f, altCellW = 32f,
            )
        }

        // Case B: Wide — Unfolded Foldables & Tablets (W >= 600 dp)
        if (W >= 600f) {
            val activeW = if (W > 720f) (720f + (W - 720f) * 0.45f).coerceAtMost(920f) else W
            val side = 10.6f + (W - activeW) / 2f
            val wt = ((activeW - WIDE_REF_W) / 260f).coerceIn(0f, 1f)
            val gap = lerp(8.9f, 10.4f, wt)
            val keyH = lerp(49.4f, 54f, wt)
            val pitch = lerp(63.9f, 69f, wt)
            val top = searchTop ?: (11f + extra - (if (barOn) 6.67f else 3f))
            val bottom = 3f
            val radius = lerp(12.5f, 12.8f, wt)
            val keyW = (W - 2f * side - 9f * gap) / 10f
            val scale = keyW / WIDE_REF_KEY
            val fnW = min(74.7f * scale, 1.5f * (keyW + gap) - gap)
            val smallW = 51.3f * scale
            val layerW = 81f * scale
            val returnW = 111.2f * scale
            return DeviceMetrics(
                width = W, compactHeight = false, wide = true,
                side = side, gap = gap, top = top, keyH = keyH, pitch = pitch, bottom = bottom, radius = radius,
                keyW = keyW, fnW = fnW, smallW = smallW, layerW = layerW, returnW = returnW,
                letterSp = 27f, numberSp = 26f, numpadSp = 30f, labelSp = 18.5f, spaceSp = 17f, barSp = 18f,
                iconDp = 20f, popupExtra = 14f, popupH = 56f, altCellW = 40f,
            )
        }

        // Case C: Large Phone / Intermediate Foldable (440 < W < 600 dp)
        if (W > 440f) {
            val t = ((W - 440f) / 160f).coerceIn(0f, 1f)
            val side = lerp(6.67f, 10.6f, t)
            val gap = lerp(6f, 8.9f, t)
            val keyH = lerp(45f, 49.4f, t)
            val pitch = lerp(56f, 63.9f, t)
            val top = searchTop ?: (11f + extra - (if (barOn) lerp(3.67f, 6.67f, t) else lerp(0f, 3f, t)))
            val bottom = if (searchTop != null) 3f else lerp(5.67f, 3f, t)
            val radius = lerp(8.5f, 12.5f, t)
            val keyW = (W - 2f * side - 9f * gap) / 10f
            val fnW = min(keyW * lerp(50.17f / PM_REF_KEY, 74.7f / WIDE_REF_KEY, t), 1.5f * (keyW + gap) - gap)
            val smallW = keyW * lerp(48f / PM_REF_KEY, 51.3f / WIDE_REF_KEY, t)
            val layerW = keyW * lerp(48f / PM_REF_KEY, 81f / WIDE_REF_KEY, t)
            val returnW = keyW * lerp(102.33f / PM_REF_KEY, 111.2f / WIDE_REF_KEY, t)
            return DeviceMetrics(
                width = W, compactHeight = false, wide = false,
                side = side, gap = gap, top = top, keyH = keyH, pitch = pitch, bottom = bottom, radius = radius,
                keyW = keyW, fnW = fnW, smallW = smallW, layerW = layerW, returnW = returnW,
                letterSp = lerp(23f, 27f, t), numberSp = lerp(22f, 26f, t), numpadSp = lerp(26f, 30f, t),
                labelSp = lerp(16f, 18.5f, t), spaceSp = lerp(15f, 17f, t), barSp = lerp(17f, 18f, t),
                iconDp = lerp(19f, 20f, t), popupExtra = 13f, popupH = 54f, altCellW = lerp(34f, 40f, t),
            )
        }

        // Case D: Standard iPhone -> Pro Max (375 <= W <= 440 dp, including 411/412 dp Android flagships)
        if (W >= 375f) {
            val side = 6.67f
            val gap = 6f
            val radius = 8.5f
            val t = ((W - 402f) / 38f).coerceIn(0f, 1f)
            val keyH = lerp(43f, 45f, t)
            val pitch = lerp(54f, 56f, t)
            val top = searchTop ?: (11f + extra - (if (barOn) lerp(3f, 3.67f, t) else 0f))
            val bottom = if (searchTop != null) 3f else lerp(3f, 5.67f, t)
            val keyW = (W - 2f * side - 9f * gap) / 10f
            fun lerp402(a: Float, b: Float) = a + (W - 402f) * (b - a) / 38f
            val fnW = min(lerp402(45.5f, 50.17f), 1.5f * (keyW + gap) - gap)
            val smallW = lerp402(43.33f, 48f)
            val returnW = lerp402(93f, 102.33f)
            return DeviceMetrics(
                width = W, compactHeight = false, wide = false,
                side = side, gap = gap, top = top, keyH = keyH, pitch = pitch, bottom = bottom, radius = radius,
                keyW = keyW, fnW = fnW, smallW = smallW, layerW = smallW, returnW = returnW,
                letterSp = 23f, numberSp = 22f, numpadSp = 26f, labelSp = 16f, spaceSp = 15f, barSp = 17f,
                iconDp = 19f, popupExtra = 13f, popupH = 54f, altCellW = 34f,
            )
        }

        // Case E: Narrow Phones (320..374 dp), Cover Screens (344 dp), Split-Screen Panes (220..320 dp)
        val u = (W / 375f).coerceIn(0.60f, 1f)
        val side = 6.67f * (0.75f + 0.25f * u)
        val gap = 6f * (0.70f + 0.30f * u)
        val keyH = 43f * (0.86f + 0.14f * u)
        val pitch = 54f * (0.86f + 0.14f * u)
        val top = searchTop ?: (11f + extra - (if (barOn) 3f else 0f))
        val bottom = 3f
        val radius = 8.5f * (0.88f + 0.12f * u)
        val keyW = (W - 2f * side - 9f * gap) / 10f
        val fnW = min(keyW * 1.355f, 1.5f * (keyW + gap) - gap)
        val smallW = keyW * 1.292f
        val returnW = keyW * 2.75f
        val fs = 0.86f + 0.14f * u
        return DeviceMetrics(
            width = W, compactHeight = false, wide = false,
            side = side, gap = gap, top = top, keyH = keyH, pitch = pitch, bottom = bottom, radius = radius,
            keyW = keyW, fnW = fnW, smallW = smallW, layerW = smallW, returnW = returnW,
            letterSp = 23f * fs, numberSp = 22f * fs, numpadSp = 26f * fs, labelSp = 16f * fs, spaceSp = 15f * fs,
            barSp = 17f * fs, iconDp = 19f * fs, popupExtra = 13f * u, popupH = 54f * fs, altCellW = 34f * u,
        )
    }

    fun layoutFrames(
        rows: List<List<KeyKind>>,
        widthDp: Float,
        availHeightDp: Float,
        compactHeight: Boolean,
        barOn: Boolean,
        diagOn: Boolean = false,
        searchTop: Float? = null,
        layer: KeyboardView.Layer = KeyboardView.Layer.LETTERS,
        numpadReturn: Boolean = false,
    ): Pair<DeviceMetrics, List<KeyBox>> {
        var m = metrics(widthDp, compactHeight, barOn, diagOn, searchTop)
        val boxes = ArrayList<KeyBox>(36)

        if (layer == KeyboardView.Layer.NUMPAD) {
            val top = 8f
            val bottomPad = 4f
            val g = m.gap
            val side = m.side
            val H = if (availHeightDp > 0f) availHeightDp else m.totalHeight
            val n = if (numpadReturn) 4 else 3
            val kw = (m.width - 2f * side - (n - 1) * g) / n
            val kh = max(24f, (H - top - bottomPad - 3f * g) / 4f)
            for ((r, row) in rows.withIndex()) {
                val cols = if (row.size == 2) listOf(1, 2) else listOf(0, 1, 2)
                for ((i, kind) in row.withIndex()) {
                    if (kind == KeyKind.Return) {
                        val x = side + 3f * (kw + g)
                        boxes.add(KeyBox(kind, x, top, kw, 4f * kh + 3f * g))
                        continue
                    }
                    val x = side + cols[i] * (kw + g)
                    val y = top + r * (kh + g)
                    boxes.add(KeyBox(kind, x, y, kw, kh))
                }
            }
            return m to boxes
        }

        // Exact iOS short-height squeeze (KeyboardView.swift:424-427): squeeze rows & keyH only so top strip is untouched
        val rowsH = 3f * m.pitch + m.keyH
        if (availHeightDp > 0f && m.top + rowsH + m.bottom > availHeightDp + 0.5f) {
            val f = ((availHeightDp - m.top - m.bottom) / rowsH).coerceIn(0.45f, 1f)
            m = m.copy(keyH = m.keyH * f, pitch = m.pitch * f)
        }

        val W = m.width
        val side = m.side
        val gap = m.gap
        val key = m.keyW
        for ((r, row) in rows.withIndex()) {
            val y = m.top + r * m.pitch
            fun add(kind: KeyKind, x: Float, w: Float) { boxes.add(KeyBox(kind, x, y, w, m.keyH)) }
            when (r) {
                0 -> for (i in row.indices) add(row[i], side + i * (key + gap), key)
                1 -> if (row.size == 9) {
                    val x0 = side + (key + gap) / 2f
                    for (i in 0 until 9) add(row[i], x0 + i * (key + gap), key)
                } else {
                    for (i in row.indices) add(row[i], side + i * (key + gap), key)
                }
                2 -> {
                    val fn = m.fnW
                    add(row.first(), side, fn)
                    val inner = row.size - 2
                    if (inner == 7) {
                        val x0 = side + (key + gap) * 1.5f
                        for (i in 0 until 7) add(row[i + 1], x0 + i * (key + gap), key)
                    } else {
                        val innerPad = if (W < 360f) gap * lerp(1.2f, 2.5f, ((W - 260f) / 100f).coerceIn(0f, 1f)) else gap * 2.5f
                        val left = side + fn + innerPad
                        val right = W - side - fn - innerPad
                        val w = (right - left - (inner - 1) * gap) / max(1, inner)
                        for (i in 0 until inner) add(row[i + 1], left + i * (w + gap), w)
                    }
                    add(row.last(), W - side - fn, fn)
                }
                else -> {
                    var small = m.smallW
                    var layerW = m.layerW
                    var ret = m.returnW
                    fun fnWidth(k: KeyKind): Float = if (k is KeyKind.Layer) layerW else small
                    val fixed = row.filter { it !is KeyKind.Char && it != KeyKind.Space && it != KeyKind.Return }
                    val charKeys = row.count { it is KeyKind.Char }
                    val hasSpace = KeyKind.Space in row
                    if (hasSpace) {
                        // iOS narrow keyboard safeguard: shrink keys beside Space before Space goes below 39 dp
                        val gaps = (fixed.size + charKeys + 1) * gap
                        val others = fixed.sumOf { fnWidth(it).toDouble() }.toFloat() + charKeys * small + ret
                        val minSp = min(MIN_SPACE_W, W * 0.22f)
                        val f = (W - 2f * side - gaps - minSp) / max(1f, others)
                        if (f < 1f) {
                            val s = max(f, 0.3f)
                            small *= s; layerW *= s; ret *= s
                        }
                    }
                    val fixedW = fixed.sumOf { (fnWidth(it) + gap).toDouble() }.toFloat()
                    val charW = if (hasSpace) small else (W - 2f * side - ret - fixedW - charKeys * gap) / max(1, charKeys)
                    val afterSpace = row.dropWhile { it != KeyKind.Space }.drop(1).filter { it != KeyKind.Return }
                    val afterSpaceW = afterSpace.sumOf { ((if (it is KeyKind.Char) charW else fnWidth(it)) + gap).toDouble() }.toFloat()
                    var x = side
                    for (kind in row) when {
                        kind == KeyKind.Space -> {
                            val w = max(1f, W - side - ret - gap - x - afterSpaceW)
                            add(kind, x, w); x += w + gap
                        }
                        kind == KeyKind.Return -> add(kind, W - side - ret, ret)
                        kind is KeyKind.Char -> { add(kind, x, charW); x += charW + gap }
                        else -> {
                            val w = fnWidth(kind)
                            add(kind, x, w); x += w + gap
                        }
                    }
                }
            }
        }
        return m to boxes
    }
}
