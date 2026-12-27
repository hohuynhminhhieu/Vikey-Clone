package app.vikey.ime

import android.content.Context
import java.io.File
import java.text.Normalizer
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.min

/**
 * On-device adaptive personal vocabulary, phrase (bigram/trigram), and typo-habit learner.
 * Pure Kotlin core so PersonalLMTest exercises every rule on the JVM. Never sends data off-device.
 */
class PersonalLexicon(private val clockMs: () -> Long = { System.currentTimeMillis() }) {
    data class WordEntry(
        var form: String,
        var raw: String,
        var vi: Boolean,
        var count: Int,
        var explicitKeep: Int,
        var lastMs: Long,
    )

    data class TypoEntry(
        var targetForm: String,
        var vi: Boolean,
        var count: Int,
        var blocked: Boolean,
    )

    private data class PendingWord(
        val word: String,
        val raw: String,
        val vi: Boolean,
        val prev2: String?,
        val prev1: String?,
        val autoCorrectedFrom: String?,
    )

    private data class DeletedToken(val word: String, val raw: String, val atMs: Long)

    private val words = HashMap<String, WordEntry>()
    private val bigrams = HashMap<String, Int>()
    private val trigrams = HashMap<String, Int>()
    private val typos = HashMap<String, TypoEntry>()

    private var pending: PendingWord? = null
    private var lastDeleted: DeletedToken? = null
    @Volatile var dirty: Boolean = false; private set

    companion object {
        const val MAX_WORDS = 3000
        const val MAX_BIGRAMS = 5000
        const val MAX_TRIGRAMS = 3000
        const val MAX_TYPOS = 500
        private const val SELF_CORRECT_WINDOW_MS = 12_000L

        fun isValidToken(w: String): Boolean {
            if (w.length !in 2..28) return false
            var letters = 0
            for (ch in w) {
                if (ch.isLetter()) letters++
                else if (ch != '\'' && ch != '’') return false
            }
            return letters >= 2
        }

        fun stripViAccents(s: String): String {
            val nfd = Normalizer.normalize(s, Normalizer.Form.NFD)
            val sb = StringBuilder(nfd.length)
            for (c in nfd) {
                when (c) {
                    'đ' -> sb.append('d')
                    'Đ' -> sb.append('D')
                    else -> if (Character.getType(c) != Character.NON_SPACING_MARK.toInt()) sb.append(c)
                }
            }
            return sb.toString()
        }

        /** Optimal String Alignment (Damerau-Levenshtein) distance, early-exiting past maxDist. */
        fun editDistance(a: String, b: String, maxDist: Int = 2): Int {
            val m = a.length; val n = b.length
            if (abs(m - n) > maxDist) return maxDist + 1
            if (a == b) return 0
            val dp = Array(m + 1) { IntArray(n + 1) }
            for (i in 0..m) dp[i][0] = i
            for (j in 0..n) dp[0][j] = j
            for (i in 1..m) {
                var rowMin = Int.MAX_VALUE
                for (j in 1..n) {
                    val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                    var v = min(min(dp[i - 1][j] + 1, dp[i][j - 1] + 1), dp[i - 1][j - 1] + cost)
                    if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                        v = min(v, dp[i - 2][j - 2] + 1)
                    }
                    dp[i][j] = v
                    if (v < rowMin) rowMin = v
                }
                if (rowMin > maxDist) return maxDist + 1
            }
            return dp[m][n]
        }

