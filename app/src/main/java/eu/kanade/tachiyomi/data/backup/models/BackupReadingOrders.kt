package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

/** The parts are texts, so that one that can't be read doesn't make the whole backup unreadable */
@Serializable
data class BackupReadingOrders(
    @ProtoNumber(1) val orders: List<String> = emptyList(),
    /** The comics that belong to the series, by their key */
    @ProtoNumber(2) val series: Map<String, String> = emptyMap(),
    /** What the user said about single issues, by their key */
    @ProtoNumber(3) val issues: Map<String, String> = emptyMap(),
) {
    fun isEmpty() = orders.isEmpty() && issues.isEmpty()
}
