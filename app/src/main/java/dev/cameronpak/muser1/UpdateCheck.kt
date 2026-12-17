package dev.cameronpak.muser1

import android.content.Context

/**
 * Local addition: asks GitHub once a day whether a newer release of this app exists, so the owner hears of
 * an update. It only reads the public release list; it never downloads or installs anything.
 */
internal object UpdateCheck {
    private const val LATEST = "https://api.github.com/repos/Kory111111111111111111/r1-muse/releases/latest"
    private const val DAY_MS = 24 * 60 * 60 * 1000L
    private fun prefs(context: Context) = context.getSharedPreferences("update_check", Context.MODE_PRIVATE)

    /** A newer version's name, or null when this build is the newest known. */
    fun newer(context: Context): String? = prefs(context).getString("latest", null)?.takeIf { isNewer(it, BuildConfig.VERSION_NAME) }

    /** "1.10" is newer than "1.9"; anything after the dotted numbers (a build suffix) is ignored. */
    internal fun isNewer(candidate: String, current: String): Boolean {
        fun parts(v: String) = v.trimStart('v').takeWhile { it.isDigit() || it == '.' }.split('.').mapNotNull { it.toIntOrNull() }
        val a = parts(candidate); val b = parts(current)
        if (a.isEmpty()) return false
        for (i in 0 until maxOf(a.size, b.size)) { val x = a.getOrElse(i) { 0 }; val y = b.getOrElse(i) { 0 }; if (x != y) return x > y }
        return false
    }

    /** Call off the main thread. Returns the newer version's name the first time it is seen, else null. */
    fun run(context: Context): String? {
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong("checked", 0) < DAY_MS) return null
        val tag = runCatching {
            val open = (java.net.URL(LATEST).openConnection() as javax.net.ssl.HttpsURLConnection).apply {
                connectTimeout = 8000; readTimeout = 8000; setRequestProperty("Accept", "application/vnd.github+json"); setRequestProperty("User-Agent", "r1-muse-app")
            }
            try { if (open.responseCode != 200) null else org.json.JSONObject(open.inputStream.use { it.readNBytes(256 * 1024) }.toString(Charsets.UTF_8)).optString("tag_name") }
            finally { open.disconnect() }
        }.getOrNull()?.trimStart('v')?.takeIf { it.matches(Regex("[0-9][0-9.]{0,15}")) } ?: return null
        val first = p.getString("latest", null) != tag
        p.edit().putLong("checked", System.currentTimeMillis()).putString("latest", tag).apply()
        return tag.takeIf { first && isNewer(it, BuildConfig.VERSION_NAME) }
    }
}
