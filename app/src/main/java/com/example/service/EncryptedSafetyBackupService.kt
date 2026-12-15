package com.example.service

import android.util.Base64
import com.example.data.local.IceTrackDatabase
import com.example.domain.engine.CloudSyncConflictEngine
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

data class VerifiedEncryptedBackupResult(
  val ownerUid: String,
  val schemaVersion: Int,
  val createdAtEpochMs: Long,
  val plaintextSha256: String,
  val envelopeSha256: String,
  val encryptedEnvelopeJson: String,
  val validationSummary: BackupValidationResult,
  val roundTripVerified: Boolean
)

data class DecryptedBackupVerification(
  val ownerUid: String,
  val schemaVersion: Int,
  val createdAtEpochMs: Long,
  val plaintextJson: String,
  val plaintextSha256: String,
  val validationResult: BackupValidationResult
)

/**
 * Authenticated, owner-bound encrypted safety backup service (AES-256-GCM + PBKDF2WithHmacSHA256
 * + SHA-256 integrity verification) required prior to activating Cloud Sync.
 *
 * Wraps the complete Room V6 28-table backup produced by [BackupRestoreService] and ALWAYS
 * performs an immediate round-trip decryption, owner UID check, SHA-256 digest check, and V6
 * schema validation before declaring a backup verified.
 */
object EncryptedSafetyBackupService {

  const val ENVELOPE_FORMAT_VERSION = 1
  const val KDF_ALGORITHM = "PBKDF2WithHmacSHA256"
  const val DEFAULT_KDF_ITERATIONS = 120_000
  const val AES_KEY_BITS = 256
  const val SALT_BYTES = 16
  const val GCM_IV_BYTES = 12
  const val GCM_TAG_BITS = 128
  const val MIN_PASSPHRASE_LENGTH = 8

  private val secureRandom = SecureRandom()

