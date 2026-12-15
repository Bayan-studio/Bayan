package com.bayan.studio.ui.listening

import com.bayan.studio.data.PublicAssetCache
import com.bayan.studio.data.bayanUserAgent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.HttpURLConnection
import java.net.URI

internal data class HaramainCategory(val id: String, val title: String, val count: Int?)
internal data class HaramainRow(val id: String, val title: String, val reader: String?)
internal data class HaramainPage(
    val categories: List<HaramainCategory> = emptyList(),
    val recordings: List<HaramainRow> = emptyList(),
    val parents: Set<String> = emptySet(),
    val audio: String? = null,
    val next: String? = null,
) {
    // Persist only public labels, links and stable IDs. Session cookies and form tokens stay in memory.
    fun toJson() = JSONObject().apply {
        put("categories", JSONArray(categories.map { JSONArray().put(it.id).put(it.title).put(it.count) }))
        put("recordings", JSONArray(recordings.map { JSONArray().put(it.id).put(it.title).put(it.reader) }))
        put("parents", JSONArray(parents.toList()))
        put("audio", audio)
        put("next", next)
    }

    companion object {
        fun fromJson(json: JSONObject): HaramainPage {
            val categories = json.getJSONArray("categories")
            val records = json.getJSONArray("recordings")
            val parents = json.getJSONArray("parents")
            return HaramainPage(List(categories.length()) { i ->
                val row = categories.getJSONArray(i)
                HaramainCategory(row.getString(0), row.getString(1), if (row.isNull(2)) null else row.getInt(2))
            }, List(records.length()) { i ->
                val row = records.getJSONArray(i)
                HaramainRow(row.getString(0), row.getString(1), if (row.isNull(2)) null else row.getString(2))
            }, List(parents.length(), parents::getString).toSet(), json.text("audio"), json.text("next"))
        }
    }
}

/** Each mosque has its own anonymous cookie jar, including when both directories are loaded concurrently. */
internal class HaramainWebPages(
    private val mosque: HaramainMosque,
    private val cache: PublicAssetCache,
    private val connect: (URI) -> HttpURLConnection = { it.toURL().openConnection() as HttpURLConnection },
) {
    private data class Session(val cookies: CookieManager, val titleMarker: String)
    private val selection = Mutex()
    private val requests = Semaphore(3)
    private var session: Session? = null

    suspend fun read(url: String): HaramainPage {
        val uri = URI(url)
        require(isHaramainPage(uri))
        val response = cache.rememberJson("$url#mosque-${mosque.key}", refreshable = true, validate = {
            require(it.getString("confirmedMosque") == mosque.key)
            it.getJSONArray("categories")
            it.getJSONArray("recordings")
            it.getJSONArray("parents")
        }) {
            if (!cache.isOnline()) throw IOException("اتصل بالإنترنت لتحميل أرشيف الحرم أول مرة.")
            requests.withPermit {
                val html = scopedPage(uri)
                parseHaramainPage(html, uri).toJson().put("confirmedMosque", mosque.key)
            }
        }
        return HaramainPage.fromJson(response)
    }

    private suspend fun scopedPage(uri: URI): String = withContext(Dispatchers.IO) {
        repeat(2) {
            val active = selection.withLock { session ?: selectMosque().also { session = it } }
            val html = request(active.cookies, uri)
            if (mosqueTitleMarker(html) == active.titleMarker) return@withContext html
            selection.withLock { if (session === active) session = null }
        }
        throw IOException("لم يؤكّد الناشر اختيار ${mosque.label}.")
    }

    private suspend fun selectMosque(): Session {
        val jar = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)
        val homeUri = URI("$HaramainHome/")
        val home = request(jar, homeUri)
        val token = csrfToken.find(home)?.groupValues?.get(1)
        val action = mosqueAction.find(home)?.groupValues?.get(1)?.let { URI("$HaramainHome/").resolve(it) }
        if (token == null || action != URI("$HaramainHome/change-mosque") ||
            mosqueOptions.findAll(home).none { it.groupValues[1] == mosque.key }) {
            throw IOException("تعذّر قراءة اختيار الحرم من موقع التلاوات.")
        }
        val response = request(jar, action, token)
        if (!JSONObject(response).optBoolean("status")) throw IOException("تعذّر اختيار ${mosque.label} لدى الناشر.")
        // The publisher reloads the home page after selection. Its title image identifies this session's mosque.
        val marker = mosqueTitleMarker(request(jar, homeUri)) ?: throw IOException("لم يؤكّد الناشر اختيار ${mosque.label}.")
        return Session(jar, marker)
    }

    private suspend fun request(jar: CookieManager, uri: URI, formToken: String? = null): String {
        currentCoroutineContext().ensureActive()
        val connection = connect(uri)
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 7_000
            connection.readTimeout = 10_000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", bayanUserAgent)
            jar.get(uri, emptyMap()).forEach { (name, values) ->
                if (values.isNotEmpty()) connection.setRequestProperty(name, values.joinToString("; "))
            }
            if (formToken != null) {
                val body = "mosque=${mosque.key}".toByteArray(Charsets.UTF_8)
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                connection.setRequestProperty("Referer", "$HaramainHome/")
                connection.setRequestProperty("X-Requested-With", "XMLHttpRequest")
                connection.setRequestProperty("X-CSRF-TOKEN", formToken)
                connection.outputStream.use { it.write(body) }
            }
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("تعذّر الوصول إلى تلاوات الحرمين ($code).")
            jar.put(uri, connection.headerFields)
            return connection.readListeningBytes(4 * 1024 * 1024).toString(Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }
}

