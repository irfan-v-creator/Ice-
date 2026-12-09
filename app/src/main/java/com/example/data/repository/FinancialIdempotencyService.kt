package com.example.data.repository

import com.example.data.local.dao.FinancialOperationDao
import com.example.data.local.entity.FinancialOperationEntity
import com.example.domain.model.FinancialOperationScope
import java.security.MessageDigest

class IdempotencyPayloadConflictException(
  val scope: FinancialOperationScope,
  val key: String,
  message: String
) : IllegalStateException(message)

sealed interface IdempotencyCheckResult {
  data object ProceedNew : IdempotencyCheckResult
  data class ReplayExisting(
    val resultEntityType: String,
    val resultEntityId: Long
  ) : IdempotencyCheckResult
}

/**
 * Transactional DB-level idempotency service backed by `financial_operations`
 * unique (operationScope, idempotencyKey) and SHA-256 canonical payload verification.
 */
object FinancialIdempotencyService {

  fun hashCanonicalPayload(canonicalPayload: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(canonicalPayload.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
  }

  suspend fun checkExisting(
    dao: FinancialOperationDao,
    scope: FinancialOperationScope,
    idempotencyKey: String?,
    payloadHash: String
  ): IdempotencyCheckResult {
    val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() }
      ?: return IdempotencyCheckResult.ProceedNew
    val existing = dao.getByScopeAndKeySync(scope, normalizedKey)
      ?: return IdempotencyCheckResult.ProceedNew
    if (existing.payloadHash != payloadHash) {
      throw IdempotencyPayloadConflictException(
        scope = scope,
        key = normalizedKey,
        message = "Idempotency key '$normalizedKey' for $scope was already committed with a different payload."
      )
    }
    return IdempotencyCheckResult.ReplayExisting(
      resultEntityType = existing.resultEntityType,
      resultEntityId = existing.resultEntityId
    )
  }

  suspend fun recordCommitted(
    dao: FinancialOperationDao,
    scope: FinancialOperationScope,
    idempotencyKey: String?,
    payloadHash: String,
    resultEntityType: String,
    resultEntityId: Long
  ) {
    val normalizedKey = idempotencyKey?.trim()?.takeIf { it.isNotEmpty() } ?: return
    val existing = dao.getByScopeAndKeySync(scope, normalizedKey)
    if (existing != null) {
      if (existing.payloadHash != payloadHash) {
        throw IdempotencyPayloadConflictException(
          scope = scope,
          key = normalizedKey,
          message = "Idempotency conflict recording $scope key '$normalizedKey'."
        )
      }
      return
    }
    dao.insert(
      FinancialOperationEntity(
        operationScope = scope,
        idempotencyKey = normalizedKey,
        payloadHash = payloadHash,
        status = "COMMITTED",
        resultEntityType = resultEntityType,
        resultEntityId = resultEntityId
      )
    )
  }
}
