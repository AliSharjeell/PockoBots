package dev.pocket.agent

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * GitHub Releases updater and one-click Mobile Use sideloader.
 *
 * Fetches https://api.github.com/repos/AliSharjeell/PockoBots/releases/latest,
 * selects the matching Standard or Mobile Use APK asset, verifies SHA-256 when
 * listed in the release notes, and hands the APK to Android's package installer.
 */
object AppUpdater {
    const val REPO = "AliSharjeell/PockoBots"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_PAGE_URL = "https://github.com/$REPO/releases/latest"
    const val PREFS = "app-updates"
    const val KEY_LAST_CHECK = "last-check"
    const val KEY_DISMISSED_TAG = "dismissed-tag"
    private const val AUTO_CHECK_INTERVAL_MS = 12L * 60L * 60L * 1000L

    data class ApkAsset(
        val name: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val expectedSha256: String
    )

    data class ReleaseInfo(
        val tagName: String,
        val title: String,
        val notes: String,
        val htmlUrl: String,
        val standardAsset: ApkAsset?,
        val mobileUseAsset: ApkAsset?
    ) {
        fun assetFor(mobileUse: Boolean): ApkAsset? = if (mobileUse) mobileUseAsset else standardAsset
    }

    fun interface ProgressListener {
        fun onProgress(downloadedBytes: Long, totalBytes: Long)
    }

