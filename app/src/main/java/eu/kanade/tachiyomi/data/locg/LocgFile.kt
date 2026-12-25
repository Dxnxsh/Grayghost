package eu.kanade.tachiyomi.data.locg

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** One comic in League of Comic Geeks' import and export file */
data class LocgRow(
    val publisher: String,
    val series: String,
    val title: String,
    val releaseDate: String,
    val inCollection: Boolean = false,
    val isRead: Boolean = false,
    val notes: String = "",
)

/** League of Comic Geeks' Excel file, laid out like its own export */
object LocgFile {
    private val columns =
        listOf(
            "Publisher Name",
            "Series Name",
            "Full Title",
            "Release Date",
            "In Collection",
            "In Wish List",
            "Marked Read",
            "My Rating",
            "Media Format",
            "Price Paid",
            "Date Purchased",
            "Condition",
            "Notes",
            "Tags",
        )
    private const val SHEET = "xl/worksheets/sheet1.xml"

    fun read(input: InputStream): List<LocgRow> {
        var sheet: String? = null
        ZipInputStream(input).use { zip ->
            while (sheet == null) {
                val entry = zip.nextEntry ?: break
                if (entry.name == SHEET) sheet = zip.readBytes().decodeToString()
            }
        }
        val rows = parse(sheet ?: throw IOException("This isn't a League of Comic Geeks export"))
        if (rows.firstOrNull() != columns) throw IOException("This isn't a League of Comic Geeks export")
        return rows.drop(1).map {
            LocgRow(it[0], it[1], it[2], it[3], inCollection = it[4] == "1", isRead = it[6] == "1", notes = it[12])
        }
    }

    private val rowRegex = Regex("""<row [^>]*>(.*?)</row>""", RegexOption.DOT_MATCHES_ALL)
    private val cellRegex = Regex("""<c r="([A-Z])\d+"[^>]*?(?:/>|>(.*?)</c>)""", RegexOption.DOT_MATCHES_ALL)
    private val textRegex = Regex("""<[tv](?: [^>]*)?>([^<]*)</""")

    private fun parse(sheet: String): List<List<String>> =
        rowRegex
            .findAll(sheet)
            .map { row ->
                val cells =
                    cellRegex.findAll(row.groupValues[1]).associate { cell ->
                        cell.groupValues[1][0] - 'A' to
                            unescape(
                                textRegex
                                    .find(cell.groupValues[2])
                                    ?.groupValues
                                    ?.get(1)
                                    .orEmpty(),
                            )
                    }
                columns.indices.map { cells[it].orEmpty() }
            }.toList()

    fun write(
        rows: List<LocgRow>,
        output: OutputStream,
    ) {
        val head = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" + "\n"
        val main = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val office = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        val pack = "http://schemas.openxmlformats.org/package/2006"
        val type = "application/vnd.openxmlformats-officedocument.spreadsheetml"
        val lines =
            (listOf(columns.map(::text)) + rows.map(::cells)).mapIndexed { index, cells ->
                cells
                    .mapIndexed { column, cell -> "<c r=\"${'A' + column}${index + 1}\"$cell" }
                    .joinToString("", "<row r=\"${index + 1}\">", "</row>")
            }
        val files =
            listOf(
                "[Content_Types].xml" to
                    "<Types xmlns=\"$pack/content-types\">" +
                    "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                    "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                    "<Override PartName=\"/xl/workbook.xml\" ContentType=\"$type.sheet.main+xml\"/>" +
                    "<Override PartName=\"/$SHEET\" ContentType=\"$type.worksheet+xml\"/></Types>",
                "_rels/.rels" to
                    "<Relationships xmlns=\"$pack/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"$office/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
                "xl/workbook.xml" to
                    "<workbook xmlns=\"$main\" xmlns:r=\"$office\"><sheets>" +
                    "<sheet name=\"Comics\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>",
                "xl/_rels/workbook.xml.rels" to
                    "<Relationships xmlns=\"$pack/relationships\">" +
                    "<Relationship Id=\"rId1\" Type=\"$office/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>",
                SHEET to lines.joinToString("", "<worksheet xmlns=\"$main\"><sheetData>", "</sheetData></worksheet>"),
            )
        ZipOutputStream(output).use { zip ->
            files.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write((head + content).toByteArray())
                zip.closeEntry()
            }
        }
    }

    private fun cells(row: LocgRow) =
        listOf(
            text(row.publisher),
            text(row.series),
            text(row.title),
            text(row.releaseDate),
            flag(row.inCollection),
            flag(false),
            flag(row.isRead),
            text(""),
            text("Print"),
            text(""),
            text(""),
            text(""),
            text(row.notes),
            text(""),
        )

    private fun text(value: String) = if (value.isEmpty()) "/>" else " t=\"inlineStr\"><is><t>${escape(value)}</t></is></c>"

    /** As a number: LoCG takes the text "0" of the wish list for a yes */
    private fun flag(value: Boolean) = " t=\"n\"><v>${if (value) 1 else 0}</v></c>"

    private fun escape(value: String) = value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    private fun unescape(value: String) =
        value
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
}