private val csrfToken = Regex("""["']X-CSRF-TOKEN["']\s*:\s*["']([^"'\r\n]{1,256})["']""", RegexOption.IGNORE_CASE)
private val mosqueOptions = Regex("""\bdata-mosque\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
private val mosqueAction = Regex("""\burl\s*:\s*["']([^"']*/change-mosque)["']""", RegexOption.IGNORE_CASE)
private val mosqueTitleImage = Regex("""<img\b([^>]*\bid\s*=\s*["']mosqueTitleImage["'][^>]*)>""", RegexOption.IGNORE_CASE)
private val mosqueTitleFilename = Regex("""mosque-title-([\w-]+)\.png""", RegexOption.IGNORE_CASE)

private fun mosqueTitleMarker(html: String): String? {
    val image = mosqueTitleImage.findAll(html).singleOrNull() ?: return null
    val attributes = haramainAttributes(image.groupValues[1])
    if (attributes["id"] != "mosqueTitleImage") return null
    val source = attributes["src"] ?: return null
    val filename = runCatching { URI(source).path?.substringAfterLast('/') }.getOrNull() ?: return null
    return mosqueTitleFilename.matchEntire(filename)?.groupValues?.get(1)
}

private val haramainPath = Regex("""/(quran|prayers)(/c/([1-9][0-9]{0,17})|/([1-9][0-9]{0,17}))?""")
private val haramainAnchors = Regex("""<a\b([^>]*)>(.*?)</a\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val haramainLists = Regex("""<ul\b[^>]*\bid\s*=\s*["']recitations["'][^>]*>(.*?)</ul\s*>""",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val categoryStart = Regex("""<div\b[^>]*\bid\s*=\s*["']categories["'][^>]*>""", RegexOption.IGNORE_CASE)
private val divTag = Regex("""</?div\b[^>]*>""", RegexOption.IGNORE_CASE)
private val heading = Regex("""<h6\b[^>]*>(.*?)</h6\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val lineBreak = Regex("""<br\s*/?\s*>""", RegexOption.IGNORE_CASE)
private val small = Regex("""<small\b[^>]*>""", RegexOption.IGNORE_CASE)
private val countInLabel = Regex("""\(([\d٠-٩۰-۹]+)\)""")
private val breadcrumbs = Regex("""<ol\b[^>]*\bclass\s*=\s*["'][^"']*\bbreadcrumbs?\b[^"']*["'][^>]*>(.*?)</ol\s*>""",
    setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val audioElement = Regex("""<audio\b([^>]*)>(.*?)</audio\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
private val audioSource = Regex("""<source\b([^>]*)>""", RegexOption.IGNORE_CASE)
private val haramainAttrs = Regex("""\b([\w-]+)\s*=\s*["']([^"']*)["']""")
private val haramainTags = Regex("""<[^>]+>""")
private val htmlSpace = Regex("""[\s\p{Z}\p{Cf}]+""")
private val numericEntity = Regex("""&#(x[0-9a-fA-F]{1,6}|\d{1,7});""", RegexOption.IGNORE_CASE)

private fun isHaramainPage(uri: URI) = uri.scheme == "https" && uri.host == "tilawatalharamain.com" &&
    uri.port == -1 && uri.userInfo == null && uri.fragment == null && haramainPath.matches(uri.path)

internal fun parseHaramainPage(html: String, base: URI): HaramainPage {
    require(isHaramainPage(base))
    val section = base.path.split('/')[1]
    val isDetail = haramainPath.matchEntire(base.path)!!.groupValues[4].isNotEmpty()
    val categoryContainer = haramainCategoryMarkup(html)
    val lists = haramainLists.findAll(html).toList()
    if (!isDetail && categoryContainer == null && lists.isEmpty()) throw IOException("تعذّر قراءة قائمة التلاوات من الناشر.")
    fun idOf(attributes: String, category: Boolean): String? {
        val uri = haramainHref(attributes, base) ?: return null
        if (uri.rawQuery != null) return null
        val match = haramainPath.matchEntire(uri.path) ?: return null
        if (match.groupValues[1] != section) return null
        return match.groupValues[if (category) 3 else 4].ifEmpty { null }
    }
    val categories = if (categoryContainer == null) emptyList() else {
        haramainAnchors.findAll(categoryContainer).mapNotNull { link ->
            val id = idOf(link.groupValues[1], category = true) ?: return@mapNotNull null
            val label = link.groupValues[2]
            val countStart = small.find(label)?.range?.first ?: label.length
            val title = haramainText(label.take(countStart)).ifEmpty { return@mapNotNull null }
            val count = countInLabel.find(haramainText(label.drop(countStart)))?.groupValues?.get(1)
                ?.map { it.digitToInt() }?.joinToString("")?.toIntOrNull()
            HaramainCategory(id, title, count)
        }.distinctBy { it.id }.toList()
    }
    val recordings = lists.flatMap { list ->
        haramainAnchors.findAll(list.groupValues[1]).mapNotNull { link ->
            val id = idOf(link.groupValues[1], category = false) ?: return@mapNotNull null
            val content = heading.find(link.groupValues[2])?.groupValues?.get(1) ?: return@mapNotNull null
            val parts = lineBreak.split(content, 2)
            val title = haramainText(parts.first()).ifEmpty { return@mapNotNull null }
            val reader = parts.getOrNull(1)?.let(::haramainText)?.takeIf { it.any(Char::isLetter) }
            HaramainRow(id, title, reader)
        }.toList()
    }.distinctBy { it.id }
    val parents = if (!isDetail) emptySet() else {
        val trail = breadcrumbs.find(html)?.groupValues?.get(1) ?: throw IOException("تعذّر التحقق من صفحة التسجيل.")
        haramainAnchors.findAll(trail).mapNotNull { idOf(it.groupValues[1], category = true) }.toSet()
    }
    val audio = if (!isDetail) null else audioElement.findAll(html).firstNotNullOfOrNull { player ->
        (sequenceOf(player.groupValues[1]) + audioSource.findAll(player.groupValues[2]).map { it.groupValues[1] })
            .firstNotNullOfOrNull media@{ attributes ->
                val attrs = haramainAttributes(attributes)
                val raw = attrs["src"] ?: return@media null
                val url = runCatching { base.resolve(raw) }.getOrNull() ?: return@media null
                if (attrs["type"]?.substringBefore(';')?.trim().equals("audio/mpeg", true) || url.path.orEmpty().endsWith(".mp3", true))
                    httpsListeningUrl(url.toString()) else null
            }
    }
    val next = if (isDetail) null else haramainAnchors.findAll(html).firstNotNullOfOrNull { link ->
        val attrs = haramainAttributes(link.groupValues[1])
        if (attrs["rel"].orEmpty().split(' ').none { it.equals("next", true) }) return@firstNotNullOfOrNull null
        haramainHref(link.groupValues[1], base)?.takeIf { it.path == base.path && it != base }?.toString()
    }
    return HaramainPage(categories, recordings, parents, audio, next)
}

private fun haramainCategoryMarkup(html: String): String? {
    val start = categoryStart.find(html)?.range?.last?.plus(1) ?: return null
    var depth = 1
    for (tag in divTag.findAll(html, start)) {
        depth += if (tag.value.startsWith("</")) -1 else 1
        if (depth == 0) return html.substring(start, tag.range.first)
    }
    throw IOException("أرسل المصدر فهرسًا غير مكتمل.")
}

private fun haramainHref(attributes: String, base: URI): URI? {
    val href = haramainAttributes(attributes)["href"] ?: return null
    // URI.resolve("?page=2") drops the final path component on some Android releases.
    val resolved = runCatching {
        if (href.startsWith('?')) URI(base.toString().substringBefore('?') + href) else base.resolve(href)
    }.getOrNull() ?: return null
    return resolved.takeIf(::isHaramainPage)
}

private fun haramainAttributes(raw: String): Map<String, String> =
    haramainAttrs.findAll(raw).associate { it.groupValues[1].lowercase() to it.groupValues[2].replace("&amp;", "&") }

private fun haramainText(raw: String): String {
    val decoded = numericEntity.replace(haramainTags.replace(raw, " ")) { entity ->
        val number = entity.groupValues[1]
        val point = if (number.startsWith('x', true)) number.drop(1).toInt(16) else number.toInt()
        if (Character.isValidCodePoint(point)) String(Character.toChars(point)) else ""
    }.replace("&nbsp;", " ").replace("&amp;", "&").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
    return htmlSpace.replace(decoded, " ").trim()
}
