package app.vikey.ime

/** Finds a one-time code in an SMS body. Pure Kotlin (OtpParserTest runs it on the JVM). */
object OtpParser {
    private const val B = "(?<![\\p{L}\\p{N}])"; private const val E = "(?![\\p{L}\\p{N}])"
    private val keyword = Regex("$B(otp|mã|ma|code|passcode|pin|xác thực|xac thuc|xác nhận|xac nhan|verification|mật khẩu|mat khau|kích hoạt|kich hoat)$E")
    private val candidate = Regex("(?<!\\p{N})(\\d{3}[ -]\\d{3}|\\d{4,8})(?!\\p{N})")
    private val currency = Regex("^\\s*(đ|d|vnd|vnđ|usd|\\$)(?!\\p{L})")

    fun extract(body: String): String? {
        val text = body.lowercase()
        val keys = keyword.findAll(text).map { it.range }.toList()
        if (keys.isEmpty()) return null
        var best: String? = null; var bestDist = Int.MAX_VALUE
        for (m in candidate.findAll(text)) {
            val after = text.substring(m.range.last + 1).take(6)
            if (currency.containsMatchIn(after)) continue
            for (k in keys) {
                val d = if (k.last < m.range.first) m.range.first - k.last else if (m.range.last < k.first) k.first - m.range.last else 0
                if (d < bestDist) { bestDist = d; best = m.value }
            }
        }
        return if (best != null && bestDist <= 120) best!!.replace(Regex("[ -]"), "") else null
    }
}
