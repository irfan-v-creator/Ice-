package com.example.data.local

import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.MessageDigest
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class DbIntegrityReport(
  val integrityOk: Boolean,
  val integrityMessage: String,
  val foreignKeyViolationCount: Int,
  val journalMode: String = "unknown"
) {
  val isHealthy: Boolean
    get() = integrityOk && foreignKeyViolationCount == 0

  val isWalActive: Boolean
    get() = journalMode.equals("WAL", ignoreCase = true)
}

/**
 * Provides deterministic per-UID database naming, SQLite integrity & FK verification,
 * and safe WAL checkpointing/closure without aborting active transactions.
 */
object DatabaseIntegrityManager {

  fun uidToSafeHash(uid: String): String {
    val trimmed = uid.trim()
    require(trimmed.isNotEmpty()) { "Authenticated UID must not be blank when deriving database name." }
    val digest = MessageDigest.getInstance("SHA-256").digest(trimmed.toByteArray(Charsets.UTF_8))
    return digest.take(12).joinToString("") { "%02x".format(it) }
  }

  fun uidBusinessDbName(uid: String): String = "icetrack_db_${uidToSafeHash(uid)}.db"

  fun uidSyncDbName(uid: String): String = "icetrack_sync_${uidToSafeHash(uid)}.db"

  fun readJournalMode(db: SupportSQLiteDatabase): String {
    return runCatching {
      db.query("PRAGMA journal_mode").use { cursor ->
        if (cursor.moveToFirst()) (cursor.getString(0) ?: "unknown").uppercase() else "unknown"
      }
    }.getOrDefault("unknown")
  }

  fun verifyIntegrity(db: SupportSQLiteDatabase): DbIntegrityReport {
    val integrityMsg = db.query("PRAGMA integrity_check").use { cursor ->
      if (cursor.moveToFirst()) cursor.getString(0) ?: "unknown" else "empty"
    }
    val integrityOk = integrityMsg.equals("ok", ignoreCase = true)

    var fkViolations = 0
    db.query("PRAGMA foreign_key_check").use { cursor ->
      while (cursor.moveToNext()) {
        fkViolations++
      }
    }

    val journalMode = readJournalMode(db)

    return DbIntegrityReport(
      integrityOk = integrityOk,
      integrityMessage = integrityMsg,
      foreignKeyViolationCount = fkViolations,
      journalMode = journalMode
    )
  }

  internal fun awaitExecutorsIdle(
    queryExecutor: TrackingExecutorService,
    transactionExecutor: TrackingExecutorService,
    timeoutMs: Long = 3_000L
  ): Boolean {
    val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0L))
    while (true) {
      val remainingQueryMs = TimeUnit.NANOSECONDS.toMillis((deadlineNs - System.nanoTime()).coerceAtLeast(0L))
      if (!queryExecutor.awaitIdle(remainingQueryMs)) return false
      val remainingTxMs = TimeUnit.NANOSECONDS.toMillis((deadlineNs - System.nanoTime()).coerceAtLeast(0L))
      if (!transactionExecutor.awaitIdle(remainingTxMs)) return false
      if (queryExecutor.activeTaskCount() == 0 && transactionExecutor.activeTaskCount() == 0) {
        return true
      }
      if (System.nanoTime() >= deadlineNs) return false
    }
  }

  fun closeSafely(db: RoomDatabase): Result<Unit> {
    return try {
      if (!db.isOpen) {
        return Result.success(Unit)
      }
      if (db.inTransaction()) {
        return Result.failure(
          IllegalStateException("Cannot close database while an active SQLite transaction is running.")
        )
      }
      val writable = db.openHelper.writableDatabase
      if (writable.inTransaction()) {
        return Result.failure(
          IllegalStateException("Cannot checkpoint WAL while writable database is in transaction.")
        )
      }
      writable.query("PRAGMA wal_checkpoint(TRUNCATE)").use { cursor ->
        if (cursor.moveToFirst()) {
          val busy = cursor.getInt(0)
          if (busy != 0) {
            return Result.failure(
              IllegalStateException("SQLite WAL checkpoint reported busy readers/writers (busy=$busy).")
            )
          }
        }
      }
      db.close()
      Result.success(Unit)
    } catch (e: Throwable) {
      Result.failure(e)
    }
  }
}

/**
 * Wraps a real asynchronous [ExecutorService] to track in-flight Room query/transaction tasks
 * so session shutdown can deterministically wait for active operations to finish before
 * WAL checkpointing and [RoomDatabase.close], without arbitrary sleeps or main-thread blocking.
 */
internal class TrackingExecutorService(
  private val delegate: ExecutorService
) : AbstractExecutorService() {
  private val lock = ReentrantLock()
  private val idleCondition = lock.newCondition()
  private var inFlightCount: Int = 0

  override fun execute(command: Runnable) {
    lock.withLock {
      inFlightCount++
    }
    try {
      delegate.execute {
        try {
          command.run()
        } finally {
          lock.withLock {
            inFlightCount--
            if (inFlightCount <= 0) {
              inFlightCount = 0
              idleCondition.signalAll()
            }
          }
        }
      }
    } catch (t: Throwable) {
      lock.withLock {
        inFlightCount--
        if (inFlightCount <= 0) {
          inFlightCount = 0
          idleCondition.signalAll()
        }
      }
      throw t
    }
  }

  /**
   * Event-driven wait until all currently queued and running tasks complete, or [timeoutMs] elapses.
   * Must be invoked off the Main thread (e.g. Dispatchers.IO).
   */
  fun awaitIdle(timeoutMs: Long): Boolean {
    var remainingNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0L))
    lock.withLock {
      while (inFlightCount > 0) {
        if (remainingNanos <= 0L) {
          return false
        }
        remainingNanos = idleCondition.awaitNanos(remainingNanos)
      }
      return true
    }
  }

  fun activeTaskCount(): Int = lock.withLock { inFlightCount }

  override fun shutdown() = delegate.shutdown()
  override fun shutdownNow(): MutableList<Runnable> = delegate.shutdownNow()
  override fun isShutdown(): Boolean = delegate.isShutdown
  override fun isTerminated(): Boolean = delegate.isTerminated
  override fun awaitTermination(timeout: Long, unit: TimeUnit): Boolean =
    delegate.awaitTermination(timeout, unit)

  companion object {
    fun createAsyncPool(prefix: String, threads: Int): TrackingExecutorService {
      val counter = AtomicInteger(1)
      val factory = ThreadFactory { runnable ->
        Thread(runnable, "$prefix-${counter.getAndIncrement()}").apply {
          isDaemon = true
        }
      }
      val pool = if (threads <= 1) {
        Executors.newSingleThreadExecutor(factory)
      } else {
        Executors.newFixedThreadPool(threads, factory)
      }
      return TrackingExecutorService(pool)
    }
  }
}
