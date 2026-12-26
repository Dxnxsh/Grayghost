package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupReadingOrders
import eu.kanade.tachiyomi.data.readingorder.IssueRecord
import eu.kanade.tachiyomi.data.readingorder.OrderComic
import eu.kanade.tachiyomi.data.readingorder.OrderEntry
import eu.kanade.tachiyomi.data.readingorder.OrderStore
import eu.kanade.tachiyomi.data.readingorder.ReadingOrder
import eu.kanade.tachiyomi.data.readingorder.SeriesRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoBuf
import kotlinx.serialization.protobuf.ProtoNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What an app without reading orders knows of a backup */
@Serializable
private data class OtherBackup(
    @ProtoNumber(2) val categories: List<BackupCategory> = emptyList(),
)

class ReadingOrdersBackupTest {
    private val order = order("Secret Wars")
    private val found = SeriesRecord(OrderComic("/1-found.html", "Found"), checkedAt = 5)
    private val chosen = SeriesRecord(OrderComic("/2-chosen.html", "Chosen"), isChosen = true)
    private val data =
        ReadingOrders(
            listOf(order),
            mapOf("cv:1" to found),
            mapOf("cv:2" to IssueRecord(isTicked = true, isPending = true), "cv:3" to IssueRecord("/3.html", "/reader/3")),
        )

    private fun order(
        name: String,
        id: String = OrderStore.idOf(name),
    ) = ReadingOrder(id, name, "Marvel", listOf(OrderEntry("Avengers", "1", 2012)), added = 7)

    private fun decode(backup: BackupReadingOrders): Pair<ReadingOrders, List<String>> {
        val errors = mutableListOf<String>()
        return ReadingOrdersBackup.decode(backup) { errors += it } to errors
    }

    private fun bytes(backup: Backup) = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)

    private fun merged(
        current: SeriesRecord,
        backup: SeriesRecord,
    ) = ReadingOrdersBackup.merge(ReadingOrders(series = mapOf("a" to current)), ReadingOrders(series = mapOf("a" to backup))).series["a"]

    private fun merged(
        current: IssueRecord,
        backup: IssueRecord,
    ) = ReadingOrdersBackup.merge(ReadingOrders(issues = mapOf("a" to current)), ReadingOrders(issues = mapOf("a" to backup))).issues["a"]

    @Test
    fun `comes back as it was, without any series in the library`() {
        val bytes = bytes(Backup(emptyList(), backupReadingOrders = ReadingOrdersBackup.encode(data)))
        val backup = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)
        assertTrue(backup.backupManga.isEmpty())
        assertEquals(data to emptyList<String>(), decode(backup.backupReadingOrders!!))
    }

    @Test
    fun `reads a backup of another app`() {
        val bytes = ProtoBuf.encodeToByteArray(OtherBackup.serializer(), OtherBackup(listOf(BackupCategory("Marvel"))))
        val backup = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes)
        assertNull(backup.backupReadingOrders)
        assertEquals("Marvel", backup.backupCategories.single().name)
    }

    @Test
    fun `another app reads the rest`() {
        val bytes = bytes(Backup(emptyList(), listOf(BackupCategory("Marvel")), backupReadingOrders = ReadingOrdersBackup.encode(data)))
        val backup = ProtoBuf.decodeFromByteArray(OtherBackup.serializer(), bytes)
        assertEquals("Marvel", backup.categories.single().name)
    }

    @Test
    fun `adds nothing to a backup without reading orders`() {
        assertNull(ReadingOrdersBackup.encode(ReadingOrders()))
        assertEquals(0, bytes(Backup(emptyList())).size)
    }

    @Test
    fun `a bad list doesn't stop the others`() {
        val bad = ReadingOrdersBackup.encode(ReadingOrders(listOf(order("Up", "../../databases/x"), order("Short", "ab"))))!!
        val good = ReadingOrdersBackup.encode(data)!!
        val backup = good.copy(orders = bad.orders + "{not json" + good.orders, issues = good.issues + ("cv:9" to "[]"))
        val (restored, errors) = decode(backup)
        assertEquals(data, restored)
        assertEquals(4, errors.size)
    }

    @Test
    fun `only takes ids it makes itself`() {
        assertTrue(OrderStore.isId(OrderStore.idOf("anything")))
        listOf("", "../x", "ABCDEF0123456789ABCDEF01", "0".repeat(25), "0".repeat(24) + "\n").forEach { assertFalse(OrderStore.isId(it)) }
    }

    @Test
    fun `keeps the lists that are there`() {
        val changed = order.copy(name = "Other name")
        val merged = ReadingOrdersBackup.merge(ReadingOrders(listOf(order)), ReadingOrders(listOf(changed, order("Hickman"))))
        assertEquals(listOf("Secret Wars", "Hickman"), merged.orders.map { it.name })
    }

    @Test
    fun `what the user chose counts most`() {
        val nothing = SeriesRecord(checkedAt = 9)
        assertEquals(chosen, merged(chosen, found))
        assertEquals(chosen, merged(chosen, chosen.copy(comic = found.comic)))
        assertEquals(chosen, merged(found, chosen))
        assertEquals(found, merged(found, nothing))
        assertEquals(found, merged(nothing, found))
    }

    @Test
    fun `no tick or skipped issue gets lost`() {
        val ticked = IssueRecord(isTicked = true)
        val skipped = IssueRecord(isSkipped = true)
        val own = IssueRecord("/own.html", "/reader/1")
        assertEquals(IssueRecord(isTicked = true, isSkipped = true), merged(ticked, skipped))
        assertEquals(IssueRecord(isTicked = true, isSkipped = true), merged(skipped, ticked))
        assertEquals(own.copy(isTicked = true), merged(own, IssueRecord("/other.html", "/reader/2", isSkipped = true, isTicked = true)))
        assertEquals(own, merged(IssueRecord(), own))
        // The comic and where it is belong together
        val other = IssueRecord("/other.html", comicSource = 9)
        assertEquals(other, merged(IssueRecord(), other))
        assertEquals(own, merged(own, other))
    }

    @Test
    fun `a tick only waits for its comic when no other tick is settled`() {
        val settled = IssueRecord(isTicked = true)
        val pending = IssueRecord(isTicked = true, isPending = true)
        assertEquals(settled, merged(settled, pending))
        assertEquals(settled, merged(pending, settled))
        assertEquals(pending, merged(pending, pending))
        assertEquals(pending, merged(IssueRecord(), pending))
        assertEquals(pending, merged(pending, IssueRecord()))
    }

    @Test
    fun `other records stay`() {
        val other = ReadingOrders(emptyList(), mapOf("cv:7" to chosen), mapOf("cv:8" to IssueRecord(isSkipped = true)))
        val merged = ReadingOrdersBackup.merge(data, other)
        assertEquals(data.series + other.series, merged.series)
        assertEquals(data.issues + other.issues, merged.issues)
        assertEquals(setOf("/1-found.html", "/2-chosen.html", "/3.html"), merged.comicUrls())
    }
}
