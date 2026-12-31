package com.xiyunmn.cwmhook.feature.readtime

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.xiyunmn.cwmhook.host.reader.ReaderAccount
import org.json.JSONArray
import java.io.File

/** 只由本代的串行后台队列访问。宿主的 readTimes 由宿主独占。 */
internal class ReadTimeStore(context: Context) : SQLiteOpenHelper(
    context, File(context.noBackupFilesDir, "cwmhook_readtime.db").path, null, 4,
) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE intervals(
                account TEXT NOT NULL, book TEXT NOT NULL, title TEXT NOT NULL, kind TEXT NOT NULL,
                start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL,
                PRIMARY KEY(account, book, kind, start_ms))"""
        )
        db.execSQL("CREATE INDEX timeline ON intervals(account, end_ms)")
        db.execSQL(
            """CREATE TABLE reports(
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                account TEXT NOT NULL, book TEXT NOT NULL, title TEXT NOT NULL, kind TEXT NOT NULL,
                start_ms INTEGER NOT NULL, end_ms INTEGER NOT NULL, seconds INTEGER NOT NULL,
                source TEXT NOT NULL, state TEXT NOT NULL, sent_ms INTEGER NOT NULL DEFAULT 0,
                code INTEGER, tip TEXT, hidden INTEGER NOT NULL DEFAULT 0)"""
        )
        db.execSQL("CREATE INDEX report_time ON reports(account, end_ms)")
        db.execSQL("CREATE INDEX report_book ON reports(account, book, end_ms)")
        createPreferences(db)
    }

    private fun createPreferences(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE preferences(
                account TEXT PRIMARY KEY, automatic INTEGER NOT NULL, minutes INTEGER NOT NULL,
                library TEXT, since_ms INTEGER NOT NULL)"""
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) db.execSQL("ALTER TABLE reports ADD COLUMN hidden INTEGER NOT NULL DEFAULT 0")
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE preferences RENAME TO old_preferences")
            createPreferences(db)
            val manual = if (oldVersion >= 3) "manual" else "NULL"
            db.rawQuery("SELECT account,automatic,minutes,since_ms,books,$manual FROM old_preferences", null).use { rows ->
                while (rows.moveToNext()) {
                    val account = rows.getString(0)
                    val ids = JSONArray(rows.getString(4))
                    val library = ReportLibrary.decode(rows.getString(5)).mergeLegacy(
                        List(ids.length()) { ids.getString(it) },
                    ) { id ->
                        db.rawQuery(
                            """SELECT title FROM (
                                SELECT title,end_ms FROM intervals WHERE account=? AND book=?
                                UNION ALL SELECT title,end_ms FROM reports WHERE account=? AND book=?
                            ) WHERE title<>'' ORDER BY end_ms DESC LIMIT 1""",
                            arrayOf(account, id, account, id),
                        ).use { if (it.moveToFirst()) it.getString(0) else "" }
                    }
                    db.execSQL(
                        "INSERT INTO preferences(account,automatic,minutes,since_ms,library) VALUES(?,?,?,?,?)",
                        arrayOf<Any>(account, rows.getInt(1), rows.getInt(2).takeIf { it in 1..1440 } ?: 60,
                            rows.getLong(3), library.encode()),
                    )
                }
            }
            db.execSQL("DROP TABLE old_preferences")
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        // 上轮进程结束时已发出的请求可能已经成功。等待明确证据，不能回到待提交。
        db.execSQL("UPDATE reports SET state='UNKNOWN' WHERE state='SENDING'")
        prune(db, ReadingPeriod(System.currentTimeMillis()))
    }

    private var prunedUntil = 0L
    private fun prune(db: SQLiteDatabase, period: ReadingPeriod) {
        db.delete("reports", "hidden=1 AND end_ms<=?", arrayOf(period.today.toString()))
        db.delete("intervals", "end_ms<=?", arrayOf(period.oldest.toString()))
        db.delete("reports", "end_ms<=? AND state NOT IN ('READY','QUEUED','SENDING','UNKNOWN')",
            arrayOf(period.oldest.toString()))
        prunedUntil = period.tomorrow
    }

    private inline fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val result = block(db)
            db.setTransactionSuccessful()
            return result
        } finally {
            db.endTransaction()
        }
    }

    fun begin(account: String, now: Long) {
        writableDatabase.execSQL(
            "INSERT OR IGNORE INTO preferences(account,automatic,minutes,since_ms) VALUES(?,0,60,?)",
            arrayOf<Any>(account, now)
        )
    }

    fun saveLibrary(account: String, library: ReportLibrary) = transaction { db ->
        begin(account, System.currentTimeMillis())
        db.execSQL("UPDATE preferences SET library=? WHERE account=?", arrayOf(library.encode(), account))
    }

    fun saveOptions(account: String, automatic: Boolean, minutes: Int) = transaction { db ->
        begin(account, System.currentTimeMillis())
        db.execSQL(
            "UPDATE preferences SET automatic=?,minutes=? WHERE account=?",
            arrayOf<Any>(if (automatic) 1 else 0, minutes, account),
        )
    }

    fun options(account: String): ReadTimeOptions = readableDatabase.rawQuery(
        "SELECT automatic,minutes,library FROM preferences WHERE account=?", arrayOf(account),
    ).use { rows ->
        if (!rows.moveToFirst()) ReadTimeOptions()
        else ReadTimeOptions(rows.getInt(0) == 1, rows.getInt(1), ReportLibrary.decode(rows.getString(2)))
    }

    fun clear(account: String, now: Long) = transaction { db ->
        db.delete("intervals", "account=?", arrayOf(account))
        // 保留当日目标结算和去重所需的时间、书号和状态。次日清理。
        db.delete("reports", "account=? AND (end_ms<=? OR state='READY' OR kind!='NOVEL')",
            arrayOf(account, ReadingPeriod(now).today.toString()))
        db.execSQL(
            """UPDATE reports SET hidden=1,title='',code=NULL,tip=NULL,sent_ms=0 WHERE account=?""",
            arrayOf(account),
        )
        db.execSQL("UPDATE preferences SET since_ms=?, automatic=0 WHERE account=?", arrayOf<Any>(now, account))
    }

    private fun values(book: ReadingBook, kind: ReadKind, start: Long, end: Long) = ContentValues().apply {
        put("account", book.account)
        put("book", book.id)
        put("title", book.title)
        put("kind", kind.name)
        put("start_ms", start)
        put("end_ms", end)
    }

    fun append(parts: List<ReadingInterval>) = transaction { db ->
        val now = System.currentTimeMillis()
        if (now >= prunedUntil) prune(db, ReadingPeriod(now))
        for (part in parts) {
            val args = arrayOf(part.book.account, part.book.id, part.kind.name, part.start.toString())
            // 同一会话的定时落盘点首尾相接，详情页只需一行。
            val updated = db.update(
                "intervals", ContentValues().apply { put("end_ms", part.end) },
                "account=? AND book=? AND kind=? AND end_ms=?", args,
            )
            if (updated == 0) {
                db.insertWithOnConflict("intervals", null, values(part.book, part.kind, part.start, part.end),
                    SQLiteDatabase.CONFLICT_IGNORE)
            }
        }
    }

    fun ready(parts: List<ReadingInterval>) = transaction { db ->
        for (part in parts) {
            val seconds = ((part.end - part.start) / 1000).toInt()
            if (seconds <= 0 || part.kind != ReadKind.NOVEL) continue
            val end = part.end / 1000 * 1000
            val start = end - seconds * 1000L
            val args = arrayOf(part.book.account, part.book.id, end.toString(), start.toString())
            val overlap = db.rawQuery(
                "SELECT 1 FROM reports WHERE account=? AND book=? AND start_ms<? AND end_ms>? LIMIT 1", args
            ).use { it.moveToFirst() }
            if (!overlap) insertReady(db, part.book, start, end)
        }
    }

    private fun insertReady(db: SQLiteDatabase, book: ReadingBook, start: Long, end: Long) {
        if (end <= start) return
        db.insertOrThrow("reports", null, values(book, ReadKind.NOVEL, start, end).apply {
            put("seconds", (end - start) / 1000)
            put("source", ReportSource.MANUAL.name)
            put("state", ReportState.READY.name)
        })
    }

    fun hostStart(event: HostSubmission, now: Long): Long? = transaction { db ->
        val book = event.book
        val start = event.end - event.seconds * 1000L
        if (event.retry) {
            // 宿主缓存不含账号。只有原来观察到本账号入队且唯一匹配的记录可以归账。
            val ids = db.rawQuery(
                """SELECT id FROM reports WHERE account=? AND book=? AND end_ms=? AND seconds=?
                    AND (state='QUEUED' OR (source='RETRY' AND state IN ('FAILED','UNKNOWN'))) LIMIT 2""",
                arrayOf(book.account, book.id, event.end.toString(), event.seconds.toString()),
            ).use { it.collect { getLong(0) } }
            val id = ids.singleOrNull() ?: return@transaction null
            db.execSQL("UPDATE reports SET state='SENDING', source='RETRY', sent_ms=? WHERE id=?", arrayOf(now, id))
            return@transaction id
        }
        if (event.kind == ReadKind.NOVEL) {
            db.delete("reports", "account=? AND book=? AND state='READY' AND start_ms<? AND end_ms>?",
                arrayOf(book.account, book.id, event.end.toString(), start.toString()))
        }
        db.insertOrThrow("reports", null, values(book, event.kind, start, event.end).apply {
            put("seconds", event.seconds)
            put("source", ReportSource.HOST.name)
            put("state", ReportState.SENDING.name)
            put("sent_ms", now)
        })
    }

    /** 与预览分开复核，包含清空历史后仍保留的当日占用及宿主补传。 */
    fun claimManual(input: ManualReport, now: Long): ReadingReport? = transaction { db ->
        val account = input.book.account
        if (!input.validAt(now) || options(account).library.selected?.id != input.book.id) return@transaction null
        if (reports(account, input.start).any(input::conflictsWith)) return@transaction null
        val id = db.insertOrThrow("reports", null, values(input.book, ReadKind.NOVEL, input.start, input.end).apply {
            put("seconds", input.minutes * 60)
            put("source", ReportSource.MANUAL.name)
            put("state", ReportState.SENDING.name)
            put("sent_ms", now)
        })
        ReadingReport(id, input.book, input.start, input.end, input.minutes * 60,
            ReportSource.MANUAL, ReportState.SENDING, sentAt = now)
    }

    fun cancelManual(id: Long) {
        writableDatabase.delete("reports", "id=? AND source='MANUAL' AND state='SENDING'", arrayOf(id.toString()))
    }

    // 已确认的手动区间不能再次自动补足。未知结果先暂停自动补足，收到明确回执后再结算。
    fun finishManual(row: ReadingReport, state: ReportState, code: Int?, tip: String) = transaction { db ->
        finish(row.id, state, code, tip)
        if (state != ReportState.SUCCESS) return@transaction
        val candidates = db.rawQuery(
            """SELECT account,book,title,start_ms,end_ms,id FROM reports
                WHERE account=? AND kind='NOVEL' AND state='READY' AND start_ms<? AND end_ms>?""",
            arrayOf(row.book.account, row.end.toString(), row.start.toString()),
        ).use { cursor ->
            cursor.collect { getLong(5) to ReadingInterval(book(), ReadKind.NOVEL, getLong(3), getLong(4)) }
        }
        for ((id, part) in candidates) {
            db.delete("reports", "id=?", arrayOf(id.toString()))
            insertReady(db, part.book, part.start, row.start)
            insertReady(db, part.book, row.end, part.end)
        }
    }

    private fun superseded(db: SQLiteDatabase, row: ReadingReport): Boolean {
        val args = arrayOf(row.book.account, row.book.id, row.id.toString(), row.end.toString(), row.start.toString())
        val conflict = db.rawQuery(
            """SELECT 1 FROM reports WHERE account=? AND book=? AND id<>? AND kind='NOVEL' AND state!='FAILED'
                AND start_ms<? AND end_ms>? LIMIT 1""", args
        ).use { it.moveToFirst() }
        if (conflict) {
            db.delete("reports", "id=? AND state IN ('READY','SENDING')", arrayOf(row.id.toString()))
        }
        return conflict
    }

    fun claim(row: ReadingReport, source: ReportSource, now: Long): Boolean = transaction { db ->
        if (superseded(db, row)) return@transaction false
        val values = ContentValues().apply {
            put("state", ReportState.SENDING.name)
            put("sent_ms", now)
            put("source", source.name)
        }
        db.update(
            "reports", values, "account=? AND id=? AND state='READY' AND kind='NOVEL'",
            arrayOf(row.book.account, row.id.toString()),
        ) == 1
    }

    fun release(row: ReadingReport) = transaction { db ->
        if (!superseded(db, row)) {
            db.execSQL("UPDATE reports SET state='READY',sent_ms=0,source=? WHERE id=? AND state='SENDING'",
                arrayOf<Any>(row.source.name, row.id))
        }
    }

    fun finish(id: Long, state: ReportState, code: Int?, tip: String) {
        val values = ContentValues().apply {
            put("state", state.name)
            put("code", code)
            put("tip", tip.take(80))
        }
        writableDatabase.update("reports", values, "id=? AND state!='SUCCESS'", arrayOf(id.toString()))
    }

    private inline fun <T> Cursor.collect(read: Cursor.() -> T) = buildList {
        while (moveToNext()) add(read())
    }

    private fun Cursor.book() = ReadingBook(getString(0), getString(1), getString(2))

    fun reports(account: String, from: Long, includeReady: Boolean = false): List<ReadingReport> = readableDatabase.rawQuery(
        """SELECT account,book,title,start_ms,end_ms,seconds,source,state,sent_ms,code,tip,id,kind,hidden
            FROM reports WHERE account=? AND (end_ms>? ${if (includeReady) "OR state='READY'" else ""})
            ORDER BY end_ms DESC, id DESC""",
        arrayOf(account, from.toString())
    ).use { cursor ->
        cursor.collect {
            ReadingReport(
                getLong(11), book(), getLong(3), getLong(4), getInt(5),
                ReportSource.valueOf(getString(6)), ReportState.valueOf(getString(7)),
                getLong(8), if (isNull(9)) null else getInt(9), getString(10).orEmpty(),
                ReadKind.valueOf(getString(12)), getInt(13) != 0,
            )
        }
    }

    fun snapshot(account: String, live: List<ReadingInterval>, period: ReadingPeriod): ReadTimeSnapshot {
        val since = readableDatabase.rawQuery(
            "SELECT since_ms FROM preferences WHERE account=?", arrayOf(account)
        ).use { if (it.moveToFirst()) it.getLong(0) else 0L }
        val saved = readableDatabase.rawQuery(
            """SELECT account,book,title,kind,start_ms,end_ms FROM intervals
                WHERE account=? AND end_ms>? ORDER BY end_ms DESC""",
            arrayOf(account, period.oldest.toString()),
        ).use { cursor ->
            cursor.collect { ReadingInterval(book(), ReadKind.valueOf(getString(3)), getLong(4), getLong(5)) }
        }
        val intervals = live.filter { it.book.account == account } + saved
        val allReports = reports(account, period.oldest, includeReady = true)
        val records = allReports.filterNot { it.hidden }
        val books = (intervals.filter { it.kind == ReadKind.NOVEL }.map { it.book } +
            records.filter { it.kind == ReadKind.NOVEL }.map { it.book }).distinctBy { it.id }
        return ReadTimeSnapshot(
            account, ReaderAccount.signedIn(account), since, period.totals(period.today, intervals, records),
            period.totals(period.week, intervals, records), books, period.entries(intervals), records,
            options(account), status = "", busy = false, available = false,
            targetSeconds = period.totals(period.today, emptyList(), allReports).reportedSeconds,
            targetPending = period.waiting(allReports),
        )
    }
}
