package com.example.data.repository

import com.example.data.local.IceTrackDatabase
import com.example.data.local.entity.OperationBoundaryJournalEntity
import com.example.service.StrictJson
import java.util.UUID

/**
 * Records exact financial/master operation boundaries directly inside [IceTrackDatabase]'s
 * active `db.withTransaction { ... }` so SQLite commits the business mutations and the
 * `operation_boundary_journal` row atomically — eliminating post-commit crash windows.
 */
object TransactionalOperationJournal {
  suspend fun recordInTransaction(
    db: IceTrackDatabase,
    operationScope: String,
    members: List<Pair<String, String>>,
    occurredAtMs: Long = System.currentTimeMillis()
  ): String {
    val distinctMembers = members
      .asSequence()
      .map { (entity, key) -> entity.trim() to key.trim() }
      .filter { (entity, key) -> entity.isNotBlank() && key.isNotBlank() }
      .distinct()
      .sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
      .toList()
    if (distinctMembers.isEmpty()) return ""

    val cleanScope = operationScope.trim().uppercase().replace(Regex("[^A-Z0-9_]+"), "_").take(40)
    val operationKey = "txb_${cleanScope}_${occurredAtMs}_${UUID.randomUUID().toString().replace("-", "").take(16)}"
    val encodedMembers = StrictJson.stringify(
      mapOf("members" to distinctMembers.map { "${it.first}:${it.second}" }),
      indent = 0
    )
    db.operationBoundaryJournalDao().insert(
      OperationBoundaryJournalEntity(
        operationKey = operationKey,
        operationScope = cleanScope,
        memberKeysJson = encodedMembers,
        expectedMemberCount = distinctMembers.size,
        syncState = "PENDING",
        committedAtMs = 0L,
        createdAt = occurredAtMs
      )
    )
    return operationKey
  }
}