    /** True when this APK includes the Mobile Use Artemis accessibility service. */
    @JvmStatic
    fun isMobileUseBuild(context: Context): Boolean {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SERVICES)
            val services = info.services ?: return false
            services.any { it.name.contains("ArtemisAccessibilityService") }
        } catch (error: Exception) {
            false
        }
    }

    /** Human-readable current edition name. */
    @JvmStatic
    fun editionName(context: Context): String = if (isMobileUseBuild(context)) "Mobile Use" else "Standard"

    /** Current installed versionName (e.g. "0.2"). */
    @JvmStatic
    fun currentVersion(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0"
        } catch (error: Exception) {
            "0.0"
        }
    }

    /** True when enough time has passed since the last automatic update check. */
    @JvmStatic
    fun shouldAutoCheck(context: Context): Boolean {
        val last = context.getSharedPreferences(PREFS, 0).getLong(KEY_LAST_CHECK, 0L)
        return System.currentTimeMillis() - last >= AUTO_CHECK_INTERVAL_MS
    }

    @JvmStatic
    fun markChecked(context: Context) {
        context.getSharedPreferences(PREFS, 0).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()
    }

    @JvmStatic
    fun isTagDismissed(context: Context, tag: String): Boolean {
        return context.getSharedPreferences(PREFS, 0).getString(KEY_DISMISSED_TAG, "") == tag
    }

    @JvmStatic
    fun dismissTag(context: Context, tag: String) {
        context.getSharedPreferences(PREFS, 0).edit().putString(KEY_DISMISSED_TAG, tag).apply()
    }

    /** Compares semver-like version strings ("0.2", "v0.3.0", "v0.2.1-beta"). */
    @JvmStatic
    fun isNewerVersion(current: String, latest: String): Boolean {
        val a = parseVersionParts(current)
        val b = parseVersionParts(latest)
        val len = maxOf(a.size, b.size)
        for (i in 0 until len) {
            val av = if (i < a.size) a[i] else 0
            val bv = if (i < b.size) b[i] else 0
            if (bv > av) return true
            if (bv < av) return false
        }
        return false
    }

    private fun parseVersionParts(raw: String): IntArray {
        val clean = raw.trim().removePrefix("v").removePrefix("V").substringBefore("-")
        if (clean.isEmpty()) return intArrayOf(0)
        return clean.split(".").map { it.toIntOrNull() ?: 0 }.toIntArray()
    }

    /** Extracts a 64-hex SHA-256 for [fileName] from release notes if present. */
    @JvmStatic
    fun extractSha256(notes: String, fileName: String): String {
        if (notes.isEmpty() || fileName.isEmpty()) return ""
        val escaped = Regex.escape(fileName)
        // Matches either "<sha256>  filename" or "filename ... <sha256>" on the same line.
        val before = Regex("([0-9a-fA-F]{64})[^\\r\\n]*$escaped").find(notes)?.groupValues?.getOrNull(1)
        if (!before.isNullOrEmpty()) return before.lowercase(Locale.US)
        val after = Regex("$escaped[^\\r\\n]*?([0-9a-fA-F]{64})").find(notes)?.groupValues?.getOrNull(1)
        return after?.lowercase(Locale.US) ?: ""
    }

    /** Restricts APK downloads to official GitHub HTTPS release hosts. */
    @JvmStatic
    fun isAllowedDownloadUrl(rawUrl: String): Boolean {
        return try {
            val url = URL(rawUrl)
            if (url.protocol.lowercase(Locale.US) != "https") return false
            val host = url.host.lowercase(Locale.US)
            host == "github.com" ||
                host == "objects.githubusercontent.com" ||
                host == "release-assets.githubusercontent.com" ||
                host.endsWith(".githubusercontent.com")
        } catch (error: Exception) {
            false
        }
    }

    /** Raw asset metadata independent of org.json so selection logic can be JVM unit-tested. */
    data class RawAsset(val name: String, val downloadUrl: String, val sizeBytes: Long)

    /** Picks the Standard and Mobile Use APK assets from a list of release assets. */
    @JvmStatic
    fun selectAssets(rawAssets: List<RawAsset>, notes: String): Pair<ApkAsset?, ApkAsset?> {
        var standard: ApkAsset? = null
        var mobileUse: ApkAsset? = null
        for (item in rawAssets) {
            val name = item.name.trim()
            if (!name.lowercase(Locale.US).endsWith(".apk")) continue
            val url = item.downloadUrl.trim()
            if (!isAllowedDownloadUrl(url)) continue
            val asset = ApkAsset(name, url, item.sizeBytes, extractSha256(notes, name))
            if (name.lowercase(Locale.US).contains("mobileuse")) {
                if (mobileUse == null) mobileUse = asset
            } else {
                if (standard == null) standard = asset
            }
        }
        return Pair(standard, mobileUse)
    }

    /** Parses GitHub's `/releases/latest` JSON payload into [ReleaseInfo]. */
    @JvmStatic
    fun parseRelease(jsonText: String): ReleaseInfo {
        val root = JSONObject(jsonText)
        val tag = root.optString("tag_name", "").trim()
        val title = root.optString("name", tag).trim().ifEmpty { tag }
        val notes = root.optString("body", "").trim()
        val htmlUrl = root.optString("html_url", RELEASES_PAGE_URL).trim().ifEmpty { RELEASES_PAGE_URL }
        val assets = root.optJSONArray("assets") ?: JSONArray()
        val rawAssets = ArrayList<RawAsset>(assets.length())
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            rawAssets.add(RawAsset(item.optString("name", ""), item.optString("browser_download_url", ""), item.optLong("size", -1L)))
        }
        val (standard, mobileUse) = selectAssets(rawAssets, notes)
        return ReleaseInfo(tag, title, notes, htmlUrl, standard, mobileUse)
    }

    /** Fetches the latest published GitHub release synchronously (call on background thread). */
    @JvmStatic
    fun fetchLatestRelease(): ReleaseInfo {
        val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "PockoBots-Android")
        }
        try {
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IllegalStateException("GitHub Releases returned HTTP $code")
            }
            return parseRelease(body)
        } finally {
            conn.disconnect()
        }
    }

    /** Downloads [asset] into `cacheDir/updates/`, verifying SHA-256 if available. */
    @JvmStatic
    fun downloadApk(
        context: Context,
        asset: ApkAsset,
        cancelled: AtomicBoolean,
        progress: ProgressListener?
    ): File {
        if (!isAllowedDownloadUrl(asset.downloadUrl)) {
            throw IllegalArgumentException("Untrusted download URL")
        }
        val updatesDir = File(context.cacheDir, "updates")
        updatesDir.mkdirs()
        // Remove older cached APKs so storage does not accumulate across updates.
        updatesDir.listFiles()?.forEach { old -> try { old.delete() } catch (ignored: Exception) {} }
        val safeName = asset.name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dest = File(updatesDir, safeName)
        var currentUrl = asset.downloadUrl
        var redirects = 0
        var conn: HttpURLConnection? = null
        while (redirects < 6) {
            if (!isAllowedDownloadUrl(currentUrl)) throw SecurityException("Redirected to untrusted host")
            val next = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20000
                readTimeout = 30000
                setRequestProperty("User-Agent", "PockoBots-Android")
            }
            val code = next.responseCode
            if (code in 301..303 || code == 307 || code == 308) {
                val location = next.getHeaderField("Location") ?: ""
                next.disconnect()
                if (location.isEmpty()) throw IllegalStateException("Empty redirect location")
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
                continue
            }
            conn = next
            break
        }
        val active = conn ?: throw IllegalStateException("Too many redirects downloading APK")
        try {
            val code = active.responseCode
            if (code !in 200..299) throw IllegalStateException("Download failed (HTTP $code)")
            val total = if (active.contentLengthLong > 0) active.contentLengthLong else asset.sizeBytes
            val digest = MessageDigest.getInstance("SHA-256")
            var downloaded = 0L
            var lastEmit = 0L
            active.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    val buffer = ByteArray(32768)
                    while (true) {
                        if (cancelled.get()) {
                            dest.delete()
                            throw InterruptedException("Download cancelled")
                        }
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read
                        val now = System.currentTimeMillis()
                        if (now - lastEmit >= 120 || (total > 0 && downloaded >= total)) {
                            lastEmit = now
                            progress?.onProgress(downloaded, total)
                        }
                    }
                }
            }
            if (asset.expectedSha256.isNotEmpty()) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(asset.expectedSha256, ignoreCase = true)) {
                    dest.delete()
                    throw SecurityException("APK checksum mismatch. Download aborted for safety.")
                }
            }
            return dest
        } finally {
            active.disconnect()
        }
    }

    /** True if PockoBots is allowed to launch Android's package installer for sideloading. */
    @JvmStatic
    fun canInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= 26) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    /** Settings intent to grant "Install unknown apps" permission for PockoBots. */
    @JvmStatic
    fun unknownSourcesIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName)
        )
    }

    /** Launches Android's package installer for a downloaded APK via FileProvider. */
    @JvmStatic
    fun installApk(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    /** Formats bytes into a concise MB string. */
    @JvmStatic
    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return ""
        val mb = bytes.toDouble() / (1024.0 * 1024.0)
        return String.format(Locale.US, "%.1f MB", mb)
    }
}
