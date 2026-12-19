package com.example.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import org.json.JSONObject

data class PreMigrationBackupMetadata(
  val uidHash: String,
  val dbName: String,
  val fromVersion: Int,
  val targetVersion: Int,
  val snapshotPath: String,
  val snapshotSha256: String,
  val createdAt: Long,
  val byteSize: Long
)

/**
 * WAL-Safe Pre-Migration Recovery Manager.
 *
 * Before Room opens an existing database on an upgrade path (e.g., V5 -> V6):
 * 1. Opens the raw SQLite file directly and reads PRAGMA user_version.
 * 2. If 0 < currentVersion < targetVersion:
 *    - Executes PRAGMA wal_checkpoint(TRUNCATE) to flush all committed WAL frames into the main DB file.
 *    - Checks available internal storage space before copying.
 *    - Copies the clean, checkpointed DB to UID-scoped filesDir/migration_backups/<uidHash>/...
 *    - Verifies PRAGMA integrity_check == "ok" and SHA-256 digest of the snapshot copy.
 *    - Persists metadata (.meta.json) bound strictly to the active uidHash.
 * 3. If Room migration fails, restoreSnapshotOnFailure validates UID ownership and SHA-256 checksum
 *    and atomically restores the pre-migration snapshot without touching live data silently.
 */
object PreMigrationRecoveryManager {

  private const val TAG = "IceTrackPreMigration"
  private const val BACKUP_ROOT_DIR = "migration_backups"
  private const val MIN_REQUIRED_BUFFER_BYTES = 1024L * 1024L // 1 MB safety margin

  fun prepareBackupBeforeOpenIfNeeded(
    context: Context,
    uidHash: String,
    dbName: String,
    targetVersion: Int
  ): Result<PreMigrationBackupMetadata?> {
    val dbFile = context.getDatabasePath(dbName)
    if (!dbFile.exists() || dbFile.length() == 0L) {
      return Result.success(null)
    }

    val safeUidHash = uidHash.trim()
    require(safeUidHash.isNotEmpty()) { "UID hash is required for pre-migration recovery backup." }

    var rawDb: SQLiteDatabase? = null
    return try {
      rawDb = SQLiteDatabase.openDatabase(
        dbFile.absolutePath,
        null,
        SQLiteDatabase.OPEN_READWRITE
      )
      val currentVersion = rawDb.queryIntPragma("PRAGMA user_version")
      if (currentVersion <= 0 || currentVersion >= targetVersion) {
        return Result.success(null)
      }

      // 1. Flush WAL frames cleanly into the main database file so snapshot is self-contained.
      val checkpointBusy = rawDb.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { cursor ->
        if (cursor.moveToFirst()) cursor.getInt(0) else 0
      }
      if (checkpointBusy != 0) {
        return Result.failure(
          IllegalStateException(
            "Pre-migration WAL checkpoint reported busy ($checkpointBusy) for $dbName (v$currentVersion -> v$targetVersion)."
          )
        )
      }
      val integrityMsg = rawDb.queryStringPragma("PRAGMA integrity_check")
      if (!integrityMsg.equals("ok", ignoreCase = true)) {
        return Result.failure(
          IllegalStateException(
            "Pre-migration source DB failed integrity_check ($integrityMsg) before upgrading v$currentVersion -> v$targetVersion."
          )
        )
      }
      rawDb.close()
      rawDb = null

      // 2. Check free space before copying snapshot.
      val backupDir = File(File(context.filesDir, BACKUP_ROOT_DIR), safeUidHash)
      if (!backupDir.exists()) {
        backupDir.mkdirs()
      }
      val requiredBytes = dbFile.length() + MIN_REQUIRED_BUFFER_BYTES
      if (backupDir.usableSpace < requiredBytes) {
        return Result.failure(
          IllegalStateException(
            "Insufficient internal storage for pre-migration safety backup (required=${requiredBytes}B, available=${backupDir.usableSpace}B)."
          )
        )
      }

      // 3. Copy database snapshot safely via temp file then rename.
      val timestamp = System.currentTimeMillis()
      val baseName = "${dbName}.v${currentVersion}_to_v${targetVersion}_${timestamp}"
      val tempSnapshot = File(backupDir, "$baseName.tmp")
      val finalSnapshot = File(backupDir, "$baseName.bak")
      copyFileStrict(dbFile, tempSnapshot)
      if (!tempSnapshot.renameTo(finalSnapshot)) {
        tempSnapshot.delete()
        return Result.failure(
          IllegalStateException("Failed to finalize pre-migration snapshot file at ${finalSnapshot.absolutePath}.")
        )
      }

      // 4. Verify copied snapshot SQLite integrity & compute SHA-256 digest.
      val verifiedIntegrity = verifyCopiedSnapshotIntegrity(finalSnapshot)
      if (!verifiedIntegrity.equals("ok", ignoreCase = true)) {
        finalSnapshot.delete()
        return Result.failure(
          IllegalStateException("Pre-migration snapshot copy failed integrity_check: $verifiedIntegrity")
        )
      }

      val sha256 = sha256Hex(finalSnapshot)
      val metadata = PreMigrationBackupMetadata(
        uidHash = safeUidHash,
        dbName = dbName,
        fromVersion = currentVersion,
        targetVersion = targetVersion,
        snapshotPath = finalSnapshot.absolutePath,
        snapshotSha256 = sha256,
        createdAt = timestamp,
        byteSize = finalSnapshot.length()
      )
      writeMetadataFile(File(backupDir, "$baseName.meta.json"), metadata)
      pruneOldSnapshots(backupDir, keepCount = 3)
      Result.success(metadata)
    } catch (e: Throwable) {
      Log.e(TAG, "Pre-migration backup failed for $dbName", e)
      Result.failure(e)
    } finally {
      runCatching { rawDb?.close() }
    }
  }

