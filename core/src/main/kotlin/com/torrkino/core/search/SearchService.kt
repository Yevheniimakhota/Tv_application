package com.torrkino.core.search

import com.torrkino.core.util.tr
import com.torrkino.core.util.deriveOriginalTitle
import com.torrkino.core.util.hasCyrillic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * Поиск сразу по всем включённым трекерам. Медленный или упавший трекер не мешает остальным.
 *
 * Зарубежным трекерам (language = "en") русский запрос не подходит.
 * Украинские (language = "uk") ищутся по украинскому запросу, а если запрос русский — по оригинальному названию. Для них берётся altQuery
 * (оригинальное название, если оно известно — например, из карточки фильма) или название,
 * которое находят русские трекеры: «Интерстеллар / Interstellar» → «Interstellar».
 */
class SearchService(
    private val clients: () -> List<TrackerClient>,
    private val perTrackerTimeoutMs: Long = 25_000,
    /** Сколько ждать русские трекеры, чтобы узнать оригинальное название. */
    private val altQueryWaitMs: Long = 9_000,
) {
    suspend fun search(query: String, enabledIds: Set<String>?, altQuery: String? = null): SearchOutcome = coroutineScope {
        val active = clients().filter { enabledIds == null || it.def.id in enabledIds }
        val (ru, foreign) = active.partition { it.def.language == "ru" }

        val ruResults = ConcurrentLinkedQueue<TorrentResult>()
        val ruLeft = AtomicInteger(ru.size)
        val ruDone = CompletableDeferred<Unit>()
        if (ru.isEmpty()) ruDone.complete(Unit)

        val foreignQuery: Deferred<String?>? = if (foreign.isEmpty()) null else async {
            when {
                !hasCyrillic(query) -> query
                altQuery != null && !hasCyrillic(altQuery) -> altQuery
                else -> {
                    withTimeoutOrNull(altQueryWaitMs) { ruDone.await() }
                    deriveOriginalTitle(query, ruResults.map { it.title })?.let { orig ->
                        val year = Regex("""(?<!\d)(19|20)\d{2}(?!\d)""").find(query)?.value
                        if (year != null) "$orig $year" else orig
                    }
                }
            }
        }

        val ruJobs = ru.map { client ->
            async {
                try {
                    searchOne(client, query).also { ruResults.addAll(it.first) }
                } finally {
                    if (ruLeft.decrementAndGet() == 0) ruDone.complete(Unit)
                }
            }
        }
        val foreignJobs = foreign.map { client ->
            async {
                val q = when {
                    // Украинский трекер: украинский запрос — как есть, иначе — оригинальное название или сам запрос
                    client.def.language == "uk" && hasUkrainianLetters(query) -> query
                    client.def.language == "uk" -> foreignQuery!!.await() ?: query
                    else -> foreignQuery!!.await()
                }
                if (q == null) {
                    emptyList<TorrentResult>() to TrackerSearchStatus(
                        client.def.id, client.def.name, 0, null,
                        note = tr("нет английского названия", "немає англійської назви"),
                    )
                } else {
                    searchOne(client, q)
                }
            }
        }
        val done = (ruJobs + foreignJobs).awaitAll()
        val usedAlt = foreignQuery?.await()?.takeIf { it != query }
        SearchOutcome(query, dedupe(done.flatMap { it.first }), done.map { it.second }, foreignQuery = usedAlt)
    }

    /** В запросе есть буквы, которых нет в русском: і, ї, є, ґ. */
    private fun hasUkrainianLetters(s: String): Boolean = s.any { it in "іїєґІЇЄҐ" }

    private suspend fun searchOne(client: TrackerClient, query: String): Pair<List<TorrentResult>, TrackerSearchStatus> =
        try {
            val res = withTimeout(perTrackerTimeoutMs) { client.search(query) }
            res to TrackerSearchStatus(client.def.id, client.def.name, res.size, null)
        } catch (e: TimeoutCancellationException) {
            emptyList<TorrentResult>() to
                TrackerSearchStatus(client.def.id, client.def.name, 0, "${client.def.name}: " + tr("нет ответа", "немає відповіді"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: LoginRequiredException) {
            emptyList<TorrentResult>() to
                TrackerSearchStatus(client.def.id, client.def.name, 0, e.message, needsLogin = true)
        } catch (e: UserFacingException) {
            emptyList<TorrentResult>() to TrackerSearchStatus(client.def.id, client.def.name, 0, e.message)
        } catch (e: Exception) {
            emptyList<TorrentResult>() to TrackerSearchStatus(
                client.def.id, client.def.name, 0,
                "${client.def.name}: " + tr("ошибка", "помилка") + " (${e.javaClass.simpleName}: ${e.message})",
            )
        }

    /** Одна и та же раздача (одинаковый info-hash) с разных трекеров — оставляем вариант с бо́льшим числом сидов. */
    private fun dedupe(list: List<TorrentResult>): List<TorrentResult> {
        val byHash = LinkedHashMap<String, TorrentResult>()
        val rest = ArrayList<TorrentResult>()
        for (r in list) {
            val h = r.infoHash
            if (h == null) {
                rest += r
                continue
            }
            val prev = byHash[h]
            if (prev == null || (r.seeders ?: 0) > (prev.seeders ?: 0)) byHash[h] = r
        }
        return byHash.values + rest
    }
}
