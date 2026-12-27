package app.vikey.ime

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.min

/** Verifies iOS 26.5 / 27 key geometry parity and collision-free adaptation across all Android device sizes. */
class IosLayoutTest {
    private fun chars(s: String): List<KeyKind> = s.map { KeyKind.Char(it.toString()) }

    private fun rowsFor(layer: KeyboardView.Layer, email: Boolean = false, numpadReturn: Boolean = false): List<List<KeyKind>> {
        val bottom = listOf(
            if (layer == KeyboardView.Layer.LETTERS) KeyKind.Layer(KeyboardView.Layer.NUMBERS) else KeyKind.Layer(KeyboardView.Layer.LETTERS),
            if (layer == KeyboardView.Layer.LETTERS && email) KeyKind.Char("@") else KeyKind.Emoji,
            KeyKind.Space,
            KeyKind.Return,
        )
        return when (layer) {
            KeyboardView.Layer.NUMPAD -> listOf(
                chars("123") + (if (numpadReturn) listOf(KeyKind.Return) else emptyList()),
                chars("456"),
                chars("789"),
                listOf(KeyKind.Char("."), KeyKind.Char("0"), KeyKind.Backspace),
            )
            KeyboardView.Layer.LETTERS -> listOf(chars("qwertyuiop"), chars("asdfghjkl"), listOf(KeyKind.Shift) + chars("zxcvbnm") + listOf(KeyKind.Backspace), bottom)
            KeyboardView.Layer.NUMBERS -> listOf(chars("1234567890"), chars("-/:;()$&@\""), listOf<KeyKind>(KeyKind.Layer(KeyboardView.Layer.SYMBOLS)) + chars(".,?!'") + listOf(KeyKind.Backspace), bottom)
            KeyboardView.Layer.SYMBOLS -> listOf(chars("[]{}#%^*+="), chars("_\\|~<>€£¥•"), listOf<KeyKind>(KeyKind.Layer(KeyboardView.Layer.NUMBERS)) + chars(".,?!'") + listOf(KeyKind.Backspace), bottom)
        }
    }

    @Test fun matchesSystemKeyboardAt402And440() {
        // iPhone 17 Pro (402 pt)
        val (m402, b402) = IosLayout.layoutFrames(rowsFor(KeyboardView.Layer.LETTERS), 402f, 0f, false, barOn = true)
        val q402 = b402.first { it.kind == KeyKind.Char("q") }
        val shift402 = b402.first { it.kind == KeyKind.Shift }
        val k123_402 = b402.first { it.kind == KeyKind.Layer(KeyboardView.Layer.NUMBERS) }
        val ret402 = b402.first { it.kind == KeyKind.Return }
        assertEquals(6.67f, q402.x, 0.05f)
        assertEquals(33.47f, q402.w, 0.1f)
        assertEquals(43f, q402.h, 0.05f)
        assertEquals(54f, m402.pitch, 0.05f)
        assertEquals(45.5f, shift402.w, 0.1f)
        assertEquals(43.33f, k123_402.w, 0.1f)
        assertEquals(93f, ret402.w, 0.1f)
        assertEquals(8.5f, m402.radius, 0.05f)

        // iPhone 17 Pro Max (440 pt) — matches iOS SystemKeyboardGeometryTests.testMatchesSystemKeyboardAt440
        val (m440, b440) = IosLayout.layoutFrames(rowsFor(KeyboardView.Layer.LETTERS), 440f, 0f, false, barOn = true)
        val q = b440.first { it.kind == KeyKind.Char("q") }
        val a = b440.first { it.kind == KeyKind.Char("a") }
        val z = b440.first { it.kind == KeyKind.Char("z") }
        val p = b440.first { it.kind == KeyKind.Char("p") }
        val shift = b440.first { it.kind == KeyKind.Shift }
        val del = b440.first { it.kind == KeyKind.Backspace }
        val k123 = b440.first { it.kind == KeyKind.Layer(KeyboardView.Layer.NUMBERS) }
        val ret = b440.first { it.kind == KeyKind.Return }
        assertEquals(6.67f, q.x, 0.5f)
        assertEquals(37.33f, q.w, 0.5f)
        assertEquals(45f, q.h, 0.5f)
        assertEquals(433.67f, p.x + p.w, 0.5f)
        assertEquals(28.0f, a.x, 0.5f)
        assertEquals(56f, a.y - q.y, 0.5f)
        assertEquals(71.33f, z.x, 0.5f)
        assertEquals(112f, z.y - q.y, 0.5f)
        assertEquals(50f, shift.w, 0.5f)
        assertEquals(383.33f, del.x, 0.5f)
        assertEquals(48f, k123.w, 0.5f)
        assertEquals(331.33f, ret.x, 0.5f)
        assertEquals(102.33f, ret.w, 0.5f)
        assertEquals(270f, m440.totalHeight, 0.1f)
    }

