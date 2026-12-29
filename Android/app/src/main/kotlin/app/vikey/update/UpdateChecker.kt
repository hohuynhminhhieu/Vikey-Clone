package app.vikey.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks GitHub Releases on hohuynhminhhieu/Vikey-Clone for newer Android versions, downloads the APK into
 * app cache, and launches the system installer. Used strictly by the companion Settings app (never by VikeyIME).
 */
object UpdateChecker {
    const val REPO_OWNER = "hohuynhminhhieu"
    const val REPO_NAME = "Vikey-Clone"
    const val REPO_WEB = "https://github.com/$REPO_OWNER/$REPO_NAME"
    const val RELEASES_API = "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases/latest"
    const val RELEASES_WEB = "$REPO_WEB/releases"
    const val AUTO_CHECK_INTERVAL_MS = 60L * 1000L

    data class ReleaseInfo(
        val version: String,
        val tagName: String,
        val name: String,
        val notes: String,
        val apkUrl: String?,
        val apkName: String?,
        val apkSizeBytes: Long = 0L,
        val htmlUrl: String,
    )

    sealed class CheckResult {
        data class UpdateAvailable(val release: ReleaseInfo) : CheckResult()
        data class UpToDate(val currentVersion: String) : CheckResult()
        data class Error(val message: String) : CheckResult()
    }

    /** Strips leading v/V and any -suffix, then compares numeric dot-separated components. */
    fun normalizeVersion(raw: String): String =
        raw.trim().removePrefix("v").removePrefix("V").substringBefore('-').substringBefore('+').trim()

    fun isNewerVersion(remote: String, current: String): Boolean {
        val r = normalizeVersion(remote).split('.').mapNotNull { it.toIntOrNull() }
        val c = normalizeVersion(current).split('.').mapNotNull { it.toIntOrNull() }
        if (r.isEmpty() || c.isEmpty()) return false
        val len = maxOf(r.size, c.size)
        for (i in 0 until len) {
            val rv = r.getOrElse(i) { 0 }
            val cv = c.getOrElse(i) { 0 }
            if (rv != cv) return rv > cv
        }
        return false
    }

    /** Pure-Kotlin parser for GitHub's /releases/latest JSON (avoids Android org.json stubs in JVM unit tests). */
    fun parseLatestRelease(json: String): ReleaseInfo? {
        val tagName = extractTopLevelString(json, "tag_name") ?: return null
        val version = normalizeVersion(tagName)
        if (version.isEmpty()) return null
        val name = extractTopLevelString(json, "name").orEmpty().ifEmpty { tagName }
        val notes = extractTopLevelString(json, "body").orEmpty().trim()
        val htmlUrl = extractTopLevelString(json, "html_url").orEmpty().ifEmpty { RELEASES_WEB }

        var apkUrl: String? = null
        var apkName: String? = null
        var apkSizeBytes = 0L
        val assetsIdx = findKeyValueStart(json, "assets", topLevelOnly = true)
        if (assetsIdx >= 0) {
            val assetsSlice = extractBracketBlock(json, assetsIdx, '[', ']')
            if (assetsSlice != null) {
                var pos = 0
                while (pos < assetsSlice.length) {
                    val objStart = assetsSlice.indexOf('{', pos)
                    if (objStart < 0) break
                    val obj = extractBracketBlock(assetsSlice, objStart, '{', '}') ?: break
                    val url = extractTopLevelString(obj, "browser_download_url")
                    val assetName = extractTopLevelString(obj, "name")
                    if (url != null && (url.endsWith(".apk", ignoreCase = true) || assetName?.endsWith(".apk", ignoreCase = true) == true)) {
                        apkUrl = url
                        apkName = assetName ?: url.substringAfterLast('/')
                        apkSizeBytes = extractTopLevelLong(obj, "size") ?: 0L
                        break
                    }
                    pos = objStart + obj.length
                }
            }
        }
        return ReleaseInfo(version, tagName, name, notes, apkUrl, apkName, apkSizeBytes, htmlUrl)
    }