        fun previousTwoWords(beforeText: String): Pair<String?, String?> {
            val list = ArrayList<String>(2)
            var i = beforeText.length - 1
            while (i >= 0 && list.size < 2) {
                while (i >= 0 && !beforeText[i].isLetter() && beforeText[i] != '\'' && beforeText[i] != '’') {
                    // Sentence boundary stops cross-sentence phrase learning
                    if (beforeText[i] in ".!?\n") return Pair(list.getOrNull(1), list.getOrNull(0))
                    i--
                }
                if (i < 0) break
                val end = i + 1
                while (i >= 0 && (beforeText[i].isLetter() || beforeText[i] == '\'' || beforeText[i] == '’')) i--
                val tok = beforeText.substring(i + 1, end)
                if (isValidToken(tok)) list.add(tok.lowercase())
            }
            return Pair(list.getOrNull(1), list.getOrNull(0))
        }
    }

    // ---- Learning hooks ----

    @Synchronized fun onWordBoundary(word: String, rawKeys: String, vi: Boolean, beforeText: String) {
        commitPending()
        if (!isValidToken(word)) { lastDeleted = null; return }
        val (p2, p1) = previousTwoWords(beforeText)
        checkSelfCorrection(word, vi)
        pending = PendingWord(word, rawKeys.lowercase(), vi, p2, p1, autoCorrectedFrom = null)
    }

    @Synchronized fun onAutoCorrectApplied(typedRaw: String, originalShown: String, corrected: String, vi: Boolean, beforeText: String) {
        commitPending()
        lastDeleted = null
        if (!isValidToken(corrected)) return
        val (p2, p1) = previousTwoWords(beforeText)
        val from = if (isValidToken(typedRaw)) typedRaw.lowercase() else originalShown.lowercase()
        pending = PendingWord(corrected, typedRaw.lowercase(), vi, p2, p1, autoCorrectedFrom = from)
    }

    @Synchronized fun onBackspaceDeletedWord(deletedWord: String, deletedRaw: String) {
        // If user backspaced into the just-finished pending word, drop it so we never learn a discarded typo.
        val p = pending
        if (p != null && (p.word.equals(deletedWord, ignoreCase = true) || deletedWord.isEmpty())) {
            lastDeleted = DeletedToken(p.word, p.raw, clockMs())
            pending = null
            return
        }
        if (isValidToken(deletedWord)) {
            lastDeleted = DeletedToken(deletedWord, deletedRaw.lowercase(), clockMs())
        }
    }

    @Synchronized fun recordExplicitKeep(word: String, rawKeys: String, vi: Boolean, beforeText: String) {
        pending = null
        lastDeleted = null
        if (!isValidToken(word)) return
        val key = word.lowercase()
        val now = clockMs()
        val cur = words[key]
        if (cur != null) {
            cur.form = word
            if (rawKeys.isNotEmpty()) cur.raw = rawKeys.lowercase()
            cur.vi = vi
            cur.count += 3
            cur.explicitKeep += 1
            cur.lastMs = now
        } else {
            words[key] = WordEntry(word, rawKeys.lowercase(), vi, count = 3, explicitKeep = 1, lastMs = now)
        }
        // Block any conflicting auto-correction rule for this kept word or its raw keys
        blockTypoKey(key)
        if (rawKeys.isNotEmpty()) blockTypoKey(rawKeys.lowercase())
        val (p2, p1) = previousTwoWords(beforeText)
        recordNgrams(p2, p1, key)
        pruneIfNeeded()
        dirty = true
    }

    @Synchronized fun flushPendingWord() {
        commitPending()
        lastDeleted = null
    }

    @Synchronized fun cancelTransientState() {
        commitPending()
        lastDeleted = null
    }

    private fun blockTypoKey(k: String) {
        val existing = typos[k]
        if (existing != null) existing.blocked = true
        else typos[k] = TypoEntry("", false, 0, blocked = true)
    }

    private fun isSubsequence(sub: String, full: String): Boolean {
        var i = 0
        for (ch in full) {
            if (ch == sub[i]) {
                i++
                if (i == sub.length) return true
            }
        }
        return false
    }

    private fun checkSelfCorrection(newWord: String, newVi: Boolean) {
        val del = lastDeleted ?: return
        lastDeleted = null
        if (clockMs() - del.atMs > SELF_CORRECT_WINDOW_MS) return
        val fromKey = del.word.lowercase()
        val toKey = newWord.lowercase()
        if (fromKey == toKey || !isValidToken(del.word)) return
        if ((words[fromKey]?.explicitKeep ?: 0) > 0) return
        val fromPlain = stripViAccents(fromKey)
        val toPlain = stripViAccents(toKey)
        val isShorthand = fromPlain.length >= 2 && toPlain.length in (fromPlain.length + 1)..(fromPlain.length + 4) && isSubsequence(fromPlain, toPlain)
        val close = editDistance(fromKey, toKey, 2) <= 2 ||
            toPlain == fromPlain ||
            isShorthand ||
            (del.raw.length >= 2 && editDistance(del.raw, toPlain, 2) <= 2)
        if (!close) return
        recordTypoObservation(fromKey, newWord, newVi)
        if (del.raw.length >= 2 && del.raw != fromKey && isValidToken(del.raw)) {
            recordTypoObservation(del.raw, newWord, newVi)
        }
    }

    private fun recordTypoObservation(fromKey: String, targetForm: String, vi: Boolean) {
        val cur = typos[fromKey]
        if (cur != null) {
            if (cur.blocked) return
            if (cur.targetForm.equals(targetForm, ignoreCase = true)) {
                cur.count += 1
                cur.targetForm = targetForm
                cur.vi = vi
            } else {
                cur.count = (cur.count - 1).coerceAtLeast(1)
                if (cur.count == 1) { cur.targetForm = targetForm; cur.vi = vi }
            }
        } else {
            typos[fromKey] = TypoEntry(targetForm, vi, count = 1, blocked = false)
        }
        dirty = true
    }

    private fun commitPending() {
        val p = pending ?: return
        pending = null
        val key = p.word.lowercase()
        val now = clockMs()
        val cur = words[key]
        if (cur != null) {
            cur.count += 1
            // Keep capitalization if user consistently types capitalized/camelCase, or update on frequent form
            if (p.word != key || cur.count <= 2) cur.form = p.word
            if (p.raw.isNotEmpty()) cur.raw = p.raw
            cur.vi = p.vi
            cur.lastMs = now
        } else {
            words[key] = WordEntry(p.word, p.raw, p.vi, count = 1, explicitKeep = 0, lastMs = now)
        }
        recordNgrams(p.prev2, p.prev1, key)
        p.autoCorrectedFrom?.let { from ->
            if (from != key && isValidToken(from) && (words[from]?.explicitKeep ?: 0) == 0) {
                recordTypoObservation(from, p.word, p.vi)
            }
        }
        pruneIfNeeded()
        dirty = true
    }

    private fun recordNgrams(p2: String?, p1: String?, w: String) {
        if (p1 != null) {
            val bk = "$p1\t$w"
            bigrams[bk] = (bigrams[bk] ?: 0) + 1
            if (p2 != null) {
                val tk = "$p2\t$p1\t$w"
                trigrams[tk] = (trigrams[tk] ?: 0) + 1
            }
        }
    }

    // ---- Inference / Query methods ----

    @Synchronized fun isProtectedWord(shown: String, typedRaw: String): Boolean {
        val sk = shown.lowercase()
        val rk = typedRaw.lowercase()
        val w1 = words[sk]
        if (w1 != null && (w1.explicitKeep > 0 || w1.count >= 3)) return true
        if (rk != sk) {
            val w2 = words[rk]
            if (w2 != null && (w2.explicitKeep > 0 || w2.count >= 3)) return true
        }
        return false
    }

    @Synchronized fun findCorrection(typedRaw: String, shown: String, beforeText: String): Pair<String, Boolean>? {
        if (shown.length < 2) return null
        if (isProtectedWord(shown, typedRaw)) return null
        val sk = shown.lowercase()
        val rk = typedRaw.lowercase()

        // 1. Direct learned typo habit (requires >= 2 observations and outweighs kept uses)
        val direct = typos[sk]?.takeIf { !it.blocked && it.count >= 2 && !it.targetForm.equals(shown, ignoreCase = true) }
            ?: typos[rk]?.takeIf { !it.blocked && it.count >= 2 && !it.targetForm.equals(shown, ignoreCase = true) }
        if (direct != null) {
            val keptCount = words[sk]?.count ?: 0
            if (direct.count > keptCount * 2) return direct.targetForm to direct.vi
        }

        // 2. Context-boosted fuzzy match into user's learned personal vocabulary & phrases
        if (sk.length < 3) return null
        val (p2, p1) = previousTwoWords(beforeText)
        val skPlain = stripViAccents(sk)
        var bestForm: String? = null
        var bestVi = false
        var bestScore = 0
        for ((candKey, entry) in words) {
            if (candKey == sk) continue
            val bi = if (p1 != null) (bigrams["$p1\t$candKey"] ?: 0) else 0
            val tri = if (p2 != null && p1 != null) (trigrams["$p2\t$p1\t$candKey"] ?: 0) else 0
            val strongContext = bi >= 2 || tri >= 2
            if (entry.count < 3 && !strongContext) continue
            if (abs(candKey.length - sk.length) > 1) continue

            val dist1 = editDistance(sk, candKey, 1) == 1
            val accentOnlyInPhrase = strongContext && skPlain == stripViAccents(candKey) && sk != candKey
            if (!dist1 && !accentOnlyInPhrase) continue

            val score = entry.count + bi * 6 + tri * 12 + (if (entry.explicitKeep > 0) 4 else 0)
            if (score > bestScore) {
                bestScore = score
                bestForm = entry.form
                bestVi = entry.vi
            }
        }
        return bestForm?.let { it to bestVi }
    }

    @Synchronized fun nextWords(beforeText: String, limit: Int = 3): List<String> {
        val (p2, p1) = previousTwoWords(beforeText)
        if (p1 == null) return emptyList()
        val scores = HashMap<String, Int>()
        val biPrefix = "$p1\t"
        for ((k, c) in bigrams) {
            if (c >= 2 && k.startsWith(biPrefix)) {
                val next = k.substring(biPrefix.length)
                scores[next] = (scores[next] ?: 0) + c * 3
            }
        }
        if (p2 != null) {
            val triPrefix = "$p2\t$p1\t"
            for ((k, c) in trigrams) {
                if (c >= 2 && k.startsWith(triPrefix)) {
                    val next = k.substring(triPrefix.length)
                    scores[next] = (scores[next] ?: 0) + c * 10
                }
            }
        }
        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { words[it.key]?.form ?: it.key }
    }

    @Synchronized fun completions(prefix: String, beforeText: String, limit: Int = 3): List<Pair<String, Boolean>> {
        val p = prefix.lowercase()
        if (p.length < 2) return emptyList()
        val (p2, p1) = previousTwoWords(beforeText)
        val scored = ArrayList<Triple<String, Boolean, Int>>()
        for ((key, entry) in words) {
            if (entry.count < 2 && entry.explicitKeep == 0) continue
            if (key == p) continue
            val matches = key.startsWith(p) || (entry.raw.isNotEmpty() && entry.raw.startsWith(p))
            if (!matches) continue
            val bi = if (p1 != null) (bigrams["$p1\t$key"] ?: 0) else 0
            val tri = if (p2 != null && p1 != null) (trigrams["$p2\t$p1\t$key"] ?: 0) else 0
            val score = entry.count + bi * 4 + tri * 10 + entry.explicitKeep * 3
            scored.add(Triple(entry.form, entry.vi, score))
        }
        scored.sortByDescending { it.third }
        return scored.take(limit).map { it.first to it.second }
    }

    // ---- Management & UI inspection ----

    @Synchronized fun stats(): Triple<Int, Int, Int> {
        val wCount = words.values.count { it.count >= 2 || it.explicitKeep > 0 }
        val pCount = bigrams.values.count { it >= 2 } + trigrams.values.count { it >= 2 }
        val fCount = typos.values.count { !it.blocked && it.count >= 2 }
        return Triple(wCount, pCount, fCount)
    }

    @Synchronized fun topPhrases(limit: Int = 30): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        for ((k, c) in trigrams) {
            if (c < 2) continue
            val parts = k.split('\t')
            if (parts.size == 3) {
                val phrase = parts.joinToString(" ") { words[it]?.form ?: it }
                out.add(phrase to c)
            }
        }
        for ((k, c) in bigrams) {
            if (c < 2) continue
            val parts = k.split('\t')
            if (parts.size == 2) {
                val phrase = parts.joinToString(" ") { words[it]?.form ?: it }
                out.add(phrase to c)
            }
        }
        out.sortByDescending { it.second }
        return out.take(limit)
    }

    @Synchronized fun topWords(limit: Int = 30): List<Pair<String, Int>> =
        words.values
            .filter { it.count >= 2 || it.explicitKeep > 0 }
            .sortedByDescending { it.count + it.explicitKeep * 2 }
            .take(limit)
            .map { it.form to it.count }

    @Synchronized fun topFixes(limit: Int = 20): List<Triple<String, String, Int>> =
        typos.entries
            .filter { !it.value.blocked && it.value.count >= 2 }
            .sortedByDescending { it.value.count }
            .take(limit)
            .map { Triple(it.key, it.value.targetForm, it.value.count) }

    @Synchronized fun removeWord(word: String) {
        val k = word.lowercase()
        words.remove(k)
        bigrams.keys.removeAll { it.startsWith("$k\t") || it.endsWith("\t$k") }
        trigrams.keys.removeAll { it.split('\t').contains(k) }
        dirty = true
    }

    @Synchronized fun removePhrase(phrase: String) {
        val parts = phrase.trim().split(Regex("\\s+")).map { it.lowercase() }
        if (parts.size == 2) bigrams.remove("${parts[0]}\t${parts[1]}")
        else if (parts.size == 3) trigrams.remove("${parts[0]}\t${parts[1]}\t${parts[2]}")
        dirty = true
    }

    @Synchronized fun removeFix(typo: String) {
        typos.remove(typo.lowercase())
        dirty = true
    }

    @Synchronized fun clearAll() {
        words.clear(); bigrams.clear(); trigrams.clear(); typos.clear()
        pending = null; lastDeleted = null
        dirty = true
    }

    private fun pruneIfNeeded() {
        if (words.size > MAX_WORDS) {
            val drop = words.entries.sortedBy { it.value.count * 2 + it.value.explicitKeep * 5 }.take(words.size - MAX_WORDS + 200)
            for (e in drop) words.remove(e.key)
        }
        if (bigrams.size > MAX_BIGRAMS) {
            val drop = bigrams.entries.sortedBy { it.value }.take(bigrams.size - MAX_BIGRAMS + 300)
            for (e in drop) bigrams.remove(e.key)
        }
        if (trigrams.size > MAX_TRIGRAMS) {
            val drop = trigrams.entries.sortedBy { it.value }.take(trigrams.size - MAX_TRIGRAMS + 200)
            for (e in drop) trigrams.remove(e.key)
        }
        if (typos.size > MAX_TYPOS) {
            val drop = typos.entries.filter { !it.value.blocked }.sortedBy { it.value.count }.take(typos.size - MAX_TYPOS + 50)
            for (e in drop) typos.remove(e.key)
        }
    }

    // ---- Pure-Kotlin TSV persistence (no Android JSON stub dependency in JVM unit tests) ----

    private fun clean(s: String) = s.replace("\t", " ").replace("\n", " ").replace("\r", "")

    @Synchronized fun serialize(): String {
        val sb = StringBuilder(4096)
        sb.append("VKPLM1\n")
        for ((k, e) in words) {
            sb.append("W\t").append(clean(k)).append('\t').append(clean(e.form)).append('\t').append(clean(e.raw))
                .append('\t').append(if (e.vi) 1 else 0).append('\t').append(e.count)
                .append('\t').append(e.explicitKeep).append('\t').append(e.lastMs).append('\n')
        }
        for ((k, c) in bigrams) {
            sb.append("B\t").append(k).append('\t').append(c).append('\n')
        }
        for ((k, c) in trigrams) {
            sb.append("T\t").append(k).append('\t').append(c).append('\n')
        }
        for ((k, e) in typos) {
            sb.append("F\t").append(clean(k)).append('\t').append(clean(e.targetForm))
                .append('\t').append(if (e.vi) 1 else 0).append('\t').append(e.count)
                .append('\t').append(if (e.blocked) 1 else 0).append('\n')
        }
        dirty = false
        return sb.toString()
    }

    @Synchronized fun deserialize(text: String) {
        words.clear(); bigrams.clear(); trigrams.clear(); typos.clear()
        val lines = text.lineSequence()
        for (line in lines) {
            if (line.isEmpty() || line == "VKPLM1") continue
            val p = line.split('\t')
            when (p[0]) {
                "W" -> if (p.size >= 8) {
                    words[p[1]] = WordEntry(
                        form = p[2], raw = p[3], vi = p[4] == "1",
                        count = p[5].toIntOrNull() ?: 1,
                        explicitKeep = p[6].toIntOrNull() ?: 0,
                        lastMs = p[7].toLongOrNull() ?: 0L,
                    )
                }
                "B" -> if (p.size >= 4) {
                    bigrams["${p[1]}\t${p[2]}"] = p[3].toIntOrNull() ?: 1
                }
                "T" -> if (p.size >= 5) {
                    trigrams["${p[1]}\t${p[2]}\t${p[3]}"] = p[4].toIntOrNull() ?: 1
                }
                "F" -> if (p.size >= 6) {
                    typos[p[1]] = TypoEntry(
                        targetForm = p[2], vi = p[3] == "1",
                        count = p[4].toIntOrNull() ?: 1,
                        blocked = p[5] == "1",
                    )
                }
            }
        }
        dirty = false
    }
}

