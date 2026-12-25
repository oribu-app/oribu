package app.oribu.service.importer

import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/** MyAnimeList's export: one <anime> or <manga> element per entry, with a flat list of fields. */
internal object MalXml {
    fun parse(text: String): List<ImportParser.Row> {
        // The export has no DOCTYPE, and one could make the parser open files or expand endlessly.
        if (text.contains("<!DOCTYPE", ignoreCase = true)) throw ImportException(ImportErrorReason.MALFORMED)
        val handler = Handler()
        try {
            SAXParserFactory.newInstance().newSAXParser().parse(InputSource(StringReader(text.trimStart())), handler)
        } catch (e: SAXException) {
            throw ImportException(ImportErrorReason.MALFORMED, e)
        }
        if (!handler.isMal) throw ImportException(ImportErrorReason.UNKNOWN_FORMAT)
        return handler.entries.map { (kind, fields) -> if (kind == "anime") anime(fields) else manga(fields) }
    }

    private class Handler : DefaultHandler() {
        val entries = mutableListOf<Pair<String, Map<String, String>>>()
        var isMal = false
        private var fields: MutableMap<String, String>? = null
        private val text = StringBuilder()

        override fun startElement(
            uri: String?,
            localName: String?,
            qName: String,
            attributes: Attributes?,
        ) {
            text.clear()
            if (qName == "myanimelist") isMal = true
            if (qName == "anime" || qName == "manga") fields = mutableMapOf()
        }

        override fun characters(
            ch: CharArray,
            start: Int,
            length: Int,
        ) {
            text.appendRange(ch, start, start + length)
        }

        override fun endElement(
            uri: String?,
            localName: String?,
            qName: String,
        ) {
            val current = fields ?: return
            if (qName == "anime" || qName == "manga") {
                entries += qName to current
                fields = null
            } else {
                text
                    .toString()
                    .trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let { current[qName] = it }
            }
        }
    }

    private fun anime(fields: Map<String, String>) =
        entry(
            fields = fields,
            idType = ImportIdType.MAL_ANIME,
            id = fields["series_animedb_id"],
            type = MediaType.ANIME,
            title = fields["series_title"],
            progress = fields["my_watched_episodes"],
            inProgress = MediaStatus.WATCHING,
            finished = MediaStatus.WATCHED,
            again = MediaStatus.REWATCHING.takeIf { fields["my_rewatching"] == "1" },
        )

    private fun manga(fields: Map<String, String>) =
        entry(
            fields = fields,
            idType = ImportIdType.MAL_MANGA,
            id = fields["manga_mangadb_id"],
            type = MediaType.MANGA,
            title = fields["manga_title"],
            progress = fields["my_read_chapters"],
            inProgress = MediaStatus.READING,
            finished = MediaStatus.READ,
            // Spelled like this in MyAnimeList's own export.
            again = MediaStatus.REREADING.takeIf { fields["my_rereadingg"] == "YES" || fields["my_rereadingg"] == "1" },
        )

    private fun entry(
        fields: Map<String, String>,
        idType: ImportIdType,
        id: String?,
        type: MediaType,
        title: String?,
        progress: String?,
        inProgress: MediaStatus,
        finished: MediaStatus,
        again: MediaStatus?,
    ): ImportParser.Row {
        val status =
            again ?: when (fields["my_status"]) {
                "Watching", "Reading" -> inProgress
                "Completed" -> finished
                "On-Hold" -> MediaStatus.ON_HOLD
                "Dropped" -> MediaStatus.DROPPED
                else -> MediaStatus.QUEUED
            }
        return ImportParser.Row.Read(
            ImportEntry(
                idType = idType,
                id = id?.takeIf { (it.toIntOrNull() ?: 0) > 0 },
                type = type,
                title = title.orEmpty(),
                status = status,
                rating = fields["my_score"]?.toDoubleOrNull()?.let { ImportParser.rating(it, outOf = 10) },
                progress = progress?.toIntOrNull()?.takeIf { it > 0 },
                startDate = ImportParser.date(fields["my_start_date"]),
                completionDate = ImportParser.date(fields["my_finish_date"]),
                notes = fields["my_comments"],
            ),
        )
    }
}
