package com.allfiles.app.files.db

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.healthmarketscience.jackcess.Database
import com.healthmarketscience.jackcess.DatabaseBuilder
import com.healthmarketscience.jackcess.Row
import java.io.Closeable
import java.io.File

/** A read-only database: its tables, their columns and their rows a page at a time. */
interface DbSource : Closeable {
    fun tables(): List<String>
    fun columns(table: String): List<String>
    fun rowCount(table: String): Long

    /** Rows [offset] .. [offset] + [limit] as display text. */
    fun rows(table: String, offset: Int, limit: Int): List<List<String>>
}

fun cellText(v: Any?): String = when (v) {
    null -> ""
    is ByteArray -> "[${v.size} bytes]"
    is Double -> if (v == Math.rint(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
    else -> v.toString()
}

/** Microsoft Access .mdb / .accdb through Jackcess (opened read-only from a private copy). */
class AccessSource(file: File) : DbSource {
    init {
        // Android's memory-mapped files don't behave like desktop Java's; Jackcess has a switch for that.
        System.setProperty("com.healthmarketscience.jackcess.brokenNio", "true")
    }

    private val db: Database = DatabaseBuilder(file).setReadOnly(true).open()

    // Jackcess tables are read with an iterator; keep one per table so "load more" continues where it stopped.
    private var iterTable: String? = null
    private var iter: Iterator<Row>? = null
    private var iterPos = 0

    override fun tables(): List<String> = db.tableNames.sortedBy { it.lowercase() }
    override fun columns(table: String): List<String> = db.getTable(table).columns.map { it.name }
    override fun rowCount(table: String): Long = db.getTable(table).rowCount.toLong()

    override fun rows(table: String, offset: Int, limit: Int): List<List<String>> {
        if (iterTable != table || offset < iterPos) {
            iter = db.getTable(table).iterator()
            iterTable = table
            iterPos = 0
        }
        val it = iter ?: return emptyList()
        val cols = columns(table)
        while (iterPos < offset && it.hasNext()) { it.next(); iterPos++ }
        val out = ArrayList<List<String>>()
        while (out.size < limit && it.hasNext()) {
            val row = it.next()
            iterPos++
            out.add(cols.map { c -> cellText(row[c]) })
        }
        return out
    }

    override fun close() = db.close()
}

/** SQLite databases (opened read-only from a private copy, so the original is never touched). */
class SqliteSource(file: File) : DbSource {
    private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS)

    private fun q(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

    override fun tables(): List<String> = db.rawQuery(
        "SELECT name FROM sqlite_master WHERE type IN ('table','view') AND name NOT LIKE 'sqlite_%' ORDER BY name COLLATE NOCASE", null,
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    override fun columns(table: String): List<String> =
        db.rawQuery("SELECT * FROM ${q(table)} LIMIT 0", null).use { it.columnNames.toList() }

    override fun rowCount(table: String): Long =
        db.rawQuery("SELECT COUNT(*) FROM ${q(table)}", null).use { if (it.moveToFirst()) it.getLong(0) else 0 }

    override fun rows(table: String, offset: Int, limit: Int): List<List<String>> =
        db.rawQuery("SELECT * FROM ${q(table)} LIMIT $limit OFFSET $offset", null).use { c ->
            buildList {
                while (c.moveToNext()) add((0 until c.columnCount).map { i -> cell(c, i) })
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

    override fun close() = db.close()
}
