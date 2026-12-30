package spam.blocker.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.walker.callvalet.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Call Valet's GitHub self-updater: checks johnwalk61/call-valet's latest
 * release, downloads the fdroid release APK and hands it to the package
 * installer. Manual only (About → Check for updates); no background polling.
 */
object UpdateCheck {

    private const val LATEST_API = "https://api.github.com/repos/johnwalk61/call-valet/releases/latest"
    private const val APK_NAME = "app-fdroid-releaseNoR8.apk"

    data class Info(val version: String, val notes: String, val apkUrl: String)

    fun isNewer(remote: String, local: String = BuildConfig.VERSION_NAME): Boolean {
        fun parts(v: String) = v.trim().removePrefix("v").split(".")
            .map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
        val r = parts(remote)
        val l = parts(local)
        for (i in 0 until maxOf(r.size, l.size)) {
            val rv = r.getOrElse(i) { 0 }
            val lv = l.getOrElse(i) { 0 }
            if (rv != lv) return rv > lv
        }
        return false
    }

    suspend fun fetchLatest(): Info? = withContext(Dispatchers.IO) {
        runCatching {
            val conn = URL(LATEST_API).openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "CallValet/${BuildConfig.VERSION_NAME}")
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            val text = conn.inputStream.use { it.readBytes().decodeToString() }
            val json = JSONObject(text)
            val tag = json.optString("tag_name").trim().removePrefix("v")
            var apkUrl = ""
            val assets = json.optJSONArray("assets")
            if (assets != null) {
                for (i in 0 until assets.length()) {
                    val asset = assets.getJSONObject(i)
                    if (asset.optString("name").equals(APK_NAME, ignoreCase = true)) {
                        apkUrl = asset.optString("browser_download_url")
                        break
                    }
                }
            }
            if (tag.isBlank() || apkUrl.isBlank()) null else Info(tag, json.optString("body"), apkUrl)
        }.getOrNull()
    }

    suspend fun download(context: Context, url: String): File? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val dest = File(dir, "call-valet-update.apk")
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.setRequestProperty("User-Agent", "CallValet/${BuildConfig.VERSION_NAME}")
            conn.inputStream.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
            }
            if (dest.exists() && dest.length() > 0) dest else null
        }.getOrNull()
    }

    fun installIntent(context: Context, apk: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