  fun restoreSnapshotOnFailure(
    context: Context,
    expectedUidHash: String,
    metadata: PreMigrationBackupMetadata
  ): Result<Unit> {
    return try {
      val trimmedExpected = expectedUidHash.trim()
      require(trimmedExpected.isNotEmpty() && trimmedExpected == metadata.uidHash) {
        "Cross-UID migration restore blocked: expected=$trimmedExpected, snapshotUid=${metadata.uidHash}."
      }
      val allowedDbNames = setOf(
        IceTrackDatabase.LEGACY_GLOBAL_DB_NAME,
        com.example.data.sync.IceTrackSyncDatabase.LEGACY_GLOBAL_SYNC_DB_NAME,
        "icetrack_db_${trimmedExpected}.db",
        "icetrack_sync_${trimmedExpected}.db"
      )
      require(metadata.dbName in allowedDbNames) {
        "Snapshot database name mismatch: allowed=$allowedDbNames, actual=${metadata.dbName}."
      }

      val snapshotFile = File(metadata.snapshotPath)
      if (!snapshotFile.exists()) {
        return Result.failure(IllegalStateException("Pre-migration snapshot file not found: ${metadata.snapshotPath}"))
      }

      val actualSha256 = sha256Hex(snapshotFile)
      if (!actualSha256.equals(metadata.snapshotSha256, ignoreCase = true)) {
        return Result.failure(
          IllegalStateException("Pre-migration snapshot checksum mismatch; aborting restore to avoid corruption.")
        )
      }

      val snapshotIntegrity = verifyCopiedSnapshotIntegrity(snapshotFile)
      if (!snapshotIntegrity.equals("ok", ignoreCase = true)) {
        return Result.failure(
          IllegalStateException("Pre-migration snapshot failed integrity_check during restore: $snapshotIntegrity")
        )
      }

      val liveDbFile = context.getDatabasePath(metadata.dbName)
      liveDbFile.parentFile?.mkdirs()
      val stagedRestore = File(liveDbFile.parentFile, "${metadata.dbName}.restore_tmp")
      copyFileStrict(snapshotFile, stagedRestore)

      // Remove stale WAL/SHM sidecars of the failed migration attempt before replacing main DB.
      File(liveDbFile.absolutePath + "-wal").delete()
      File(liveDbFile.absolutePath + "-shm").delete()
      File(liveDbFile.absolutePath + "-journal").delete()

      if (liveDbFile.exists() && !liveDbFile.delete()) {
        stagedRestore.delete()
        return Result.failure(IllegalStateException("Unable to replace failed migrated database at ${liveDbFile.absolutePath}."))
      }
      if (!stagedRestore.renameTo(liveDbFile)) {
        return Result.failure(IllegalStateException("Failed to move verified snapshot into place at ${liveDbFile.absolutePath}."))
      }
      Result.success(Unit)
    } catch (e: Throwable) {
      Log.e(TAG, "Failed restoring pre-migration snapshot", e)
      Result.failure(e)
    }
  }

