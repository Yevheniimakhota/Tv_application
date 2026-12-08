package com.torrkino.core.search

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
    data class Failure(val message: String) : LoginResult
}

/** Ошибка, которую можно показать пользователю как есть. */
open class UserFacingException(message: String, cause: Throwable? = null) : Exception(message, cause)

class LoginRequiredException(trackerName: String) :
    UserFacingException("$trackerName: нужен вход. Укажите логин и пароль в настройках.")