    @Test fun matchesSystemKeyboardOnWideFoldable654() {
        // Matches iOS SystemKeyboardGeometryTests.testMatchesSystemKeyboardOnTheDuo
        val W = 654.4f
        val (m, b) = IosLayout.layoutFrames(rowsFor(KeyboardView.Layer.LETTERS), W, 0f, false, barOn = true)
        val q = b.first { it.kind == KeyKind.Char("q") }
        val a = b.first { it.kind == KeyKind.Char("a") }
        val z = b.first { it.kind == KeyKind.Char("z") }
        val p = b.first { it.kind == KeyKind.Char("p") }
        val shift = b.first { it.kind == KeyKind.Shift }
        val del = b.first { it.kind == KeyKind.Backspace }
        val k123 = b.first { it.kind == KeyKind.Layer(KeyboardView.Layer.NUMBERS) }
        val emoji = b.first { it.kind == KeyKind.Emoji }
        val ret = b.first { it.kind == KeyKind.Return }
        assertTrue(m.wide)
        assertEquals(10.6f, q.x, 0.5f)
        assertEquals(55.3f, q.w, 0.5f)
        assertEquals(49.4f, q.h, 0.1f)
        assertEquals(W - 10.6f, p.x + p.w, 0.5f)
        assertEquals(10.6f + 64.2f / 2f, a.x, 0.6f)
        assertEquals(63.9f, a.y - q.y, 0.1f)
        assertEquals(10.6f + 64.2f * 1.5f, z.x, 0.6f)
        assertEquals(74.7f, shift.w, 0.5f)
        assertEquals(W - 10.6f, del.x + del.w, 0.5f)
        assertEquals(81f, k123.w, 0.5f)
        assertEquals(51.3f, emoji.w, 0.5f)
        assertEquals(111.2f, ret.w, 0.5f)
        assertEquals(3f, m.bottom, 0.1f)
        assertEquals(12.5f, m.radius, 0.1f)
        assertEquals(27f, m.letterSp, 0.1f)
        assertEquals(18.5f, m.labelSp, 0.1f)
    }

    @Test fun adaptsCleanlyAcrossAllDeviceSizesAndLayers() {
        val widths = listOf(240f, 260f, 300f, 320f, 344f, 360f, 375f, 393f, 402f, 412f, 440f, 480f, 540f, 600f, 654.4f, 720f, 801f, 960f, 1280f)
        for (W in widths) {
            for (compact in listOf(false, true)) {
                for (barOn in listOf(false, true)) {
                    for (layer in KeyboardView.Layer.entries) {
                        for (email in if (layer == KeyboardView.Layer.LETTERS) listOf(false, true) else listOf(false)) {
                            val rows = rowsFor(layer, email = email, numpadReturn = true)
                            val (m, boxes) = IosLayout.layoutFrames(rows, W, 0f, compact, barOn, layer = layer, numpadReturn = true)
                            val tag = "W=$W compact=$compact bar=$barOn layer=$layer email=$email"
                            for (k in boxes) {
                                assertTrue("$tag: positive size $k", k.w > 0f && k.h > 0f)
                                assertTrue("$tag: left in bounds $k", k.x >= -0.5f)
                                assertTrue("$tag: right in bounds $k vs $W", k.x + k.w <= W + 0.5f)
                                assertTrue("$tag: top in bounds $k", k.y >= 0f)
                                assertTrue("$tag: bottom in bounds $k vs ${m.totalHeight}", k.y + k.h <= m.totalHeight + 0.5f)
                            }
                            for (i in boxes.indices) {
                                for (j in i + 1 until boxes.size) {
                                    val a = boxes[i]; val b = boxes[j]
                                    val overlapX = a.x + 0.4f < b.x + b.w - 0.4f && b.x + 0.4f < a.x + a.w - 0.4f
                                    val overlapY = a.y + 0.4f < b.y + b.h - 0.4f && b.y + 0.4f < a.y + a.h - 0.4f
                                    assertFalse("$tag: overlap $a vs $b", overlapX && overlapY)
                                }
                            }
                            boxes.firstOrNull { it.kind == KeyKind.Space }?.let { sp ->
                                val minSp = min(IosLayout.MIN_SPACE_W, W * 0.22f)
                                assertTrue("$tag: space too narrow ${sp.w} < $minSp", sp.w >= minSp - 0.1f)
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun shortWindowHeightSqueezesRowsWithoutTouchingStripOrCuttingBottom() {
        val W = 654.4f
        val full = IosLayout.metrics(W, compactHeight = false, barOn = true).totalHeight
        val shortH = full * 0.80f
        val (_, boxes) = IosLayout.layoutFrames(rowsFor(KeyboardView.Layer.LETTERS), W, shortH, compactHeight = false, barOn = true)
        val q = boxes.first { it.kind == KeyKind.Char("q") }
        val sp = boxes.first { it.kind == KeyKind.Space }
        assertTrue("Row 1 stays below suggestion strip (${q.y})", q.y >= IosLayout.BAR_H)
        assertTrue("Space stays inside short window (${sp.y + sp.h} <= $shortH)", sp.y + sp.h <= shortH + 0.5f)
        assertTrue("Space keeps usable height (${sp.h})", sp.h >= 34f)
    }
}