  fun listBackupsForUid(context: Context, uidHash: String): List<PreMigrationBackupMetadata> {
    val safeUidHash = uidHash.trim()
    if (safeUidHash.isEmpty()) return emptyList()
    val backupDir = File(File(context.filesDir, BACKUP_ROOT_DIR), safeUidHash)
    if (!backupDir.exists()) return emptyList()
    return backupDir.listFiles { file -> file.name.endsWith(".meta.json") }
      ?.mapNotNull { readMetadataFile(it) }
      ?.sortedByDescending { it.createdAt }
      .orEmpty()
  }

  private fun verifyCopiedSnapshotIntegrity(snapshotFile: File): String {
    val db = SQLiteDatabase.openDatabase(
      snapshotFile.absolutePath,
      null,
      SQLiteDatabase.OPEN_READONLY
    )
    return db.use { it.queryStringPragma("PRAGMA integrity_check") }
  }

  private fun SQLiteDatabase.queryIntPragma(pragma: String): Int {
    return rawQuery(pragma, null).use { cursor ->
      if (cursor.moveToFirst()) cursor.getInt(0) else 0
    }
  }

  private fun SQLiteDatabase.queryStringPragma(pragma: String): String {
    return rawQuery(pragma, null).use { cursor ->
      if (cursor.moveToFirst()) cursor.getString(0) ?: "unknown" else "empty"
    }
  }

  private fun copyFileStrict(source: File, dest: File) {
    FileInputStream(source).use { input ->
      FileOutputStream(dest).use { output ->
        val buffer = ByteArray(16 * 1024)
        var read: Int
        while (input.read(buffer).also { read = it } != -1) {
          output.write(buffer, 0, read)
        }
        output.fd.sync()
      }
    }
  }

  internal fun sha256Hex(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    FileInputStream(file).use { input ->
      val buffer = ByteArray(16 * 1024)
      var read: Int
      while (input.read(buffer).also { read = it } != -1) {
        digest.update(buffer, 0, read)
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  private fun writeMetadataFile(file: File, metadata: PreMigrationBackupMetadata) {
    val json = JSONObject().apply {
      put("uidHash", metadata.uidHash)
      put("dbName", metadata.dbName)
      put("fromVersion", metadata.fromVersion)
      put("targetVersion", metadata.targetVersion)
      put("snapshotPath", metadata.snapshotPath)
      put("snapshotSha256", metadata.snapshotSha256)
      put("createdAt", metadata.createdAt)
      put("byteSize", metadata.byteSize)
    }
    file.writeText(json.toString(), Charsets.UTF_8)
  }

  private fun readMetadataFile(file: File): PreMigrationBackupMetadata? {
    return runCatching {
      val json = JSONObject(file.readText(Charsets.UTF_8))
      PreMigrationBackupMetadata(
        uidHash = json.getString("uidHash"),
        dbName = json.getString("dbName"),
        fromVersion = json.getInt("fromVersion"),
        targetVersion = json.getInt("targetVersion"),
        snapshotPath = json.getString("snapshotPath"),
        snapshotSha256 = json.getString("snapshotSha256"),
        createdAt = json.getLong("createdAt"),
        byteSize = json.getLong("byteSize")
      )
    }.getOrNull()
  }

  private fun pruneOldSnapshots(backupDir: File, keepCount: Int) {
    val metaFiles = backupDir.listFiles { f -> f.name.endsWith(".meta.json") }
      ?.sortedByDescending { it.lastModified() }
      ?: return
    if (metaFiles.size <= keepCount) return
    metaFiles.drop(keepCount).forEach { metaFile ->
      val meta = readMetadataFile(metaFile)
      if (meta != null) {
        runCatching { File(meta.snapshotPath).delete() }
      }
      runCatching { metaFile.delete() }
    }
  }
}
