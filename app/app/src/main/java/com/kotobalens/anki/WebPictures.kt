package com.kotobalens.anki

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Pictures for flashcards from Wikimedia Commons: free to reuse, no key, and none of the Gemini allowance.
 * Searched by the word's English meaning, which works well for things and less well for abstract words.
 */
object WebPictures {
    private const val AGENT = "KotobaLens/2 (personal Japanese study app; github.com/NoamBH-SEC/kotoba-lens)"

    class Found(val thumbUrl: String, val title: String)

    /** "to decorate; to hang (a picture)" → "decorate". The first meaning, without "to", notes and brackets. */
    fun searchTerm(meaning: String): String = meaning.split(';', ',', '/').first()
        .replace(Regex("\\([^)]*\\)"), "").replace(Regex("^\\s*(to|a|an|the)\\s+", RegexOption.IGNORE_CASE), "")
        .trim()

    private fun get(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 10_000; readTimeout = 15_000
        setRequestProperty("User-Agent", AGENT)
    }

    /** Up to [max] pictures for [term], best match first. */
    suspend fun search(term: String, max: Int = 4): Result<List<Found>> = withContext(Dispatchers.IO) {
        runCatching {
            val q = URLEncoder.encode("$term filetype:bitmap", "UTF-8")
            val c = get("https://commons.wikimedia.org/w/api.php?action=query&format=json&generator=search" +
                "&gsrnamespace=6&gsrlimit=12&gsrsearch=$q&prop=imageinfo&iiprop=url|mime&iiurlwidth=480")
            val body = c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            if (c.responseCode != 200) error("Wikimedia answered ${c.responseCode}")
            val pages = JSONObject(body).optJSONObject("query")?.optJSONObject("pages") ?: return@runCatching emptyList()
            pages.keys().asSequence().map { pages.getJSONObject(it) }
                .sortedBy { it.optInt("index", 999) }
                .mapNotNull { p ->
                    val info = p.optJSONArray("imageinfo")?.optJSONObject(0) ?: return@mapNotNull null
                    val mime = info.optString("mime")
                    val thumb = info.optString("thumburl")
                    if (thumb.isBlank() || (mime != "image/jpeg" && mime != "image/png")) null
                    else Found(thumb, p.optString("title").removePrefix("File:"))
                }.take(max).toList()
        }
    }

    /** Downloads a picture into [into]. */
    suspend fun download(url: String, into: File): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val c = get(url)
            if (c.responseCode != 200) error("Wikimedia answered ${c.responseCode}")
            val tmp = File(into.path + ".part")
            c.inputStream.use { i -> tmp.outputStream().use { o -> i.copyTo(o) } }
            if (tmp.length() < 500) { tmp.delete(); error("The picture was empty") }
            if (!tmp.renameTo(into)) { tmp.copyTo(into, overwrite = true); tmp.delete() }
            into
        }
    }

    /** The first picture for a card's meaning, saved as webpics/web_<id>.jpg|png; the file name, or "". */
    suspend fun firstFor(meaning: String, id: Long, dir: File): String {
        val term = searchTerm(meaning).ifBlank { return "" }
        val f = search(term, 1).getOrNull()?.firstOrNull() ?: return ""
        val name = "web_$id." + (if (f.thumbUrl.lowercase().contains(".png")) "png" else "jpg")
        return if (download(f.thumbUrl, File(dir, name)).isSuccess) name else ""
    }
}
