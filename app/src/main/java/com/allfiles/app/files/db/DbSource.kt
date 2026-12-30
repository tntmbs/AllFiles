package com.allfiles.app.files.db

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.healthmarketscience.jackcess.Column
import com.healthmarketscience.jackcess.CursorBuilder
import com.healthmarketscience.jackcess.DataType
import com.healthmarketscience.jackcess.Database
import com.healthmarketscience.jackcess.DatabaseBuilder
import com.healthmarketscience.jackcess.Row
import com.healthmarketscience.jackcess.RowId
import java.io.Closeable
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** One row: [id] finds it again for editing (null when the table can't be edited); [cells] as display text. */
data class DbRow(val id: Any?, val cells: List<String>, val nulls: Set<Int> = emptySet(), val blobs: Set<Int> = emptySet())

/** A column and whether its values can be typed in. */
data class DbColumn(val name: String, val typeLabel: String, val editable: Boolean)

/** What a column the user adds can hold. */
enum class NewColumnType(val sqlite: String, val access: DataType) {
    TEXT("TEXT", DataType.TEXT), LONG_TEXT("TEXT", DataType.MEMO), NUMBER("INTEGER", DataType.LONG), DECIMAL("REAL", DataType.DOUBLE),
    DATE("DATE", DataType.SHORT_DATE_TIME), YES_NO("BOOLEAN", DataType.BOOLEAN),
}

data class NewColumn(val name: String, val type: NewColumnType)

/** The names and SQL of new tables and columns. */
object DbShape {
    /** Whether [name] can be a new table's or column's name next to the names in [taken]. */
    fun goodName(name: String, taken: List<String>): Boolean {
        val n = name.trim()
        return n.isNotEmpty() && n.length <= 64 && n.none { it < ' ' || it in ".![]`\"" } && !n.startsWith("sqlite_", true) && taken.none { it.equals(n, true) }
    }

    fun quote(name: String) = "\"" + name.replace("\"", "\"\"") + "\""
    fun createSql(table: String, columns: List<NewColumn>) = "CREATE TABLE ${quote(table)} (" + columns.joinToString(", ") { quote(it.name) + " " + it.type.sqlite } + ")"
    fun addSql(table: String, c: NewColumn) = "ALTER TABLE ${quote(table)} ADD COLUMN ${quote(c.name)} ${c.type.sqlite}"
}

/** Can a table be edited, and if not, why (a string resource). */
data class TableEdit(val editable: Boolean, val reasonRes: Int? = null, val columns: List<DbColumn> = emptyList())

/** A value the user typed that the column can't hold (e.g. letters in a number column). */
class BadValueException(val column: String, val kind: String) : Exception("$column: $kind")

/** The database refused a change (a rule of the database, e.g. a value that must be unique). */
class DbRefusedException(msg: String?) : Exception(msg)

/** A database: its tables, their columns and their rows a page at a time; editable sources can change rows. */
interface DbSource : Closeable {
    fun tables(): List<String>
    fun columns(table: String): List<String>
    fun rowCount(table: String): Long

    /** Rows [offset] .. [offset] + [limit]. */
    fun rows(table: String, offset: Int, limit: Int): List<DbRow>

    // ---- editing (only on a source opened for writing)
    fun editInfo(table: String): TableEdit = TableEdit(false)

    /** Sets one cell; [value] null means empty (NULL). */
    fun update(table: String, id: Any, column: String, value: String?) { throw UnsupportedOperationException() }

    /** Adds a row; blank values are left out so the column's default is used. */
    fun insert(table: String, values: Map<String, String>) { throw UnsupportedOperationException() }

    fun delete(table: String, id: Any) { throw UnsupportedOperationException() }

    fun createTable(name: String, columns: List<NewColumn>) { throw UnsupportedOperationException() }
    fun addColumn(table: String, column: NewColumn) { throw UnsupportedOperationException() }

    /**
     * Changes the rows [old] into [new] (cells in the order of [columns]): changed cells are set, missing rows
     * deleted, extra ones added. Throws at the first change the database refuses.
     */
    fun applyRows(table: String, columns: List<String>, old: List<DbRow>, new: List<List<String>>) {
        fun key(cells: List<String>) = cells.joinToString("\u0001")
        val from = com.allfiles.app.ai.ParagraphMatch.align(old.map { key(it.cells) }, new.map { key(it) })
        val kept = from.filterNotNull().toSet()
        for ((i, row) in old.withIndex()) if (i !in kept) delete(table, row.id ?: throw DbRefusedException("row can't be found"))
        for ((n, cells) in new.withIndex()) {
            val row = from[n]?.let { old[it] }
            if (row == null) {
                insert(table, columns.indices.associate { columns[it] to cells.getOrElse(it) { "" } })
                continue
            }
            for (c in columns.indices) {
                val v = cells.getOrElse(c) { "" }
                if (v == row.cells[c]) continue
                if (c in row.blobs) throw BadValueException(columns[c], "locked")
                val id = row.id ?: throw DbRefusedException("row can't be found")
                try {
                    update(table, id, columns[c], v.ifEmpty { null })
                } catch (e: DbRefusedException) {
                    if (v.isEmpty()) update(table, id, columns[c], "") else throw e // the column may not be NULL
                }
            }
        }
    }
}

fun cellText(v: Any?): String = when (v) {
    null -> ""
    is ByteArray -> "[${v.size} bytes]"
    is Double -> if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    else -> v.toString()
}

/** Microsoft Access .mdb / .accdb through Jackcess, always opened from a private copy. */
class AccessSource(file: File, private val writable: Boolean = false) : DbSource {
    init {
        // Android's memory-mapped files don't behave like desktop Java's; Jackcess has a switch for that.
        System.setProperty("com.healthmarketscience.jackcess.brokenNio", "true")
    }

    private val db: Database = DatabaseBuilder(file).setReadOnly(!writable).setAutoSync(true).open()

    // Jackcess tables are read with an iterator; keep one per table so "load more" continues where it stopped.
    private var iterTable: String? = null
    private var iter: Iterator<Row>? = null
    private var iterPos = 0

    override fun tables(): List<String> = db.tableNames.sortedBy { it.lowercase() }
    override fun columns(table: String): List<String> = db.getTable(table).columns.map { it.name }
    override fun rowCount(table: String): Long = db.getTable(table).rowCount.toLong()

    override fun rows(table: String, offset: Int, limit: Int): List<DbRow> {
        if (iterTable != table || offset < iterPos) {
            iter = db.getTable(table).iterator()
            iterTable = table
            iterPos = 0
        }
        val it = iter ?: return emptyList()
        val cols = columns(table)
        while (iterPos < offset && it.hasNext()) { it.next(); iterPos++ }
        val out = ArrayList<DbRow>()
        while (out.size < limit && it.hasNext()) {
            val row = it.next()
            iterPos++
            val values = cols.map { c -> row[c] }
            out.add(DbRow(
                id = if (writable) row.id else null,
                cells = values.map(::cellText),
                nulls = values.indices.filter { values[it] == null }.toSet(),
                blobs = values.indices.filter { values[it] is ByteArray }.toSet(),
            ))
        }
        return out
    }

    private fun resetIter() { iterTable = null; iter = null; iterPos = 0 }

    override fun editInfo(table: String): TableEdit {
        if (!writable) return TableEdit(false)
        val cols = db.getTable(table).columns.map { DbColumn(it.name, it.type.name.lowercase(), canType(it)) }
        return TableEdit(cols.any { it.editable }, null, cols)
    }

    private fun canType(c: Column): Boolean = !c.isAutoNumber && !c.isCalculated && c.type in TYPED

    override fun update(table: String, id: Any, column: String, value: String?) {
        val t = db.getTable(table)
        val col = t.getColumn(column)
        if (!canType(col)) throw BadValueException(column, "locked")
        val cursor = CursorBuilder.createCursor(t)
        if (!cursor.findRow(id as RowId)) throw DbRefusedException("row not found")
        val row = cursor.currentRow
        row[column] = value?.let { toValue(col, it) }
        refuse { cursor.updateCurrentRowFromMap(row) }
        resetIter()
    }

    override fun insert(table: String, values: Map<String, String>) {
        val t = db.getTable(table)
        val map = HashMap<String, Any?>()
        for ((name, v) in values) {
            if (v.isBlank()) continue
            val col = t.getColumn(name)
            if (!canType(col)) continue
            map[name] = toValue(col, v)
        }
        refuse { t.addRowFromMap(map) }
        resetIter()
    }

    override fun delete(table: String, id: Any) {
        val cursor = CursorBuilder.createCursor(db.getTable(table))
        if (!cursor.findRow(id as RowId)) throw DbRefusedException("row not found")
        refuse { cursor.deleteCurrentRow() }
        resetIter()
    }

    private inline fun refuse(block: () -> Unit) {
        try {
            block()
        } catch (e: BadValueException) {
            throw e
        } catch (e: java.io.IOException) {
            throw DbRefusedException(e.message)
        } catch (e: IllegalArgumentException) {
            throw DbRefusedException(e.message)
        } catch (e: IllegalStateException) {
            throw DbRefusedException(e.message)
        }
    }

    private fun builder(c: NewColumn) = com.healthmarketscience.jackcess.ColumnBuilder(c.name, c.type.access)
        .apply { if (c.type.access == DataType.TEXT) setLengthInUnits(255) }

    override fun createTable(name: String, columns: List<NewColumn>) {
        refuse { com.healthmarketscience.jackcess.TableBuilder(name).addColumns(columns.map(::builder)).toTable(db) }
        resetIter()
    }

    override fun addColumn(table: String, column: NewColumn) {
        refuse { builder(column).addToTable(db.getTable(table)) }
        resetIter()
    }

    override fun close() = db.close()

    companion object {
        private val TYPED = setOf(
            DataType.TEXT, DataType.MEMO, DataType.BYTE, DataType.INT, DataType.LONG, DataType.BIG_INT,
            DataType.FLOAT, DataType.DOUBLE, DataType.MONEY, DataType.NUMERIC, DataType.BOOLEAN,
            DataType.SHORT_DATE_TIME, DataType.EXT_DATE_TIME, DataType.GUID,
        )

        /** Turns typed text into the value the column holds. Throws [BadValueException] when it doesn't fit. */
        fun toValue(c: Column, text: String): Any {
            val t = text.trim()
            fun bad(kind: String): Nothing = throw BadValueException(c.name, kind)
            return when (c.type) {
                DataType.TEXT -> text.also { if (c.lengthInUnits > 0 && it.length > c.lengthInUnits) bad("length:${c.lengthInUnits}") }
                DataType.MEMO -> text
                DataType.BYTE -> t.toIntOrNull()?.takeIf { it in 0..255 }?.toByte() ?: bad("number")
                DataType.INT -> t.toShortOrNull() ?: bad("number")
                DataType.LONG -> t.toIntOrNull() ?: bad("number")
                DataType.BIG_INT -> t.toLongOrNull() ?: bad("number")
                DataType.FLOAT -> t.toFloatOrNull() ?: bad("number")
                DataType.DOUBLE -> t.toDoubleOrNull() ?: bad("number")
                DataType.MONEY, DataType.NUMERIC -> t.toBigDecimalOrNull() ?: bad("number")
                DataType.BOOLEAN -> when (t.lowercase()) {
                    "true", "yes", "1", "כן", "אמת" -> true
                    "false", "no", "0", "לא", "שקר" -> false
                    else -> bad("yesno")
                }
                DataType.SHORT_DATE_TIME, DataType.EXT_DATE_TIME -> parseDate(t) ?: bad("date")
                DataType.GUID -> t.takeIf { Regex("\\{?[0-9a-fA-F-]{36}}?").matches(it) }?.let { if (it.startsWith("{")) it else "{$it}" } ?: bad("guid")
                else -> bad("locked")
            }
        }

        private fun parseDate(t: String): LocalDateTime? =
            runCatching { LocalDateTime.parse(t.replace(' ', 'T')) }.getOrNull()
                ?: runCatching { LocalDate.parse(t).atStartOfDay() }.getOrNull()
                ?: runCatching { LocalDate.of(1899, 12, 30).atTime(LocalTime.parse(t)) }.getOrNull()

    }
}

/** SQLite databases, always opened from a private copy so the original is never touched until Save. */
class SqliteSource(file: File, private val writable: Boolean = false) : DbSource {
    private val db = SQLiteDatabase.openDatabase(
        file.path, null,
        (if (writable) SQLiteDatabase.OPEN_READWRITE else SQLiteDatabase.OPEN_READONLY) or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
    ).also { d ->
        if (writable) {
            // Every change goes straight into the main file (no -wal / -journal file left behind), so the
            // file's bytes are the whole database when we save it.
            runCatching { d.disableWriteAheadLogging() }
            runCatching { d.rawQuery("PRAGMA journal_mode=DELETE", null).use { it.moveToFirst() } }
        }
    }

    private fun q(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

    /** Name to read a row's id with, or null when the table has none (views, WITHOUT ROWID tables). */
    private val idNames = HashMap<String, String?>()

    private fun idName(table: String): String? = idNames.getOrPut(table) {
        if (!writable) return@getOrPut null
        val isTable = db.rawQuery("SELECT type FROM sqlite_master WHERE name=?", arrayOf(table)).use { it.moveToFirst() && it.getString(0) == "table" }
        if (!isTable) return@getOrPut null
        val cols = columns(table).map { it.lowercase() }.toSet()
        val name = listOf("rowid", "_rowid_", "oid").firstOrNull { it !in cols } ?: return@getOrPut null
        val ok = runCatching { db.rawQuery("SELECT $name FROM ${q(table)} LIMIT 1", null).use { true } }.getOrDefault(false)
        if (ok) name else null
    }

    override fun tables(): List<String> = db.rawQuery(
        "SELECT name FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name COLLATE NOCASE", null,
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    override fun columns(table: String): List<String> =
        db.rawQuery("SELECT * FROM ${q(table)} LIMIT 0", null).use { it.columnNames.toList() }

    override fun rowCount(table: String): Long =
        db.rawQuery("SELECT COUNT(*) FROM ${q(table)}", null).use { if (it.moveToFirst()) it.getLong(0) else 0 }

    override fun rows(table: String, offset: Int, limit: Int): List<DbRow> {
        val id = idName(table)
        val sql = if (id != null) "SELECT $id, * FROM ${q(table)} LIMIT $limit OFFSET $offset" else "SELECT * FROM ${q(table)} LIMIT $limit OFFSET $offset"
        return db.rawQuery(sql, null).use { c ->
            val first = if (id != null) 1 else 0
            buildList {
                while (c.moveToNext()) {
                    val idx = (first until c.columnCount)
                    add(DbRow(
                        id = if (id != null) c.getLong(0) else null,
                        cells = idx.map { i -> cell(c, i) },
                        nulls = idx.filter { c.getType(it) == Cursor.FIELD_TYPE_NULL }.map { it - first }.toSet(),
                        blobs = idx.filter { c.getType(it) == Cursor.FIELD_TYPE_BLOB }.map { it - first }.toSet(),
                    ))
                }
            }
        }
    }

    private fun cell(c: Cursor, i: Int): String = try {
        when (c.getType(i)) {
            Cursor.FIELD_TYPE_NULL -> ""
            Cursor.FIELD_TYPE_BLOB -> "[${c.getBlob(i).size} bytes]"
            Cursor.FIELD_TYPE_FLOAT -> cellText(c.getDouble(i))
            else -> c.getString(i) ?: ""
        }
    } catch (e: Exception) {
        "?" // e.g. a blob bigger than the cursor window
    }

    override fun editInfo(table: String): TableEdit {
        if (!writable) return TableEdit(false)
        val types = db.rawQuery("PRAGMA table_info(${q(table)})", null).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(1), c.getString(2) ?: "") }
        }
        val cols = columns(table).map { DbColumn(it, types[it]?.lowercase() ?: "", true) }
        return if (idName(table) == null) TableEdit(false, com.allfiles.app.R.string.db_table_locked, cols) else TableEdit(true, null, cols)
    }

    // SQLite converts text to the column's type by itself ("42" becomes a number in an INTEGER column).
    override fun update(table: String, id: Any, column: String, value: String?) {
        val name = idName(table) ?: throw DbRefusedException("no row id")
        val cv = ContentValues().apply { if (value == null) putNull(column) else put(column, value) }
        refuse { db.update(q(table), cv, "$name=?", arrayOf(id.toString())) }
    }

    override fun insert(table: String, values: Map<String, String>) {
        val cv = ContentValues()
        values.forEach { (k, v) -> if (v.isNotBlank()) cv.put(k, v) }
        refuse {
            if (cv.size() == 0) db.execSQL("INSERT INTO ${q(table)} DEFAULT VALUES")
            else db.insertOrThrow(q(table), null, cv)
        }
    }

    override fun delete(table: String, id: Any) {
        val name = idName(table) ?: throw DbRefusedException("no row id")
        refuse { db.delete(q(table), "$name=?", arrayOf(id.toString())) }
    }

    override fun createTable(name: String, columns: List<NewColumn>) = refuse { db.execSQL(DbShape.createSql(name, columns)) }

    override fun addColumn(table: String, column: NewColumn) = refuse { db.execSQL(DbShape.addSql(table, column)) }

    private inline fun refuse(block: () -> Unit) {
        try {
            block()
        } catch (e: android.database.SQLException) {
            throw DbRefusedException(e.message)
        }
    }

    override fun close() = db.close()

    companion object {
        /** Checks a saved database file: it opens, passes SQLite's own check, and has [tables]. */
        fun check(file: File, tables: List<String>, counts: Map<String, Long>): Boolean = runCatching {
            SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS).use { d ->
                val ok = d.rawQuery("PRAGMA integrity_check", null).use { it.moveToFirst() && it.getString(0) == "ok" }
                val s = SqliteSourceCheck(d)
                ok && s.tables() == tables && counts.all { (t, n) -> s.count(t) == n }
            }
        }.getOrDefault(false)
    }

    private class SqliteSourceCheck(val d: SQLiteDatabase) {
        fun tables(): List<String> = d.rawQuery(
            "SELECT name FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name COLLATE NOCASE", null,
        ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
        fun count(t: String): Long = d.rawQuery("SELECT COUNT(*) FROM \"" + t.replace("\"", "\"\"") + "\"", null).use { if (it.moveToFirst()) it.getLong(0) else -1 }
    }
}

/** Checks a saved Access file: it opens and has the same tables and row counts. */
fun checkAccess(file: File, tables: List<String>, counts: Map<String, Long>): Boolean = runCatching {
    System.setProperty("com.healthmarketscience.jackcess.brokenNio", "true")
    DatabaseBuilder(file).setReadOnly(true).open().use { d ->
        d.tableNames.sortedBy { it.lowercase() } == tables && counts.all { (t, n) -> d.getTable(t).rowCount.toLong() == n }
    }
}.getOrDefault(false)
