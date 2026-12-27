package app.vikey.ime

import android.os.SystemClock

/** Holds the latest incoming SMS OTP in memory only, for up to 3 minutes. Never written to disk. */
object OtpStore {
    const val TTL_MS = 180_000L
    private var code: String? = null
    private var at = 0L
    var onChange: (() -> Unit)? = null

    @Synchronized fun put(c: String) {
        code = c
        at = SystemClock.elapsedRealtime()
        onChange?.invoke()
    }

    @Synchronized fun peek(): String? {
        val c = code ?: return null
        if (SystemClock.elapsedRealtime() - at >= TTL_MS) {
            code = null
            return null
        }
        return c
    }

    @Synchronized fun remainingMs(): Long {
        if (peek() == null) return 0L
        return (TTL_MS - (SystemClock.elapsedRealtime() - at)).coerceAtLeast(0L)
    }

    @Synchronized fun take(): String? {
        val c = peek()
        code = null
        return c
    }
}