    fun checkLatest(currentVersion: String): CheckResult {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(RELEASES_API).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 8000
                readTimeout = 8000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "Vikey-Android/$currentVersion")
            }
            val code = conn.responseCode
            if (code == 404) return CheckResult.UpToDate(currentVersion)
            if (code !in 200..299) return CheckResult.Error("HTTP $code")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val release = parseLatestRelease(body) ?: return CheckResult.Error("Invalid release metadata")
            if (isNewerVersion(release.version, currentVersion)) CheckResult.UpdateAvailable(release)
            else CheckResult.UpToDate(currentVersion)
        } catch (e: Exception) {
            CheckResult.Error(e.message ?: e.javaClass.simpleName)
        } finally {
            conn?.disconnect()
        }
    }

    /** Downloads the release APK into cacheDir/updates/ with live (downloadedBytes, totalBytes, percent) progress. */
    fun downloadApk(
        ctx: Context,
        apkUrl: String,
        fileName: String,
        expectedSize: Long = 0L,
        onProgress: (Long, Long, Int) -> Unit,
    ): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        val safeName = fileName.replace(Regex("[^A-Za-z0-9._-]"), "_").ifEmpty { "Vikey-update.apk" }
        val out = File(dir, safeName)
        // Clean stale cached APKs from older versions
        dir.listFiles()?.forEach { f -> if (f.name != safeName) f.delete() }
        val tmp = File(dir, "$safeName.part")
        var currentUrl = apkUrl
        var redirects = 0
        var conn: HttpURLConnection? = null
        try {
            while (true) {
                conn?.disconnect()
                conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15000
                    readTimeout = 30000
                    setRequestProperty("User-Agent", "Vikey-Android")
                }
                val code = conn.responseCode
                if (code in 301..308 && redirects < 6) {
                    val loc = conn.getHeaderField("Location") ?: throw IllegalStateException("Redirect without Location")
                    currentUrl = loc
                    redirects++
                    continue
                }
                if (code !in 200..299) throw IllegalStateException("HTTP $code")
                break
            }
            val total = conn!!.contentLengthLong.takeIf { it > 0L } ?: expectedSize
            var readTotal = 0L
            var lastPct = -1
            var lastReportMs = 0L
            conn.inputStream.use { input ->
                FileOutputStream(tmp).use { fos ->
                    val buf = ByteArray(32 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        fos.write(buf, 0, n)
                        readTotal += n
                        val now = System.currentTimeMillis()
                        val pct = if (total > 0L) ((readTotal * 100L) / total).toInt().coerceIn(0, 100) else 0
                        if (pct != lastPct || now - lastReportMs >= 200L) {
                            lastPct = pct
                            lastReportMs = now
                            onProgress(readTotal, total, pct)
                        }
                    }
                }
            }
            if (readTotal <= 0L || (total > 0L && readTotal < total)) {
                throw IllegalStateException("Incomplete download ($readTotal / $total bytes)")
            }
            if (out.exists()) out.delete()
            if (!tmp.renameTo(out)) {
                tmp.copyTo(out, overwrite = true)
                tmp.delete()
            }
            onProgress(readTotal, maxOf(total, readTotal), 100)
            return out
        } catch (e: Exception) {
            tmp.delete()
            throw e
        } finally {
            conn?.disconnect()
        }
    }

    fun canInstallPackages(ctx: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || ctx.packageManager.canRequestPackageInstalls()

    /** Launches Android's system package installer for a downloaded APK (or prompts Unknown Sources permission). */
    fun installApk(ctx: Context, apkFile: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !ctx.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${ctx.packageName}"),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(permIntent)
            return false
        }
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(intent)
        return true
    }

    // ---- Lightweight JSON helpers (no org.json dependency) ----

    private fun findKeyValueStart(json: String, key: String, topLevelOnly: Boolean): Int {
        var depth = 0
        var inStr = false
        var esc = false
        var i = 0
        val n = json.length
        while (i < n) {
            val c = json[i]
            if (inStr) {
                if (esc) { esc = false }
                else if (c == '\\') { esc = true }
                else if (c == '"') { inStr = false }
                i++
                continue
            }
            when (c) {
                '{', '[' -> { depth++; i++ }
                '}', ']' -> { depth--; i++ }
                '"' -> {
                    val strEnd = findStringEnd(json, i)
                    if (strEnd < 0) return -1
                    val found = json.substring(i + 1, strEnd)
                    i = strEnd + 1
                    while (i < n && json[i].isWhitespace()) i++
                    if (i < n && json[i] == ':') {
                        i++
                        while (i < n && json[i].isWhitespace()) i++
                        if (found == key && (!topLevelOnly || depth == 1)) return i
                    }
                }
                else -> i++
            }
        }
        return -1
    }

    private fun extractTopLevelString(json: String, key: String): String? {
        val vStart = findKeyValueStart(json, key, topLevelOnly = true)
        if (vStart < 0 || vStart >= json.length || json[vStart] != '"') return null
        val vEnd = findStringEnd(json, vStart)
        if (vEnd < 0) return null
        return unescapeJsonString(json.substring(vStart + 1, vEnd))
    }

    private fun extractTopLevelLong(json: String, key: String): Long? {
        val vStart = findKeyValueStart(json, key, topLevelOnly = true)
        if (vStart < 0 || vStart >= json.length) return null
        var i = vStart
        while (i < json.length && json[i].isDigit()) i++
        if (i == vStart) return null
        return json.substring(vStart, i).toLongOrNull()
    }

    private fun findStringEnd(s: String, openQuote: Int): Int {
        var i = openQuote + 1
        var esc = false
        while (i < s.length) {
            val c = s[i]
            if (esc) esc = false
            else if (c == '\\') esc = true
            else if (c == '"') return i
            i++
        }
        return -1
    }

    private fun extractBracketBlock(s: String, start: Int, open: Char, close: Char): String? {
        if (start < 0 || start >= s.length || s[start] != open) return null
        var depth = 0
        var inStr = false
        var esc = false
        for (i in start until s.length) {
            val c = s[i]
            if (inStr) {
                if (esc) esc = false
                else if (c == '\\') esc = true
                else if (c == '"') inStr = false
                continue
            }
            when (c) {
                '"' -> inStr = true
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) return s.substring(start, i + 1)
                }
            }
        }
        return null
    }

    private fun unescapeJsonString(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (val nxt = raw[i + 1]) {
                    '"', '\\', '/' -> { sb.append(nxt); i += 2 }
                    'n' -> { sb.append('\n'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'b' -> { sb.append('\b'); i += 2 }
                    'u' -> if (i + 5 < raw.length) {
                        val code = raw.substring(i + 2, i + 6).toIntOrNull(16)
                        if (code != null) { sb.append(code.toChar()); i += 6 }
                        else { sb.append(c); i++ }
                    } else { sb.append(c); i++ }
                    else -> { sb.append(nxt); i += 2 }
                }
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }
}
