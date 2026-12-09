package com.torrkino.core.net

/** Страница, которую открыл настоящий браузер (на ТВ — встроенный WebView). */
class BrowserPage(val url: String, val html: String)

/**
 * Проходит проверку браузера Cloudflare («Just a moment…»): открывает адрес во встроенном браузере,
 * ждёт, пока сайт пропустит, переносит cookie (cf_clearance, сессия) в общее хранилище и отдаёт страницу.
 * Дальше запросы к сайту идут уже без браузера — с этими cookie и тем же User-Agent.
 */
fun interface ChallengeSolver {
    /** null — без участия человека проверку пройти не удалось (например, сайт просит нажать «Я не робот»). */
    suspend fun solve(url: String): BrowserPage?
}

/** Cookie, которую Cloudflare выдаёт после проверки браузера. Действует только с тем же User-Agent. */
const val CLOUDFLARE_COOKIE = "cf_clearance"