  suspend fun createAndVerifyEncryptedBackup(
    db: IceTrackDatabase,
    ownerUid: String,
    passphrase: String,
    kdfIterations: Int = DEFAULT_KDF_ITERATIONS
  ): Result<VerifiedEncryptedBackupResult> {
    val trimmedUid = ownerUid.trim()
    if (trimmedUid.isEmpty()) {
      return Result.failure(IllegalArgumentException("Authenticated owner UID is required for encrypted safety backup."))
    }
    if (passphrase.length < MIN_PASSPHRASE_LENGTH) {
      return Result.failure(
        IllegalArgumentException("Backup passphrase must be at least $MIN_PASSPHRASE_LENGTH characters.")
      )
    }

    return try {
      val plaintextJson = BackupRestoreService.exportDatabaseFromDatabase(db)
      val preValidation = BackupRestoreService.validateBackupJson(plaintextJson)
      if (!preValidation.isValid) {
        return Result.failure(
          IllegalStateException("Exported backup failed V6 validation: ${preValidation.errorMessage}")
        )
      }

      val createdAt = System.currentTimeMillis()
      val plaintextBytes = plaintextJson.toByteArray(Charsets.UTF_8)
      val plaintextSha256 = CloudSyncConflictEngine.computeSha256(plaintextJson)

      val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
      val iv = ByteArray(GCM_IV_BYTES).also { secureRandom.nextBytes(it) }
      val key = deriveAesKey(passphrase, salt, kdfIterations)

      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      val aad = buildAad(trimmedUid, BackupRestoreService.CURRENT_SCHEMA_VERSION, createdAt)
      cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
      cipher.updateAAD(aad)
      val ciphertext = cipher.doFinal(plaintextBytes)

      val saltB64 = Base64.encodeToString(salt, Base64.NO_WRAP)
      val ivB64 = Base64.encodeToString(iv, Base64.NO_WRAP)
      val cipherB64 = Base64.encodeToString(ciphertext, Base64.NO_WRAP)

      val canonicalBody = "$ENVELOPE_FORMAT_VERSION|$trimmedUid|${BackupRestoreService.CURRENT_SCHEMA_VERSION}|$createdAt|$kdfIterations|$saltB64|$ivB64|$cipherB64|$plaintextSha256"
      val envelopeSha256 = CloudSyncConflictEngine.computeSha256(canonicalBody)

      val envelopeMap = linkedMapOf<String, Any?>(
        "app" to "IceTrackEncryptedBackup",
        "formatVersion" to ENVELOPE_FORMAT_VERSION,
        "ownerUid" to trimmedUid,
        "schemaVersion" to BackupRestoreService.CURRENT_SCHEMA_VERSION,
        "createdAtEpochMs" to createdAt,
        "kdfAlgorithm" to KDF_ALGORITHM,
        "kdfIterations" to kdfIterations,
        "cipher" to "AES-256-GCM",
        "saltBase64" to saltB64,
        "ivBase64" to ivB64,
        "ciphertextBase64" to cipherB64,
        "plaintextSha256" to plaintextSha256,
        "envelopeSha256" to envelopeSha256
      )
      val envelopeJson = StrictJson.stringify(envelopeMap, indent = 2)

      // Mandatory round-trip verification: decrypt, verify AAD + ownerUid + SHA-256 + V6 JSON validity!
      val verified = decryptAndVerifyBackup(
        encryptedEnvelopeJson = envelopeJson,
        expectedOwnerUid = trimmedUid,
        passphrase = passphrase
      ).getOrElse { err ->
        return Result.failure(IllegalStateException("Backup round-trip verification failed: ${err.message}", err))
      }

      if (verified.plaintextSha256 != plaintextSha256) {
        return Result.failure(IllegalStateException("Round-trip SHA-256 mismatch during backup verification."))
      }

      Result.success(
        VerifiedEncryptedBackupResult(
          ownerUid = trimmedUid,
          schemaVersion = verified.schemaVersion,
          createdAtEpochMs = createdAt,
          plaintextSha256 = plaintextSha256,
          envelopeSha256 = envelopeSha256,
          encryptedEnvelopeJson = envelopeJson,
          validationSummary = verified.validationResult,
          roundTripVerified = true
        )
      )
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  fun decryptAndVerifyBackup(
    encryptedEnvelopeJson: String,
    expectedOwnerUid: String,
    passphrase: String
  ): Result<DecryptedBackupVerification> {
    return try {
      val map = StrictJson.parseObject(encryptedEnvelopeJson)
      val appTag = map["app"] as? String
      if (appTag != "IceTrackEncryptedBackup") {
        return Result.failure(IllegalArgumentException("Unrecognized encrypted backup envelope format."))
      }
      val formatVersion = (map["formatVersion"] as? Number)?.toInt() ?: 0
      if (formatVersion != ENVELOPE_FORMAT_VERSION) {
        return Result.failure(IllegalArgumentException("Unsupported encrypted backup format version: $formatVersion."))
      }
      val ownerUid = (map["ownerUid"] as? String)?.trim().orEmpty()
      if (ownerUid.isEmpty() || ownerUid != expectedOwnerUid.trim()) {
        return Result.failure(SecurityException("Encrypted backup belongs to a different account UID."))
      }
      val schemaVersion = (map["schemaVersion"] as? Number)?.toInt() ?: 0
      val createdAt = (map["createdAtEpochMs"] as? Number)?.toLong() ?: 0L
      val kdfIterations = (map["kdfIterations"] as? Number)?.toInt() ?: DEFAULT_KDF_ITERATIONS
      if (kdfIterations < 10_000) {
        return Result.failure(SecurityException("Encrypted backup KDF iteration count is below safety threshold."))
      }
      val saltB64 = map["saltBase64"] as? String
        ?: return Result.failure(IllegalArgumentException("Missing saltBase64 in backup envelope."))
      val ivB64 = map["ivBase64"] as? String
        ?: return Result.failure(IllegalArgumentException("Missing ivBase64 in backup envelope."))
      val cipherB64 = map["ciphertextBase64"] as? String
        ?: return Result.failure(IllegalArgumentException("Missing ciphertextBase64 in backup envelope."))
      val expectedPlaintextSha = map["plaintextSha256"] as? String
        ?: return Result.failure(IllegalArgumentException("Missing plaintextSha256 in backup envelope."))
      val expectedEnvelopeSha = map["envelopeSha256"] as? String
        ?: return Result.failure(IllegalArgumentException("Missing envelopeSha256 in backup envelope."))

      val canonicalBody = "$formatVersion|$ownerUid|$schemaVersion|$createdAt|$kdfIterations|$saltB64|$ivB64|$cipherB64|$expectedPlaintextSha"
      val actualEnvelopeSha = CloudSyncConflictEngine.computeSha256(canonicalBody)
      if (!constantTimeEquals(actualEnvelopeSha, expectedEnvelopeSha)) {
        return Result.failure(SecurityException("Encrypted backup envelope integrity checksum mismatch (possible tampering)."))
      }

      val salt = Base64.decode(saltB64, Base64.NO_WRAP)
      val iv = Base64.decode(ivB64, Base64.NO_WRAP)
      val ciphertext = Base64.decode(cipherB64, Base64.NO_WRAP)
      val key = deriveAesKey(passphrase, salt, kdfIterations)

      val cipher = Cipher.getInstance("AES/GCM/NoPadding")
      val aad = buildAad(ownerUid, schemaVersion, createdAt)
      cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
      cipher.updateAAD(aad)
      val plaintextBytes = cipher.doFinal(ciphertext)
      val plaintextJson = String(plaintextBytes, Charsets.UTF_8)

      val actualPlaintextSha = CloudSyncConflictEngine.computeSha256(plaintextJson)
      if (!constantTimeEquals(actualPlaintextSha, expectedPlaintextSha)) {
        return Result.failure(SecurityException("Decrypted backup SHA-256 mismatch."))
      }

      val validation = BackupRestoreService.validateBackupJson(plaintextJson)
      if (!validation.isValid) {
        return Result.failure(IllegalStateException("Decrypted backup failed V6 validation: ${validation.errorMessage}"))
      }

      Result.success(
        DecryptedBackupVerification(
          ownerUid = ownerUid,
          schemaVersion = schemaVersion,
          createdAtEpochMs = createdAt,
          plaintextJson = plaintextJson,
          plaintextSha256 = actualPlaintextSha,
          validationResult = validation
        )
      )
    } catch (e: Exception) {
      Result.failure(e)
    }
  }

  private fun deriveAesKey(passphrase: String, salt: ByteArray, iterations: Int): SecretKeySpec {
    val spec = PBEKeySpec(passphrase.toCharArray(), salt, iterations, AES_KEY_BITS)
    return try {
      val factory = SecretKeyFactory.getInstance(KDF_ALGORITHM)
      val keyBytes = factory.generateSecret(spec).encoded
      SecretKeySpec(keyBytes, "AES")
    } finally {
      spec.clearPassword()
    }
  }

  private fun buildAad(ownerUid: String, schemaVersion: Int, createdAtEpochMs: Long): ByteArray =
    "IceTrackEncryptedBackup|v$ENVELOPE_FORMAT_VERSION|$ownerUid|schema$schemaVersion|$createdAtEpochMs"
      .toByteArray(Charsets.UTF_8)

  private fun constantTimeEquals(a: String, b: String): Boolean {
    if (a.length != b.length) return false
    var diff = 0
    for (i in a.indices) {
      diff = diff or (a[i].code xor b[i].code)
    }
    return diff == 0
  }
}
