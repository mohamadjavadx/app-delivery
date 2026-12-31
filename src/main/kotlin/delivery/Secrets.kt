package delivery

import org.apache.commons.codec.binary.Base32
import java.nio.ByteBuffer
import java.nio.file.*
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.*
import javax.crypto.spec.*

private val rng = SecureRandom()
private fun random(n: Int) = ByteArray(n).also(rng::nextBytes)
private fun encode(value: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(value)
private fun decode(value: String) = Base64.getUrlDecoder().decode(value)
fun token() = encode(random(32))
fun hash(value: String) = encode(MessageDigest.getInstance("SHA-256").digest(value.toByteArray()))
fun same(a: String, b: String) = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
fun secret() = Base32().encodeToString(random(20))

private fun derive(password: String, salt: ByteArray): String {
    val spec = PBEKeySpec(password.toCharArray(), salt, 600_000, 256)
    return try {
        encode(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded)
    } finally { spec.clearPassword() }
}

fun passwordHash(password: String): String {
    checkInput(password.length in 12..256, "Use a password of 12 to 256 characters.")
    val salt = random(16)
    return "${encode(salt)}:${derive(password, salt)}"
}

fun matches(password: String, stored: String): Boolean {
    val (salt, expected) = stored.split(':')
    return same(derive(password, decode(salt)), expected)
}

class Vault(path: Path, fresh: Boolean) {
    private val key: SecretKeySpec
    init {
        if (fresh) {
            val tmp = Files.createTempFile(path.parent, "key", null)
            if (Files.getFileStore(tmp).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(tmp, PosixFilePermissions.fromString("rw-------"))
            Files.write(tmp, random(32))
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE)
        }
        key = SecretKeySpec(Files.readAllBytes(path), "AES")
    }

    fun encrypt(value: String): String {
        val iv = random(12)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        return encode(iv + cipher.doFinal(value.toByteArray()))
    }

    fun decrypt(value: String): String {
        val bytes = decode(value)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOf(12)))
        return String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }
}

// RFC 6238, 30-second time steps, six digits.
fun otp(key: String, step: Long): String {
    val mac = Mac.getInstance("HmacSHA1")
    mac.init(SecretKeySpec(Base32().decode(key), "HmacSHA1"))
    val data = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array())
    val binary = ByteBuffer.wrap(data).getInt(data.last().toInt() and 15) and Int.MAX_VALUE
    return (binary % 1_000_000).toString().padStart(6, '0')
}
