package app.oribu.service.importer

import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import kotlin.math.roundToInt

/** Turns an exported file into entries. Nothing here knows the library or goes online. */
object ImportParser {
    fun parse(text: String): ParsedImport {
        if (text.trimStart().startsWith("<")) return finish(ImportSource.MYANIMELIST, MalXml.parse(text))
        val table = Csv.parse(text)
        return when {
            table.columns.containsAll(listOf("Const", "Title Type")) -> finish(ImportSource.IMDB, table.rows.map(::imdb))
            "Exclusive Shelf" in table.columns -> finish(ImportSource.GOODREADS, table.rows.map(::goodreads))
            table.columns.containsAll(listOf("Read Status", "Star Rating")) -> finish(ImportSource.STORYGRAPH, table.rows.map(::storyGraph))
            else -> throw ImportException(ImportErrorReason.UNKNOWN_FORMAT)
        }
    }

    internal sealed interface Row {
        data class Read(
            val entry: ImportEntry,
        ) : Row

        data class Refused(
            val pending: PendingEntry,
        ) : Row
    }

    internal fun finish(
        source: ImportSource,
        rows: List<Row>,
    ): ParsedImport {
        if (rows.isEmpty()) throw ImportException(ImportErrorReason.EMPTY)
        val entries = LinkedHashMap<Any, ImportEntry>()
        val pending = mutableListOf<PendingEntry>()
        rows.forEach { row ->
            when (row) {
                is Row.Refused -> {
                    pending += row.pending
                }

                is Row.Read -> {
                    val entry = row.entry
                    when {
                        entry.title.isBlank() -> {
                            pending += PendingEntry(entry.id.orEmpty(), ImportIssue.MISSING_TITLE)
                        }

                        entry.id == null -> {
                            pending += PendingEntry(entry.title, ImportIssue.MISSING_ID)
                        }

                        entries.putIfAbsent(entry.idType to entry.id, entry) != null -> {
                            pending += PendingEntry(entry.title, ImportIssue.REPEATED_IN_FILE)
                        }
                    }
                }
            }
        }
        return ParsedImport(source, entries.values.toList(), pending)
    }

    private val imdbMovies = setOf("Movie", "TV Movie", "TV Special", "Short", "TV Short", "Video")
    private val imdbSeries = setOf("TV Series", "TV Mini Series")

    private fun imdb(row: CsvRow): Row {
        val title = row["Title"].orEmpty()
        val type =
            when (row["Title Type"]) {
                in imdbMovies -> MediaType.MOVIE
                in imdbSeries -> MediaType.SERIES
                else -> return Row.Refused(PendingEntry(title, ImportIssue.UNSUPPORTED_TYPE))
            }
        // A list has the same columns as the ratings, with these two empty for what wasn't rated.
        val rating = row["Your Rating"]?.toDoubleOrNull()?.let { rating(it, outOf = 10) }
        val finished = if (type == MediaType.MOVIE) MediaStatus.WATCHED else MediaStatus.HISTORY
        return Row.Read(
            ImportEntry(
                idType = ImportIdType.IMDB,
                id = row["Const"]?.takeIf { it.matches(Regex("tt\\d+")) },
                type = type,
                title = title,
                status = if (rating != null) finished else MediaStatus.QUEUED,
                rating = rating,
                addedDate = date(row["Created"]) ?: date(row["Date Rated"]),
            ),
        )
    }

    private fun goodreads(row: CsvRow): Row {
        val readDate = date(row["Date Read"])
        // Anything else is a shelf the user made.
        val status =
            when (row["Exclusive Shelf"]) {
                "read" -> MediaStatus.READ
                "currently-reading" -> MediaStatus.READING
                "did-not-finish", "dnf", "abandoned" -> MediaStatus.DROPPED
                "to-read" -> MediaStatus.QUEUED
                else -> if (readDate != null) MediaStatus.READ else MediaStatus.QUEUED
            }
        return Row.Read(
            ImportEntry(
                idType = ImportIdType.ISBN,
                id = isbn13(row["ISBN13"]) ?: isbn13(row["ISBN"]),
                type = MediaType.BOOK,
                title = row["Title"].orEmpty(),
                status = status,
                rating = row["My Rating"]?.toDoubleOrNull()?.let { rating(it, outOf = 5) },
                completionDate = readDate.takeIf { status == MediaStatus.READ },
                addedDate = date(row["Date Added"]),
                review = row["My Review"]?.let(::plainText),
                notes = row["Private Notes"]?.let(::plainText),
            ),
        )
    }

    private fun storyGraph(row: CsvRow): Row {
        val status =
            when (row["Read Status"]) {
                "read" -> MediaStatus.READ
                "currently-reading" -> MediaStatus.READING
                "did-not-finish" -> MediaStatus.DROPPED
                else -> MediaStatus.QUEUED
            }
        return Row.Read(
            ImportEntry(
                idType = ImportIdType.ISBN,
                id = isbn13(row["ISBN/UID"]),
                type = MediaType.BOOK,
                title = row["Title"].orEmpty(),
                status = status,
                rating = row["Star Rating"]?.toDoubleOrNull()?.let { rating(it, outOf = 5) },
                completionDate = date(row["Last Date Read"]).takeIf { status == MediaStatus.READ },
                addedDate = date(row["Date Added"]),
                review = row["Review"]?.let(::plainText),
            ),
        )
    }

    /** Zero means "not rated" in every source. */
    internal fun rating(
        value: Double,
        outOf: Int,
    ): Double? = if (value <= 0 || value > outOf) null else ((value * 10 / outOf).roundToInt() / 2.0).coerceAtLeast(0.5)

    /** Null for the incomplete dates some exports have, such as 0000-00-00. */
    internal fun date(value: String?): Date? =
        value?.let {
            runCatching {
                val day = LocalDate.parse(it.take(10).replace('/', '-'))
                // At noon, so that a change of time zone doesn't show the day before.
                Date.from(day.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant())
            }.getOrNull()
        }

    /** Goodreads writes them as ="9780439023481", so that spreadsheets don't take them for numbers. */
    internal fun isbn13(value: String?): String? {
        // StoryGraph puts an id of its own in this column when the book has no ISBN.
        if (value == null || !value.matches(Regex("[=\"\\s\\dXx-]+"))) return null
        val isbn = value.uppercase().filter { it.isDigit() || it == 'X' }
        return when (isbn.length) {
            13 -> {
                isbn.takeIf { code -> (code.startsWith("978") || code.startsWith("979")) && checkDigit(code.take(12)) == code.last() }
            }

            10 -> {
                val body = "978" + isbn.take(9)
                if (body.all { it.isDigit() }) body + checkDigit(body) else null
            }

            else -> {
                null
            }
        }
    }

    private fun checkDigit(first12: String): Char? {
        if (!first12.all { it.isDigit() }) return null
        val sum = first12.withIndex().sumOf { (index, digit) -> digit.digitToInt() * if (index % 2 == 0) 1 else 3 }
        return ((10 - sum % 10) % 10).digitToChar()
    }

    private fun plainText(html: String): String? =
        html
            .replace(Regex("<br\\s*/?>", RegexOption.IGNORE_CASE), "\n")
            .replace(Regex("</?[a-zA-Z][^>]*>"), "")
            .trim()
            .ifEmpty { null }
}
