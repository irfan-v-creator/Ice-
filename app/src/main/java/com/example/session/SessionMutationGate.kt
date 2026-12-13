package com.example.session

import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow

class MutationsFrozenException(
  message: String = "Session mutations are frozen while account sign-out or shutdown is in progress."
) : IllegalStateException(message)

sealed interface DrainResult {
  data object Drained : DrainResult
  data class TimedOut(val remainingActiveMutations: Int, val dbInTransaction: Boolean) : DrainResult
}

/**
 * Coordinates safe write gating per active user session.
 * Prevents new business mutations or local sync staging while sign-out/account-switch teardown runs,
 * and allows shutdown to wait until in-flight writes and SQLite transactions finish cleanly.
 */
class SessionMutationGate {
  private val frozen = AtomicBoolean(false)
  private val activeMutations = AtomicInteger(0)
  private val activeReads = AtomicInteger(0)
  private val stateLock = Any()
  private val localCommitFlow = MutableSharedFlow<Unit>(
    extraBufferCapacity = 1,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
  )
  val localDataMutations: Flow<Unit> = localCommitFlow.asSharedFlow()

  fun isFrozen(): Boolean = frozen.get()

  fun activeMutationCount(): Int = activeMutations.get()

  fun activeReadCount(): Int = activeReads.get()

  fun checkCanMutate() {
    if (frozen.get()) {
      throw MutationsFrozenException()
    }
  }

  /**
   * Acquires an active read lease if not frozen (for finite non-mutating DB operations such as
   * backup export, backup inspection, and storage diagnostics) so shutdown drains them cleanly
   * before closing SQLite connections. Never emits a data-mutation event.
   */
  suspend fun <T> withGuardedRead(
    block: suspend () -> T
  ): T {
    synchronized(stateLock) {
      if (frozen.get()) {
        throw MutationsFrozenException("Session database operations are frozen while sign-out or account switch is in progress.")
      }
      activeReads.incrementAndGet()
    }
    return try {
      block()
    } finally {
      activeReads.decrementAndGet()
    }
  }

  /**
   * Acquires an active mutation lease if not frozen, executes [block], and guarantees lease release.
   * When [notifyCommit] is true and [block] finishes without throwing, notifies observers so local
   * sync queue counts stay up to date offline without triggering cloud network sync.
   */
  suspend fun <T> withGuardedMutation(
    notifyCommit: Boolean = true,
    block: suspend () -> T
  ): T {
    synchronized(stateLock) {
      if (frozen.get()) {
        throw MutationsFrozenException()
      }
      activeMutations.incrementAndGet()
    }
    var succeeded = false
    return try {
      val result = block()
      succeeded = true
      result
    } finally {
      activeMutations.decrementAndGet()
      if (succeeded && notifyCommit) {
        localCommitFlow.tryEmit(Unit)
      }
    }
  }

  /**
   * Freezes all new mutations and guarded reads immediately and waits up to [timeoutMs] for
   * already-started operations and SQLite transactions to drain cleanly. Never closes databases mid-transaction.
   */
  suspend fun freezeAndDrain(
    isDbInTransaction: () -> Boolean,
    timeoutMs: Long = 5_000L,
    pollIntervalMs: Long = 20L
  ): DrainResult {
    synchronized(stateLock) {
      frozen.set(true)
    }
    val deadlineMs = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
    while (true) {
      val pendingOps = activeMutations.get() + activeReads.get()
      val txRunning = runCatching { isDbInTransaction() }.getOrDefault(true)
      if (pendingOps <= 0 && !txRunning) {
        return DrainResult.Drained
      }
      if (System.currentTimeMillis() >= deadlineMs) {
        return DrainResult.TimedOut(
          remainingActiveMutations = pendingOps.coerceAtLeast(0),
          dbInTransaction = txRunning
        )
      }
      delay(pollIntervalMs)
    }
  }

  /**
   * Restores mutation capability only when a shutdown/sign-out attempt is cancelled or aborted
   * BEFORE session databases or ViewModels have been torn down.
   */
  fun unfreezeIfSafe() {
    synchronized(stateLock) {
      frozen.set(false)
    }
  }
}

internal suspend inline fun <T> guardSessionMutation(
  gate: SessionMutationGate?,
  notifyCommit: Boolean = true,
  crossinline block: suspend () -> T
): T {
  return if (gate != null) {
    gate.withGuardedMutation(notifyCommit = notifyCommit) { block() }
  } else {
    block()
  }
}

internal suspend inline fun <T> guardSessionRead(
  gate: SessionMutationGate?,
  crossinline block: suspend () -> T
): T {
  return if (gate != null) {
    gate.withGuardedRead { block() }
  } else {
    block()
  }
}
