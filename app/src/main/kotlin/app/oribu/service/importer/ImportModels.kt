package app.oribu.service.importer

import app.oribu.model.MediaItem
import app.oribu.model.MediaStatus
import app.oribu.model.MediaType
import java.util.Date

enum class ImportSource { MYANIMELIST, IMDB, GOODREADS, STORYGRAPH, STEAM }

/** Ids that say for certain which work an entry is. A title alone never does. */
enum class ImportIdType { MAL_ANIME, MAL_MANGA, IMDB, ISBN, STEAM }

data class ImportEntry(
    val idType: ImportIdType,
    val id: String?,
    val type: MediaType,
    val title: String,
    val status: MediaStatus,
    /** On Oribu's scale: 0.5 to 5, in halves. */
    val rating: Double? = null,
    val progress: Int? = null,
    val playedMinutes: Int? = null,
    val startDate: Date? = null,
    val completionDate: Date? = null,
    val addedDate: Date? = null,
    val review: String? = null,
    val notes: String? = null,
)

/** Why an entry stays out of the library until the user decides about it. */
enum class ImportIssue {
    UNSUPPORTED_TYPE,
    MISSING_TITLE,
    MISSING_ID,
    REPEATED_IN_FILE,
    NOT_FOUND,

    /** The source didn't answer: importing the same file again may solve it. */
    LOOKUP_FAILED,

    /** The library has something with this title that came from another source or platform. */
    POSSIBLE_DUPLICATE,
}

data class PendingEntry(
    val title: String,
    val issue: ImportIssue,
)

data class ParsedImport(
    val source: ImportSource,
    val entries: List<ImportEntry>,
    val pending: List<PendingEntry>,
)

data class ImportUpdate(
    val itemId: Int,
    val entry: ImportEntry,
)

/** What an import would do, to be shown before anything is written. */
data class ImportPlan(
    val source: ImportSource,
    val additions: List<MediaItem>,
    val updates: List<ImportUpdate>,
    val unchanged: Int,
    val pending: List<PendingEntry>,
)

data class ImportResult(
    val added: Int,
    val updated: Int,
    /** False when no backup folder is set. */
    val backupTaken: Boolean,
)

enum class ImportErrorReason { TOO_LARGE, UNKNOWN_FORMAT, MALFORMED, EMPTY }

class ImportException(
    val reason: ImportErrorReason,
    cause: Throwable? = null,
) : Exception(reason.name, cause)
