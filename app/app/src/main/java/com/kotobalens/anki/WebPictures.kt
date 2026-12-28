package com.kotobalens.anki

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import com.kotobalens.video.HttpLimits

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
            val body = try {
                if (c.responseCode != 200) error("Wikimedia answered ${c.responseCode}")
                c.inputStream.use { HttpLimits.readBody(it, c.contentLengthLong, HttpLimits.MAX_SEARCH_ANSWER).toString(Charsets.UTF_8) }
            } finally { c.disconnect() }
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

    /** Only Wikimedia's own HTTPS hosts: a picture address from the search answer is never followed elsewhere. */
    fun allowedPictureUrl(url: String): Boolean = runCatching {
        val u = URL(url)
        u.protocol == "https" && (u.host == "upload.wikimedia.org" || u.host == "commons.wikimedia.org")
    }.getOrDefault(false)

    /** PNG or JPEG by their first bytes. */
    fun isPictureBytes(b: ByteArray): Boolean =
        HttpLimits.looksLikeJpeg(b) || (b.size >= 8 && b[0] == 0x89.toByte() && String(b, 1, 3, Charsets.US_ASCII) == "PNG")

    /** The picture at a Wikimedia address, with the same checks as [download]. Throws if there is anything wrong with it. */
    fun bytes(url: String): ByteArray {
        if (!allowedPictureUrl(url)) error("Not a Wikimedia picture address")
        val c = get(url)
        val bytes = try {
            if (c.responseCode != 200) error("Wikimedia answered ${c.responseCode}")
            val type = c.contentType?.lowercase() ?: ""
            if (!type.startsWith("image/jpeg") && !type.startsWith("image/png")) error("Not a JPEG or PNG picture ($type)")
            c.inputStream.use { HttpLimits.readBody(it, c.contentLengthLong, HttpLimits.MAX_WEB_PICTURE) }
        } finally { c.disconnect() }
        if (bytes.size < 500) error("The picture was empty")
        if (!isPictureBytes(bytes)) error("The picture is damaged")
        return bytes
    }

    /**
     * Downloads a picture into [into]: at most HttpLimits.MAX_WEB_PICTURE bytes (checked while reading), only an
     * image type, and only if the bytes really are a JPEG or PNG. Nothing is left behind if it fails.
     */
    suspend fun download(url: String, into: File): Result<File> = withContext(Dispatchers.IO) {
        val tmp = File(into.path + ".part")
        runCatching {
            tmp.writeBytes(bytes(url))
            if (!tmp.renameTo(into)) { tmp.copyTo(into, overwrite = true); tmp.delete() }
            into
        }.onFailure { tmp.delete() }
    }

    /** The first picture for a card's meaning, saved as webpics/web_<id>.jpg|png; the file name, or "". */
    suspend fun firstFor(meaning: String, id: Long, dir: File): String {
        val term = searchTerm(meaning).ifBlank { return "" }
        val f = search(term, 1).getOrNull()?.firstOrNull() ?: return ""
        val name = "web_$id." + (if (f.thumbUrl.lowercase().contains(".png")) "png" else "jpg")
        return if (download(f.thumbUrl, File(dir, name)).isSuccess) name else ""
    }
}
