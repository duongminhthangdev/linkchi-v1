package vn.linkchi.infrastructure
import vn.linkchi.core.*
import java.io.*
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.*
import javax.crypto.spec.*

/** Tệp sao lưu: 4 byte nhận dạng, 16 byte muối, 12 byte IV, rồi nội dung mã hóa AES-256-GCM. */
class AesBackupCodec(private val iterations: Int = 600_000) : BackupCodec {
    override fun encode(s: Snapshot, password: String): ByteArray {
        val random = SecureRandom(); val salt = ByteArray(16).also(random::nextBytes); val iv = ByteArray(12).also(random::nextBytes)
        val plain = ByteArrayOutputStream().also { DataOutputStream(it).run {
            writeInt(s.schemaVersion); writeLong(s.createdAt.toEpochMilli()); writeInt(s.transactionCount); writeInt(s.categoryCount)
            writeInt(s.payload.size); write(s.payload) } }.toByteArray()
        return MAGIC + salt + iv + cipher(Cipher.ENCRYPT_MODE, password, salt, iv).doFinal(plain)
    }
    override fun decode(file: ByteArray, password: String): Snapshot? = try {
        if (file.size < 48 || !file.copyOf(4).contentEquals(MAGIC)) null
        else DataInputStream(ByteArrayInputStream(cipher(Cipher.DECRYPT_MODE, password, file.copyOfRange(4, 20), file.copyOfRange(20, 32))
            .doFinal(file, 32, file.size - 32))).run {
                Snapshot(readInt(), Instant.ofEpochMilli(readLong()), readInt(), readInt(), ByteArray(readInt()).also { readFully(it) }) }
    } catch (e: AEADBadTagException) { null }
    private fun cipher(mode: Int, password: String, salt: ByteArray, iv: ByteArray): Cipher {
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(password.toCharArray(), salt, iterations, 256))
        return Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, SecretKeySpec(key.encoded, "AES"), GCMParameterSpec(128, iv)) }
    }
    private companion object { val MAGIC = "LKC1".toByteArray() }
}
