package com.nexora.pos.core.database

import com.nexora.pos.core.database.entity.DocumentSequenceEntity
import com.nexora.pos.core.domain.model.DEFAULT_TIMEZONE_ID
import java.util.Calendar
import java.util.TimeZone

/**
 * Atomic document sequence helper & API-24-safe Asia/Yangon (UTC+06:30) period boundaries.
 *
 * Uses java.util.Calendar + TimeZone so minSdk 24 runs cleanly without requiring coreLibraryDesugaring.
 */
object DatabaseSupport {

    const val SEQ_RECEIPT = "RECEIPT"
    const val SEQ_PO = "PO"
    const val SEQ_REFUND = "REFUND"
    const val SEQ_Z_REPORT = "Z_REPORT"

    /** Must be called inside Room withTransaction { ... }. */
    suspend fun nextDocumentNumber(
        db: NexoraDatabase,
        sequenceKey: String,
        prefix: String,
        padDigits: Int = 6
    ): String {
        val dao = db.closingAndMetaDao()
        val current = dao.getSequence(sequenceKey)?.nextNumber ?: 1L
        dao.upsertSequence(DocumentSequenceEntity(sequenceKey = sequenceKey, nextNumber = current + 1L))
        return "$prefix-${current.toString().padStart(padDigits, '0')}"
    }

    /** Returns true if [epochMs] falls within an already-closed Z-Report period. */
    suspend fun isInClosedPeriod(db: NexoraDatabase, epochMs: Long): Boolean {
        val latest = db.closingAndMetaDao().getLatestClosing() ?: return false
        return epochMs <= latest.periodEndEpochMs
    }
}

object YangonTimeBounds {

    private fun calendarFor(epochMs: Long, timezoneId: String = DEFAULT_TIMEZONE_ID): Calendar =
        Calendar.getInstance(TimeZone.getTimeZone(timezoneId)).apply {
            timeInMillis = epochMs
        }

    fun dayBounds(epochMs: Long, timezoneId: String = DEFAULT_TIMEZONE_ID): Pair<Long, Long> {
        val cal = calendarFor(epochMs, timezoneId)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, 1)
        val end = cal.timeInMillis - 1L
        return start to end
    }

    fun weekBounds(epochMs: Long, timezoneId: String = DEFAULT_TIMEZONE_ID): Pair<Long, Long> {
        val cal = calendarFor(epochMs, timezoneId)
        cal.firstDayOfWeek = Calendar.MONDAY
        cal.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        cal.add(Calendar.DAY_OF_MONTH, 7)
        val end = cal.timeInMillis - 1L
        return start to end
    }

    fun monthBounds(epochMs: Long, timezoneId: String = DEFAULT_TIMEZONE_ID): Pair<Long, Long> {
        val cal = calendarFor(epochMs, timezoneId)
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        cal.add(Calendar.MONTH, 1)
        val end = cal.timeInMillis - 1L
        return start to end
    }

    fun yearBounds(epochMs: Long, timezoneId: String = DEFAULT_TIMEZONE_ID): Pair<Long, Long> {
        val cal = calendarFor(epochMs, timezoneId)
        cal.set(Calendar.MONTH, Calendar.JANUARY)
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        val start = cal.timeInMillis
        cal.add(Calendar.YEAR, 1)
        val end = cal.timeInMillis - 1L
        return start to end
    }

    /** Expands an arbitrary start/end epoch range to full Asia/Yangon business days. */
    fun customRangeBounds(
        startEpochMs: Long,
        endEpochMs: Long,
        timezoneId: String = DEFAULT_TIMEZONE_ID
    ): Pair<Long, Long> {
        require(startEpochMs <= endEpochMs) { "Start date must be <= end date" }
        val start = dayBounds(startEpochMs, timezoneId).first
        val end = dayBounds(endEpochMs, timezoneId).second
        return start to end
    }
}
