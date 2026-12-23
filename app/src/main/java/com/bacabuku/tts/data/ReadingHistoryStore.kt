package com.bacabuku.tts.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.database.sqlite.SQLiteException
import org.json.JSONArray

data class ReadingHistoryEntry(
    val uri: String,
    val fileName: String,
    val mimeType: String?,
    val pageCount: Int,
    val currentPageIndex: Int,
    val usedOcr: Boolean,
    val updatedAt: Long
)

data class CachedDocument(
    val entry: ReadingHistoryEntry,
    val pages: List<String>,
    val sourceType: String
)

class ReadingHistoryStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_DOCUMENTS (
                $COLUMN_URI TEXT PRIMARY KEY NOT NULL,
                $COLUMN_FILE_NAME TEXT NOT NULL,
                $COLUMN_MIME_TYPE TEXT,
                $COLUMN_PAGES TEXT NOT NULL,
                $COLUMN_PAGE_COUNT INTEGER NOT NULL,
                $COLUMN_CURRENT_PAGE INTEGER NOT NULL DEFAULT 0,
                $COLUMN_USED_OCR INTEGER NOT NULL DEFAULT 0,
                $COLUMN_SOURCE_TYPE TEXT NOT NULL,
                $COLUMN_UPDATED_AT INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 1) onCreate(db)
    }

    fun getDocument(uri: String): CachedDocument? =
        readableDatabase.query(
            TABLE_DOCUMENTS,
            null,
            "$COLUMN_URI = ?",
            arrayOf(uri),
            null,
            null,
            null
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null

            val pages = JSONArray(cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_PAGES)))
            val pageTexts = List(pages.length()) { index -> pages.getString(index) }
            val entry = cursor.toHistoryEntry()
            CachedDocument(
                entry = entry,
                pages = pageTexts,
                sourceType = cursor.getString(cursor.getColumnIndexOrThrow(COLUMN_SOURCE_TYPE))
            )
        }

    fun getHistory(): List<ReadingHistoryEntry> =
        readableDatabase.query(
            TABLE_DOCUMENTS,
            arrayOf(
                COLUMN_URI,
                COLUMN_FILE_NAME,
                COLUMN_MIME_TYPE,
                COLUMN_PAGE_COUNT,
                COLUMN_CURRENT_PAGE,
                COLUMN_USED_OCR,
                COLUMN_UPDATED_AT
            ),
            null,
            null,
            null,
            null,
            "$COLUMN_UPDATED_AT DESC"
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.toHistoryEntry())
            }
        }

    fun saveDocument(
        uri: String,
        fileName: String,
        mimeType: String?,
        pages: List<String>,
        currentPageIndex: Int,
        usedOcr: Boolean,
        sourceType: String
    ) {
        val pageArray = JSONArray().apply { pages.forEach { put(it) } }
        val values = ContentValues().apply {
            put(COLUMN_URI, uri)
            put(COLUMN_FILE_NAME, fileName)
            put(COLUMN_MIME_TYPE, mimeType)
            put(COLUMN_PAGES, pageArray.toString())
            put(COLUMN_PAGE_COUNT, pages.size)
            put(COLUMN_CURRENT_PAGE, currentPageIndex)
            put(COLUMN_USED_OCR, if (usedOcr) 1 else 0)
            put(COLUMN_SOURCE_TYPE, sourceType)
            put(COLUMN_UPDATED_AT, System.currentTimeMillis())
        }
        val rowId = writableDatabase.insertWithOnConflict(
            TABLE_DOCUMENTS,
            null,
            values,
            SQLiteDatabase.CONFLICT_REPLACE
        )
        if (rowId == -1L) throw SQLiteException("Gagal menyimpan dokumen ke riwayat")
    }

    fun updateProgress(uri: String, currentPageIndex: Int) {
        val values = ContentValues().apply {
            put(COLUMN_CURRENT_PAGE, currentPageIndex)
            put(COLUMN_UPDATED_AT, System.currentTimeMillis())
        }
        writableDatabase.update(
            TABLE_DOCUMENTS,
            values,
            "$COLUMN_URI = ?",
            arrayOf(uri)
        )
    }

    private fun android.database.Cursor.toHistoryEntry() = ReadingHistoryEntry(
        uri = getString(getColumnIndexOrThrow(COLUMN_URI)),
        fileName = getString(getColumnIndexOrThrow(COLUMN_FILE_NAME)),
        mimeType = getString(getColumnIndexOrThrow(COLUMN_MIME_TYPE)),
        pageCount = getInt(getColumnIndexOrThrow(COLUMN_PAGE_COUNT)),
        currentPageIndex = getInt(getColumnIndexOrThrow(COLUMN_CURRENT_PAGE)),
        usedOcr = getInt(getColumnIndexOrThrow(COLUMN_USED_OCR)) != 0,
        updatedAt = getLong(getColumnIndexOrThrow(COLUMN_UPDATED_AT))
    )

    private companion object {
        const val DATABASE_NAME = "reading_history.db"
        const val DATABASE_VERSION = 1
        const val TABLE_DOCUMENTS = "documents"
        const val COLUMN_URI = "uri"
        const val COLUMN_FILE_NAME = "file_name"
        const val COLUMN_MIME_TYPE = "mime_type"
        const val COLUMN_PAGES = "pages"
        const val COLUMN_PAGE_COUNT = "page_count"
        const val COLUMN_CURRENT_PAGE = "current_page"
        const val COLUMN_USED_OCR = "used_ocr"
        const val COLUMN_SOURCE_TYPE = "source_type"
        const val COLUMN_UPDATED_AT = "updated_at"
    }
}