/** Singleton Android persistence wrapper around PersonalLexicon (filesDir/personal-lm.tsv). */
object PersonalLM {
    val shared = PersonalLexicon()
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var loaded = false

    private fun storeFile(c: Context) = File(c.applicationContext.filesDir, "personal-lm.tsv")

    fun install(c: Context) {
        if (loaded) return
        val f = storeFile(c)
        io.execute {
            if (loaded) return@execute
            try {
                if (f.exists()) shared.deserialize(f.readText(Charsets.UTF_8))
            } catch (_: Exception) {}
            loaded = true
        }
    }

    fun loadSync(c: Context) {
        if (loaded) return
        val f = storeFile(c)
        try {
            if (f.exists()) shared.deserialize(f.readText(Charsets.UTF_8))
        } catch (_: Exception) {}
        loaded = true
    }

    fun flushAsync(c: Context) {
        shared.flushPendingWord()
        if (!shared.dirty) return
        val f = storeFile(c)
        val payload = shared.serialize()
        io.execute {
            try {
                val tmp = File(f.parentFile, "personal-lm.tsv.tmp")
                tmp.writeText(payload, Charsets.UTF_8)
                if (!tmp.renameTo(f)) {
                    f.writeText(payload, Charsets.UTF_8)
                    tmp.delete()
                }
            } catch (_: Exception) {}
        }
    }
}
