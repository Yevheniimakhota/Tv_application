package com.torrkino.core.search

import com.torrkino.core.util.tr
import com.torrkino.core.release.ReleaseInfo
import com.torrkino.core.util.infoHashFromMagnet

/** Одна раздача в результатах поиска. */
data class TorrentResult(
    val trackerId: String,
    val trackerName: String,
    val title: String,
    val detailsUrl: String?,
    val magnet: String?,
    val torrentUrl: String?,
    val sizeBytes: Long?,
    val seeders: Int?,
    val leechers: Int?,
    val date: String?,
    val category: String?,
    val info: ReleaseInfo,
) {
    val infoHash: String? get() = infoHashFromMagnet(magnet)

    /** Уникальный ключ для списков в интерфейсе. */
    val key: String get() = "$trackerId|${detailsUrl ?: torrentUrl ?: magnet ?: title}"
}

/** Что получилось по каждому трекеру при поиске. */
data class TrackerSearchStatus(
    val trackerId: String,
    val trackerName: String,
    val found: Int,
    /** null — всё хорошо; иначе — понятное пользователю описание проблемы. */
    val error: String?,
    val needsLogin: Boolean = false,
    /** Пояснение, почему трекер не искал (не ошибка). */
    val note: String? = null,
)

data class SearchOutcome(
    val query: String,
    val results: List<TorrentResult>,
    val statuses: List<TrackerSearchStatus>,
    /** По какому названию искали на зарубежных трекерах (если оно отличается от запроса). */
    val foreignQuery: String? = null,
)

/** Логин и пароль для трекера. */
data class Credentials(val username: String, val password: String)

/** Что передать движку для воспроизведения. */
sealed interface PlaySource {
    data class Magnet(val uri: String) : PlaySource
    class TorrentFile(val bytes: ByteArray, val fileName: String) : PlaySource
}

sealed interface LoginResult {
    data object Success : LoginResult
    /** needsBrowser — сайт требует проверку браузера (Cloudflare): войти можно только во встроенном браузере. */
    data class Failure(val message: String, val needsBrowser: Boolean = false) : LoginResult
}

/** Ошибка, которую можно показать пользователю как есть. */
open class UserFacingException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Сайт показывает проверку браузера Cloudflare, и пройти её без участия человека не удалось. */
class CloudflareChallengeException(trackerName: String, canLogin: Boolean) : UserFacingException(
    if (canLogin) {
        tr(
            "$trackerName: сайт просит пройти проверку браузера. Настройки → Трекеры → $trackerName → «Через браузер»",
            "$trackerName: сайт просить пройти перевірку браузера. Налаштування → Трекери → $trackerName → «Через браузер»",
        )
    } else {
        tr(
            "$trackerName: сайт включил проверку браузера Cloudflare, попробуйте позже",
            "$trackerName: сайт увімкнув перевірку браузера Cloudflare, спробуйте пізніше",
        )
    },
)

class LoginRequiredException(trackerName: String) :
    UserFacingException(
        tr(
            "$trackerName: нужен вход. Укажите логин и пароль в настройках.",
            "$trackerName: потрібен вхід. Вкажіть логін і пароль у налаштуваннях.",
        ),
    )
