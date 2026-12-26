package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.BackupReadingOrders
import eu.kanade.tachiyomi.data.readingorder.IssueRecord
import eu.kanade.tachiyomi.data.readingorder.OrderStore
import eu.kanade.tachiyomi.data.readingorder.ReadingOrder
import eu.kanade.tachiyomi.data.readingorder.SeriesRecord
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json

/** Reading orders with what is known about their series and issues */
data class ReadingOrders(
    val orders: List<ReadingOrder> = emptyList(),
    val series: Map<String, SeriesRecord> = emptyMap(),
    val issues: Map<String, IssueRecord> = emptyMap(),
) {
    /** Addresses of the comics in them */
    fun comicUrls(): Set<String> {
        val own = orders.flatMap { order -> order.entries.mapNotNull { it.own?.comicUrl } }
        return (series.values.mapNotNull { it.comic?.url } + issues.values.mapNotNull { it.comicUrl } + own).toSet()
    }
}

object ReadingOrdersBackup {
    private val json = Json { ignoreUnknownKeys = true }

    /** Null when there is nothing to keep, so that the backup is the same as without the feature */
    fun encode(data: ReadingOrders): BackupReadingOrders? =
        BackupReadingOrders(
            orders = data.orders.map { json.encodeToString(ReadingOrder.serializer(), it) },
            series = data.series.mapValues { json.encodeToString(SeriesRecord.serializer(), it.value) },
            issues = data.issues.mapValues { json.encodeToString(IssueRecord.serializer(), it.value) },
        ).takeUnless { it.isEmpty() }

    /** Leaves out what can't be read, after telling [onError] about it */
    fun decode(
        backup: BackupReadingOrders,
        onError: (String) -> Unit,
    ): ReadingOrders =
        ReadingOrders(
            orders =
                backup.orders.mapNotNull { text ->
                    val order = decode(text, ReadingOrder.serializer(), onError) ?: return@mapNotNull null
                    // The id becomes the name of a file
                    order.takeIf { OrderStore.isId(it.id) && (it.isOwn || it.entries.isNotEmpty()) }.also {
                        if (it == null) onError("${order.name}: invalid reading order")
                    }
                },
            series = decode(backup.series, SeriesRecord.serializer(), onError),
            issues = decode(backup.issues, IssueRecord.serializer(), onError),
        )

    private fun <T : Any> decode(
        records: Map<String, String>,
        serializer: KSerializer<T>,
        onError: (String) -> Unit,
    ): Map<String, T> =
        buildMap {
            records.forEach { (key, text) -> decode(text, serializer, onError)?.let { put(key, it) } }
        }

    private fun <T : Any> decode(
        text: String,
        serializer: KSerializer<T>,
        onError: (String) -> Unit,
    ): T? =
        try {
            json.decodeFromString(serializer, text)
        } catch (e: IllegalArgumentException) {
            onError("Reading orders: ${e.message?.lineSequence()?.firstOrNull()}")
            null
        }

    /** Adds what [backup] has to [current], of which nothing gets lost */
    fun merge(
        current: ReadingOrders,
        backup: ReadingOrders,
    ): ReadingOrders =
        ReadingOrders(
            orders = (current.orders + backup.orders).distinctBy { it.id },
            series = merge(current.series, backup.series, ::mergeSeries),
            issues = merge(current.issues, backup.issues, ::mergeIssue),
        )

    private fun <T : Any> merge(
        current: Map<String, T>,
        backup: Map<String, T>,
        merge: (T, T) -> T,
    ): Map<String, T> = current + backup.mapValues { (key, record) -> current[key]?.let { merge(it, record) } ?: record }

    /** What the user chose counts more than what a search found, and that more than nothing */
    private fun mergeSeries(
        current: SeriesRecord,
        backup: SeriesRecord,
    ): SeriesRecord =
        when {
            current.isChosen -> current
            backup.isChosen -> backup
            current.comic == null && backup.comic != null -> backup
            else -> current
        }

    private fun mergeIssue(
        current: IssueRecord,
        backup: IssueRecord,
    ): IssueRecord {
        val isChosen = current.comicUrl != null
        val isTicked = current.isTicked || backup.isTicked
        // A tick that isn't waiting for its comic must not start sending a mark to BatCave
        val isSettled = listOf(current, backup).any { it.isTicked && !it.isPending }
        return IssueRecord(
            comicUrl = if (isChosen) current.comicUrl else backup.comicUrl,
            chapterUrl = if (isChosen) current.chapterUrl else backup.chapterUrl,
            comicSource = if (isChosen) current.comicSource else backup.comicSource,
            // An issue that was chosen here isn't left out any more
            isSkipped = current.isSkipped || (backup.isSkipped && !isChosen),
            isTicked = isTicked,
            isPending = isTicked && !isSettled,
        )
    }
}
