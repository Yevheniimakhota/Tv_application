package com.torrkino.core.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout

/**
 * Поиск сразу по всем включённым трекерам. Медленный или упавший трекер не мешает остальным.
 */
class SearchService(
    private val clients: () -> List<TrackerClient>,
    private val perTrackerTimeoutMs: Long = 25_000,
) {
    suspend fun search(query: String, enabledIds: Set<String>?): SearchOutcome = coroutineScope {
        val active = clients().filter { enabledIds == null || it.def.id in enabledIds }
        val jobs = active.map { client ->
            async {
                try {
                    val res = withTimeout(perTrackerTimeoutMs) { client.search(query) }
                    res to TrackerSearchStatus(client.def.id, client.def.name, res.size, null)
                } catch (e: TimeoutCancellationException) {
                    emptyList<TorrentResult>() to
                        TrackerSearchStatus(client.def.id, client.def.name, 0, "${client.def.name}: нет ответа")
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
                        "${client.def.name}: ошибка (${e.javaClass.simpleName}: ${e.message})",
                    )
                }
            }
        }
        val done = jobs.awaitAll()
        SearchOutcome(query, dedupe(done.flatMap { it.first }), done.map { it.second })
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
