package com.torrkino.core.search

import com.torrkino.core.config.FieldRule
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.await
import com.torrkino.core.release.ReleaseParser
import com.torrkino.core.util.parseIntLoose
import com.torrkino.core.util.parseSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.Charset

/**
 * Работа с одним трекером по его описанию из trackers.json: поиск, вход, получение торрента.
 */
class TrackerClient(
    val def: TrackerDefinition,
    private val http: OkHttpClient,
    private val cookieJar: PersistentCookieJar,
    private val parser: () -> ReleaseParser,
    private val credentials: () -> Credentials?,
) {
    private val charset: Charset = runCatching { Charset.forName(def.encoding) }.getOrDefault(Charsets.UTF_8)

    /** Зеркало, которое ответило последним. С него и начинаем. */
    @Volatile
    private var activeMirror: String = def.mirrors.first().trimEnd('/')

    private fun mirrorsInOrder(): List<String> {
        val all = def.mirrors.map { it.trimEnd('/') }
        return listOf(activeMirror) + all.filter { it != activeMirror }
    }

    private class Page(val url: String, val finalUrl: String, val code: Int, val bytes: ByteArray, val contentType: String?)

    private suspend fun fetch(request: Request): Page = withContext(Dispatchers.IO) {
        http.newCall(request).await().use { r ->
            Page(
                url = request.url.toString(),
                finalUrl = r.request.url.toString(),
                code = r.code,
                bytes = r.body?.bytes() ?: ByteArray(0),
                contentType = r.header("Content-Type"),
            )
        }
    }

    /** Запрос с перебором зеркал. pathOrUrl — путь от корня сайта или полный адрес. */
    private suspend fun fetchWithMirrors(build: (base: String) -> Request): Page {
        var lastError: Exception? = null
        for (base in mirrorsInOrder()) {
            try {
                val page = fetch(build(base))
                if (isCloudflareChallenge(page)) {
                    lastError = IOException("сайт включил проверку браузера Cloudflare, попробуйте позже")
                    continue
                }
                if (page.code >= 500 || page.code == 403 && page.bytes.size < 512) {
                    lastError = IOException("HTTP ${page.code}")
                    continue
                }
                activeMirror = base
                return page
            } catch (e: IOException) {
                lastError = e
            }
        }
        throw UserFacingException("${def.name}: сайт недоступен (${lastError?.message ?: "нет ответа"})", lastError)
    }

    private fun parseHtml(page: Page): Document = Jsoup.parse(page.bytes.inputStream(), charset.name(), page.finalUrl)

    /** Страница проверки браузера Cloudflare вместо сайта. */
    private fun isCloudflareChallenge(page: Page): Boolean =
        (page.code == 403 || page.code == 503) &&
            String(page.bytes, Charsets.UTF_8).let { it.contains("Just a moment") || it.contains("cf-chl") || it.contains("challenge-platform") }

    private val queryCharset: Charset =
        def.search.queryEncoding?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: charset

    private fun encodeQuery(query: String): String {
        val enc = URLEncoder.encode(query, queryCharset.name())
        return if (def.search.queryStyle == "path") enc.replace("+", "%20") else enc
    }

    private fun absolute(base: String, path: String): String =
        if (path.startsWith("http://") || path.startsWith("https://")) path else base + (if (path.startsWith("/")) path else "/$path")

    // ---------------------------------------------------------------- поиск

    suspend fun search(query: String): List<TorrentResult> {
        if (def.requiresLogin && credentials() == null && !hasSession()) throw LoginRequiredException(def.name)
        val first = searchOnce(query)
        if (first != null) return first
        // Сессия истекла — входим заново и повторяем один раз.
        val creds = credentials() ?: throw LoginRequiredException(def.name)
        when (val r = login(creds)) {
            is LoginResult.Failure -> throw UserFacingException("${def.name}: ${r.message}")
            LoginResult.Success -> {}
        }
        return searchOnce(query) ?: throw LoginRequiredException(def.name)
    }

    /** null — трекер просит войти. */
    private suspend fun searchOnce(query: String): List<TorrentResult>? {
        val page = fetchWithMirrors { base ->
            Request.Builder().url(absolute(base, def.search.path.replace("{query}", encodeQuery(query)))).get().build()
        }
        val doc = parseHtml(page)
        if (looksLikeLoginPage(doc, page)) return null
        return parseResults(doc)
    }

    private fun looksLikeLoginPage(doc: Document, page: Page): Boolean {
        val sel = def.search.loginRequiredSelector
        if (!sel.isNullOrBlank() && doc.selectFirst(sel) != null) return true
        val loginPath = def.login?.path ?: return false
        return page.finalUrl.contains(loginPath) && !page.url.contains(loginPath)
    }

    /** Разбор страницы результатов. Открыт для тестов на сохранённых страницах. */
    fun parseResults(doc: Document): List<TorrentResult> {
        val f = def.search.fields
        val p = parser()
        return doc.select(def.search.rows).mapNotNull { row ->
            val title = extract(row, f.title)?.replace(Regex("\\s+"), " ") ?: return@mapNotNull null
            val category = extract(row, f.category)
            TorrentResult(
                trackerId = def.id,
                trackerName = def.name,
                title = title,
                detailsUrl = extractUrl(row, f.details),
                magnet = extract(row, f.magnet)?.takeIf { it.startsWith("magnet:", ignoreCase = true) },
                torrentUrl = extractUrl(row, f.torrentUrl),
                sizeBytes = parseSize(extract(row, f.size)),
                seeders = parseIntLoose(extract(row, f.seeders)),
                leechers = parseIntLoose(extract(row, f.leechers)),
                date = extract(row, f.date),
                category = category,
                info = p.parse(title, category),
            )
        }
    }

    private fun extract(row: Element, rule: FieldRule?): String? {
        if (rule == null) return null
        val el = if (rule.selector.isNullOrBlank()) row else row.selectFirst(rule.selector) ?: return null
        var v = when (val a = rule.attr) {
            null, "", "text" -> el.text()
            "ownText" -> el.ownText()
            "html" -> el.html()
            else -> el.attr(a)
        }
        v = v.replace(' ', ' ').trim()
        if (!rule.regex.isNullOrBlank()) {
            val m = Regex(rule.regex, RegexOption.IGNORE_CASE).find(v) ?: return null
            v = m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: m.value
        }
        if (!rule.format.isNullOrBlank()) v = rule.format.replace("{value}", v)
        return v.trim().ifEmpty { null }
    }

    private fun extractUrl(row: Element, rule: FieldRule?): String? {
        val v = extract(row, rule) ?: return null
        if (v.startsWith("magnet:", ignoreCase = true)) return v
        val base = row.ownerDocument()?.location()?.toHttpUrlOrNull() ?: "$activeMirror/".toHttpUrlOrNull()
        return base?.resolve(v)?.toString() ?: v
    }

    // ---------------------------------------------------------------- вход

    fun hasSession(): Boolean {
        val cookie = def.login?.successCookie ?: return false
        return def.mirrors.any { m -> "${m.trimEnd('/')}/".toHttpUrlOrNull()?.let { cookieJar.has(it, cookie) } == true }
    }

    fun logout() {
        def.mirrors.forEach { m -> m.toHttpUrlOrNull()?.host?.let { cookieJar.clearFor(it) } }
    }

    suspend fun login(creds: Credentials): LoginResult {
        val ld = def.login ?: return LoginResult.Success
        val page = try {
            fetchWithMirrors { base ->
                val form = FormBody.Builder(charset)
                ld.fields.forEach { (k, v) ->
                    form.add(k, v.replace("{username}", creds.username).replace("{password}", creds.password))
                }
                Request.Builder().url(absolute(base, ld.path)).post(form.build())
                    .header("Referer", absolute(base, ld.path))
                    .build()
            }
        } catch (e: UserFacingException) {
            return LoginResult.Failure(e.message ?: "сайт недоступен")
        }
        val doc = parseHtml(page)
        val byCookie = ld.successCookie?.let { name ->
            "$activeMirror/".toHttpUrlOrNull()?.let { cookieJar.has(it, name) } == true
        }
        val bySelector = ld.successSelector?.let { doc.selectFirst(it) != null }
        val ok = when {
            byCookie == null && bySelector == null -> page.code in 200..399
            else -> byCookie == true || bySelector == true
        }
        if (ok) return LoginResult.Success
        if (!ld.captchaSelector.isNullOrBlank() && doc.selectFirst(ld.captchaSelector) != null) {
            return LoginResult.Failure(
                "сайт просит ввести капчу. Войдите один раз на сайт с телефона или ПК, подождите и попробуйте снова.",
            )
        }
        val err = ld.errorSelector?.let { doc.selectFirst(it)?.text()?.trim() }?.takeIf { it.isNotEmpty() }
        return LoginResult.Failure(err ?: "неверный логин или пароль")
    }

    // ---------------------------------------------------------------- получение торрента

    /** Получить то, что можно отдать движку: magnet или содержимое .torrent. */
    suspend fun resolve(result: TorrentResult): PlaySource {
        val rd = def.resolve
        val torrentUrl = result.torrentUrl
        if (rd?.preferTorrentFile == true && torrentUrl != null && (credentials() != null || !def.requiresLogin)) {
            try {
                return PlaySource.TorrentFile(downloadTorrent(torrentUrl), "${def.id}.torrent")
            } catch (e: UserFacingException) {
                // попробуем magnet ниже
            }
        }
        result.magnet?.let { return PlaySource.Magnet(it) }
        var pageError: Exception? = null
        if (rd != null && (rd.magnetSelector != null || rd.hashRegex != null)) {
            try {
                findMagnetOnPage(result)?.let { return PlaySource.Magnet(withDisplayName(it, result.title)) }
            } catch (e: Exception) {
                pageError = e
            }
        }
        val url = result.torrentUrl
        if (url != null && (rd == null || rd.allowTorrentDownload)) {
            return PlaySource.TorrentFile(downloadTorrent(url), "${def.id}.torrent")
        }
        if (pageError is UserFacingException) throw pageError
        throw UserFacingException("${def.name}: не удалось получить ссылку на торрент")
    }

    private fun withDisplayName(magnetOrHash: String, title: String): String {
        if (magnetOrHash.startsWith("magnet:", true)) return magnetOrHash
        return "magnet:?xt=urn:btih:$magnetOrHash&dn=" + URLEncoder.encode(title.take(120), "UTF-8")
    }

    private suspend fun findMagnetOnPage(result: TorrentResult): String? {
        val rd = def.resolve ?: return null
        val details = result.detailsUrl
        val target: String = when {
            rd.pageUrl != null -> {
                var u = rd.pageUrl.replace("{value}", details ?: "")
                if (rd.idRegex != null) {
                    val id = details?.let { Regex(rd.idRegex).find(it)?.groupValues?.getOrNull(1) } ?: return null
                    u = u.replace("{id}", id)
                }
                u
            }
            details != null -> details
            else -> return null
        }
        for (attempt in 0..1) {
            val page = fetchWithMirrors { base ->
                Request.Builder().url(if (target.startsWith("http")) target else absolute(base, target)).get().build()
            }
            val doc = parseHtml(page)
            val found = if (looksLikeLoginPage(doc, page)) null else extractMagnet(doc)
            if (found != null) return found
            // Ничего не нашли: возможно, истекла сессия. Входим заново и пробуем ещё раз.
            if (attempt == 0 && def.login != null && relogin()) continue
            return null
        }
        return null
    }

    /** magnet-ссылка или info-hash со страницы раздачи. Открыт для тестов. */
    fun extractMagnet(doc: Document): String? {
        val rd = def.resolve ?: return null
        rd.magnetSelector?.let { sel ->
            doc.selectFirst(sel)?.attr("href")?.takeIf { it.startsWith("magnet:", true) }?.let { return it }
        }
        rd.hashRegex?.let { rx ->
            Regex(rx, RegexOption.IGNORE_CASE).find(doc.text())?.groupValues?.getOrNull(1)
                ?.takeIf { it.length == 40 }?.let { return it.lowercase() }
        }
        return null
    }

    private suspend fun relogin(): Boolean {
        val creds = credentials() ?: return false
        return login(creds) == LoginResult.Success
    }

    private suspend fun downloadTorrent(url: String): ByteArray {
        for (attempt in 0..1) {
            val page = fetch(Request.Builder().url(url).get().header("Referer", "$activeMirror/").build())
            // .torrent — это bencode-словарь, начинается с 'd'
            if (page.code == 200 && page.bytes.isNotEmpty() && page.bytes[0] == 'd'.code.toByte()) return page.bytes
            if (attempt == 0 && def.login != null && relogin()) continue
            break
        }
        if (def.requiresLogin && credentials() == null) throw LoginRequiredException(def.name)
        throw UserFacingException("${def.name}: не удалось скачать .torrent-файл (проверьте вход в настройках)")
    }

    /** Для тестов: адрес текущего зеркала. */
    internal fun mirror(): HttpUrl? = activeMirror.toHttpUrlOrNull()
}
