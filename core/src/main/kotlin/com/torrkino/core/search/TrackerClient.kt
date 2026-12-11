package com.torrkino.core.search

import com.torrkino.core.util.tr
import com.torrkino.core.config.FieldRule
import com.torrkino.core.config.TrackerDefinition
import com.torrkino.core.net.ChallengeSolver
import com.torrkino.core.net.PersistentCookieJar
import com.torrkino.core.net.BlockPageException
import com.torrkino.core.net.NetErrors
import com.torrkino.core.net.stubPageHost
import com.torrkino.core.net.await
import com.torrkino.core.release.ReleaseParser
import com.torrkino.core.util.parseIntLoose
import com.torrkino.core.util.parseSize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import java.io.IOException
import java.net.URLEncoder
import java.nio.charset.Charset

/** Языки трекеров, на которых озвучка без пометки — на языке трекера (а не оригинальная). */
private val NATIVE_LANGUAGES = setOf("ru", "uk")

/**
 * Работа с одним трекером по его описанию из trackers.json: поиск, вход, получение торрента.
 */
class TrackerClient(
    val def: TrackerDefinition,
    private val http: OkHttpClient,
    private val cookieJar: PersistentCookieJar,
    private val parser: () -> ReleaseParser,
    private val credentials: () -> Credentials?,
    /** Встроенный браузер для проверки Cloudflare. null — проверку пройти нечем. */
    private val solver: ChallengeSolver? = null,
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

    /**
     * Запрос с перебором зеркал. Зеркало пропускается, если не отвечает, перегружено (429, 5xx)
     * или показывает проверку браузера. Если проверку показали все — её проходит встроенный браузер.
     */
    private suspend fun fetchWithMirrors(build: (base: String) -> Request): Page {
        var lastError: Exception? = null
        var challenged: Pair<String, Request>? = null
        val mirrors = mirrorsInOrder()
        // Ошибки сети (а не ответы сайта): по ним видно, не заблокирован ли сайт оператором
        val networkErrors = ArrayList<IOException>()
        for (base in mirrors) {
            try {
                val request = build(base)
                val page = fetch(request)
                // Адрес без шифрования: оператор мог отдать свою заглушку вместо сайта
                if (!request.url.isHttps) {
                    stubPageHost(page.url, page.finalUrl, String(page.bytes, charset), def.mirrors)?.let { throw BlockPageException(it) }
                }
                if (isCloudflareChallenge(page)) {
                    if (challenged == null) challenged = base to request
                    lastError = IOException(tr("проверка браузера Cloudflare", "перевірка браузера Cloudflare"))
                    continue
                }
                if (page.code >= 500 || page.code == 429 || page.code == 403 && page.bytes.size < 512) {
                    lastError = IOException(if (page.code == 429) tr("сайт перегружен, HTTP 429", "сайт перевантажений, HTTP 429") else "HTTP ${page.code}")
                    continue
                }
                activeMirror = base
                return page
            } catch (e: IOException) {
                lastError = e
                networkErrors += e
            }
        }
        challenged?.let { (base, request) ->
            val page = passChallenge(request) ?: throw CloudflareChallengeException(def.name, def.login != null)
            activeMirror = base
            return page
        }
        val prefix = "${def.name}: " + tr("сайт недоступен", "сайт недоступний")
        if (networkErrors.size == mirrors.size && networkErrors.isNotEmpty()) {
            // Ни одно зеркало не открылось: объясняем причину (например, блокировку оператором)
            val main = networkErrors.firstOrNull { NetErrors.classify(it).looksBlocked } ?: networkErrors.first()
            throw UserFacingException("$prefix — ${NetErrors.explain(main)}", main)
        }
        throw UserFacingException("$prefix (${lastError?.message ?: tr("нет ответа", "немає відповіді")})", lastError)
    }

    /**
     * Проверка браузера: GET-страницу отдаёт сам браузер; для POST (вход) браузер открывает тот же адрес,
     * получает cookie проверки, и запрос повторяется уже без браузера.
     */
    private suspend fun passChallenge(request: Request): Page? {
        val s = solver ?: return null
        val url = request.url.toString()
        val browserPage = s.solve(url) ?: return null
        if (request.method == "GET" && !isJson) {
            return Page(url, browserPage.url, 200, browserPage.html.toByteArray(charset), "text/html")
        }
        val again = try {
            fetch(request)
        } catch (e: IOException) {
            return null
        }
        return again.takeUnless { isCloudflareChallenge(it) }
    }

    private fun parseHtml(page: Page): Document = Jsoup.parse(page.bytes.inputStream(), charset.name(), page.finalUrl)

    /** Страница проверки браузера Cloudflare вместо сайта. */
    private fun isCloudflareChallenge(page: Page): Boolean =
        (page.code == 403 || page.code == 503) &&
            String(page.bytes, Charsets.UTF_8).let { it.contains("Just a moment") || it.contains("cf-chl") || it.contains("challenge-platform") }

    private val isJson: Boolean = def.search.type.equals("json", ignoreCase = true)

    private val queryCharset: Charset =
        def.search.queryEncoding?.let { runCatching { Charset.forName(it) }.getOrNull() } ?: charset

    private fun encodeQuery(query: String): String {
        val enc = URLEncoder.encode(query, queryCharset.name())
        return if (def.search.queryStyle == "path") enc.replace("+", "%20") else enc
    }

    private fun jsonEscape(v: String): String = JsonPrimitive(v).toString().removeSurrounding("\"")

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
        val sd = def.search
        val page = fetchWithMirrors { base ->
            val b = Request.Builder().url(absolute(base, sd.path.replace("{query}", encodeQuery(query))))
            if (sd.method.equals("POST", ignoreCase = true)) {
                val json = sd.contentType.contains("json", ignoreCase = true)
                val q = if (json) jsonEscape(query) else URLEncoder.encode(query, queryCharset.name())
                b.post((sd.body ?: "").replace("{query}", q).toRequestBody(sd.contentType.toMediaTypeOrNull()))
            } else {
                b.get()
            }
            b.build()
        }
        if (isJson) {
            if (page.code !in 200..299) throw UserFacingException("${def.name}: " + tr("сайт ответил ошибкой", "сайт відповів помилкою") + " ${page.code}")
            return parseJsonResults(String(page.bytes, charset))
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
    fun parseResults(doc: Document): List<TorrentResult> = parseRows(doc, def.search.rows)

    /**
     * Строки раздач внутри любого элемента страницы (например, одной таблицы на странице «Топ»)
     * по правилам полей этого трекера.
     */
    fun parseRows(root: Element, rowsSelector: String): List<TorrentResult> {
        val base = (root.ownerDocument()?.location() ?: root.baseUri()).toHttpUrlOrNull()
        return root.select(rowsSelector).mapNotNull { row ->
            buildResult(base) { rule -> rule?.let { applyRule(rawFromHtml(row, it), it) } }
        }
    }

    /** Открыть страницу сайта (путь от корня или полный адрес) с перебором зеркал. */
    suspend fun fetchDocument(pathOrUrl: String): Document {
        val page = fetchWithMirrors { base ->
            Request.Builder().url(if (pathOrUrl.startsWith("http")) pathOrUrl else absolute(base, pathOrUrl)).get().build()
        }
        if (page.code !in 200..299) throw UserFacingException("${def.name}: " + tr("сайт ответил ошибкой", "сайт відповів помилкою") + " ${page.code}")
        return parseHtml(page)
    }

    /** Разбор ответа API (search.type = "json"). Открыт для тестов. */
    fun parseJsonResults(text: String): List<TorrentResult> {
        val root = try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw UserFacingException("${def.name}: " + tr("сайт вернул неожиданный ответ", "сайт повернув неочікувану відповідь"), e)
        }
        val rows = jsonAt(root, def.search.rows) as? JsonArray ?: return emptyList()
        val base = "$activeMirror/".toHttpUrlOrNull()
        return rows.mapNotNull { row ->
            buildResult(base) { rule -> rule?.let { applyRule(jsonText(jsonAt(row, it.selector)), it) } }
        }
    }

    private fun buildResult(base: HttpUrl?, get: (FieldRule?) -> String?): TorrentResult? {
        val f = def.search.fields
        val title = get(f.title)?.replace(Regex("\\s+"), " ") ?: return null
        val category = get(f.category)
        val sources = get(f.source)
        val source = sources?.substringBefore(',')?.trim()?.takeIf { it.isNotEmpty() }
        val extra = get(f.extra)
        var info = parser().parse(
            if (extra != null) "$title $extra" else title,
            category,
            // У сборника — трекер раздачи, у самого трекера — его id (toloka → украинская озвучка)
            tracker = sources ?: def.id,
            // На русскоязычных трекерах озвучка без пометки языка — русская, на украинских — украинская
            unmarkedVoiceLanguage = def.language.takeIf { it == "ru" || it == "uk" },
        )
        // Зарубежные трекеры: если озвучка не указана, это оригинальная дорожка
        if (def.language !in NATIVE_LANGUAGES && info.voiceIds.isEmpty()) info = info.copy(voiceIds = setOf("original"))
        val r = TorrentResult(
            trackerId = def.id,
            trackerName = if (source != null) "${def.name}: $source" else def.name,
            title = title,
            detailsUrl = toUrl(base, get(f.details)),
            magnet = get(f.magnet)?.takeIf { it.startsWith("magnet:", ignoreCase = true) },
            torrentUrl = toUrl(base, get(f.torrentUrl)),
            sizeBytes = parseSize(get(f.size)),
            seeders = parseIntLoose(get(f.seeders)),
            leechers = parseIntLoose(get(f.leechers)),
            date = get(f.date),
            category = category,
            info = info,
        )
        // Строка-заглушка некоторых API («ничего не найдено» с нулевым хешем)
        if (r.infoHash?.all { it == '0' } == true) return null
        return r
    }

    private fun rawFromHtml(row: Element, rule: FieldRule): String? {
        val el = if (rule.selector.isNullOrBlank()) row else row.selectFirst(rule.selector) ?: return null
        return when (val a = rule.attr) {
            null, "", "text" -> el.text()
            "ownText" -> el.ownText()
            "html" -> el.html()
            else -> el.attr(a)
        }
    }

    /** Общая обработка значения: regex и format из правила. */
    private fun applyRule(raw: String?, rule: FieldRule): String? {
        var v = raw?.replace(' ', ' ')?.trim() ?: return null
        if (v.isEmpty()) return null
        if (!rule.regex.isNullOrBlank()) {
            val m = Regex(rule.regex, RegexOption.IGNORE_CASE).find(v) ?: return null
            v = m.groupValues.getOrNull(1)?.takeIf { it.isNotEmpty() } ?: m.value
        }
        if (!rule.format.isNullOrBlank()) v = rule.format.replace("{value}", v)
        return v.trim().ifEmpty { null }
    }

    private fun toUrl(base: HttpUrl?, v: String?): String? {
        if (v == null) return null
        if (v.startsWith("magnet:", ignoreCase = true)) return v
        val b = base ?: "$activeMirror/".toHttpUrlOrNull()
        return b?.resolve(v)?.toString() ?: v
    }

    /** Значение по пути "a.b.0.c"; пустой путь — сам элемент. */
    private fun jsonAt(el: JsonElement?, path: String?): JsonElement? {
        var cur = el ?: return null
        if (path.isNullOrBlank()) return cur
        for (part in path.split('.')) {
            cur = when (cur) {
                is JsonObject -> cur[part] ?: return null
                is JsonArray -> part.toIntOrNull()?.let { cur.getOrNull(it) } ?: return null
                else -> return null
            }
        }
        return cur
    }

    private fun jsonText(el: JsonElement?): String? = when (el) {
        null, JsonNull -> null
        is JsonPrimitive -> el.contentOrNull
        is JsonArray -> el.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(", ").ifEmpty { null }
        is JsonObject -> el.toString()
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
        } catch (e: CloudflareChallengeException) {
            return LoginResult.Failure(tr("сайт просит пройти проверку браузера — войдите через встроенный браузер", "сайт просить пройти перевірку браузера — увійдіть через вбудований браузер"), needsBrowser = true)
        } catch (e: UserFacingException) {
            return LoginResult.Failure(e.message ?: tr("сайт недоступен", "сайт недоступний"))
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
                tr(
                    "сайт просит ввести капчу. Войдите один раз на сайт с телефона или ПК, подождите и попробуйте снова.",
                    "сайт просить ввести капчу. Увійдіть один раз на сайт з телефона або ПК, зачекайте й спробуйте знову.",
                ),
            )
        }
        val err = ld.errorSelector?.let { doc.selectFirst(it)?.text()?.trim() }?.takeIf { it.isNotEmpty() }
        return LoginResult.Failure(err ?: tr("неверный логин или пароль", "неправильний логін або пароль"))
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
        throw UserFacingException("${def.name}: " + tr("не удалось получить ссылку на торрент", "не вдалося отримати посилання на торент"))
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
        throw UserFacingException("${def.name}: " + tr("не удалось скачать .torrent-файл (проверьте вход в настройках)", "не вдалося завантажити .torrent-файл (перевірте вхід у налаштуваннях)"))
    }

    /** Для тестов: адрес текущего зеркала. */
    internal fun mirror(): HttpUrl? = activeMirror.toHttpUrlOrNull()
}
