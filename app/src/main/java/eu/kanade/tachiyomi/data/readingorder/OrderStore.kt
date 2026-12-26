package eu.kanade.tachiyomi.data.readingorder

import android.content.Context
import android.util.AtomicFile
import eu.kanade.tachiyomi.data.backup.ReadingOrders
import eu.kanade.tachiyomi.data.backup.ReadingOrdersBackup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** A comic on BatCave, or where the user chose one */
@Serializable
data class OrderComic(
    val url: String,
    val title: String,
    val cover: String? = null,
    /** How many single issues it has, when that was looked up */
    val issues: Int = 0,
    val author: String? = null,
    /** Null for BatCave */
    val source: Long? = null,
)

/** What is known about a series of a list. It holds for every list that has the series. */
@Serializable
data class SeriesRecord(
    val comic: OrderComic? = null,
    /** The user has to choose one of these */
    val options: List<OrderComic> = emptyList(),
    /** Set by the user, so a new search must not replace it */
    val isChosen: Boolean = false,
    val checkedAt: Long = 0,
    /** Chapters of [comic] by the number of the issue they are, where the comic calls them something else */
    val chapters: Map<String, String> = emptyMap(),
)

/** What the user said about a single issue */
@Serializable
data class IssueRecord(
    val comicUrl: String? = null,
    val chapterUrl: String? = null,
    val isSkipped: Boolean = false,
    /** Read somewhere the app doesn't know of, such as in a collected edition */
    val isTicked: Boolean = false,
    /** Marked as read before its comic was found, which gets the mark as soon as it is */
    val isPending: Boolean = false,
    /** Where [comicUrl] is. Null for BatCave. */
    val comicSource: Long? = null,
)

/** Keeps the lists that were added and which comics belong to them. */
class OrderStore(
    context: Context,
) {
    private val folder = File(context.filesDir, "reading_orders")
    private val json = Json { ignoreUnknownKeys = true }

    /** The lists without their issues being read again each time */
    fun getAll(): List<ReadingOrder> =
        synchronized(lock) {
            folder
                .listFiles { file -> file.name.endsWith(ORDER_SUFFIX) }
                .orEmpty()
                .mapNotNull { file -> read(file, ReadingOrder.serializer()) }
                .sortedByDescending { it.added }
        }

    fun get(id: String): ReadingOrder? = synchronized(lock) { read(orderFile(id), ReadingOrder.serializer()) }

    fun add(order: ReadingOrder) = change { write(orderFile(order.id), ReadingOrder.serializer(), order) }

    /** Changes the list with [id] as it is now */
    fun edit(
        id: String,
        change: (ReadingOrder) -> ReadingOrder,
    ) = change { get(id)?.let { write(orderFile(id), ReadingOrder.serializer(), change(it)) } }

    fun remove(id: String) = change { AtomicFile(orderFile(id)).delete() }

    val series: Map<String, SeriesRecord>
        get() = synchronized(lock) { read(seriesFile, SERIES) }.orEmpty()

    val issues: Map<String, IssueRecord>
        get() = synchronized(lock) { read(issuesFile, ISSUES) }.orEmpty()

    fun setSeries(
        key: String,
        record: SeriesRecord,
    ) = change { write(seriesFile, SERIES, series + (key to record)) }

    /** Takes what a search found, unless the user chose a comic in the meantime */
    fun setFound(
        key: String,
        record: SeriesRecord,
    ) = change {
        val current = series
        if (current[key]?.isChosen != true) write(seriesFile, SERIES, current + (key to record))
    }

    fun setChecked(key: String) =
        change {
            val current = series
            current[key]?.let { write(seriesFile, SERIES, current + (key to it.copy(checkedAt = System.currentTimeMillis()))) }
        }

    /** They are looked up again at the next occasion */
    fun setOutdated(keys: Collection<String>) =
        change {
            val current = series
            val outdated = current.filterKeys { it in keys }.mapValues { it.value.copy(checkedAt = 0) }
            write(seriesFile, SERIES, current + outdated)
        }

    fun changeIssues(
        keys: Collection<String>,
        change: (IssueRecord) -> IssueRecord,
    ) = change {
        val current = issues
        val changed = keys.associateWith { change(current[it] ?: IssueRecord()) }
        write(issuesFile, ISSUES, (current + changed).filterValues { it != IssueRecord() })
    }

    /** Everything that is kept, for a backup */
    fun getData(): ReadingOrders = synchronized(lock) { ReadingOrders(getAll(), series, issues) }

    /** Adds what a [backup] has. A list that can't be saved is told to [onError], and the others go on. */
    fun merge(
        backup: ReadingOrders,
        onError: (String) -> Unit,
    ) = change {
        val current = getData()
        val merged = ReadingOrdersBackup.merge(current, backup)
        if (merged.series != current.series) write(seriesFile, SERIES, merged.series)
        if (merged.issues != current.issues) write(issuesFile, ISSUES, merged.issues)
        val known = current.orders.mapTo(HashSet()) { it.id }
        merged.orders.filter { it.id !in known }.forEach { order ->
            try {
                write(orderFile(order.id), ReadingOrder.serializer(), order)
            } catch (e: IOException) {
                Timber.e(e)
                onError("${order.name}: ${e.message}")
            }
        }
    }

    private inline fun change(block: () -> Unit) {
        synchronized(lock) {
            folder.mkdirs()
            block()
        }
        mutableChanges.update { it + 1 }
    }

    private fun orderFile(id: String) = File(folder, id + ORDER_SUFFIX)

    private val seriesFile = File(folder, "series.json")
    private val issuesFile = File(folder, "issues.json")

    private fun <T> read(
        file: File,
        serializer: KSerializer<T>,
    ): T? {
        if (!file.exists()) return null
        return try {
            json.decodeFromString(serializer, AtomicFile(file).readFully().decodeToString())
        } catch (e: Exception) {
            Timber.e(e, "Can't read ${file.name}")
            null
        }
    }

    private fun <T> write(
        file: File,
        serializer: KSerializer<T>,
        value: T,
    ) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(json.encodeToString(serializer, value).toByteArray())
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }

    companion object {
        private const val ORDER_SUFFIX = ".order.json"
        private val SERIES =
            MapSerializer(
                serializer<String>(),
                SeriesRecord.serializer(),
            )
        private val ISSUES =
            MapSerializer(
                serializer<String>(),
                IssueRecord.serializer(),
            )
        private val lock = Any()
        private val mutableChanges = MutableStateFlow(0)

        /** Goes up whenever something was saved */
        val changes = mutableChanges.asStateFlow()

        private val idRegex = Regex("[0-9a-f]{24}")

        /** Whether [id] is one that [idOf] makes */
        fun isId(id: String): Boolean = idRegex.matches(id)

        /** Always the same for the same [source], so that a list is there only once */
        fun idOf(source: String): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(source.toByteArray())
                .take(12)
                .joinToString("") { "%02x".format(it) }
    }
}
