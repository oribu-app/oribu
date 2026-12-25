package app.oribu.service.importer

internal class CsvRow(
    private val columns: Map<String, Int>,
    private val values: List<String>,
) {
    /** Null when the column is missing or blank. */
    operator fun get(column: String): String? = columns[column]?.let { values.getOrNull(it) }?.trim()?.ifEmpty { null }
}

internal class CsvTable(
    val columns: Set<String>,
    val rows: List<CsvRow>,
)

internal object Csv {
    fun parse(text: String): CsvTable {
        val records = records(text).filter { record -> record.any { it.isNotBlank() } }
        val header = records.firstOrNull() ?: throw ImportException(ImportErrorReason.EMPTY)
        val columns = header.withIndex().associate { (index, name) -> name.trim() to index }
        return CsvTable(columns.keys, records.drop(1).map { CsvRow(columns, it) })
    }

    /** Quoted fields may have commas, line breaks and doubled quotes. */
    private fun records(text: String): List<List<String>> {
        val records = mutableListOf<List<String>>()
        var record = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0

        fun endField() {
            record.add(field.toString())
            field.clear()
        }

        fun endRecord() {
            endField()
            records.add(record)
            record = mutableListOf()
        }

        while (i < text.length) {
            val char = text[i]
            when {
                quoted && char == '"' && text.getOrNull(i + 1) == '"' -> {
                    field.append('"')
                    i++
                }

                char == '"' && (quoted || field.isEmpty()) -> {
                    quoted = !quoted
                }

                quoted -> {
                    field.append(char)
                }

                char == ',' -> {
                    endField()
                }

                char == '\n' -> {
                    endRecord()
                }

                char != '\r' -> {
                    field.append(char)
                }
            }
            i++
        }
        // The rest of the file ended up inside one field: what was read can't be trusted.
        if (quoted) throw ImportException(ImportErrorReason.MALFORMED)
        if (field.isNotEmpty() || record.isNotEmpty()) endRecord()
        return records
    }
}
