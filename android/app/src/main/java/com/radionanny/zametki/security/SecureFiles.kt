package com.radionanny.zametki.security

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File

/**
 * Шифрованное хранение файлов записей: файл режется на блоки по 64 КБ,
 * каждый блок шифруется AES-GCM ключом Keystore. Формат: [длина][блок]...
 */
class SecureFiles(private val box: SecretBox) {
    fun encrypt(plain: File, out: File) {
        plain.inputStream().use { input ->
            DataOutputStream(out.outputStream().buffered()).use { o ->
                val buf = ByteArray(CHUNK)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    val blob = box.encrypt(buf.copyOf(n))
                    o.writeInt(blob.size)
                    o.write(blob)
                }
            }
        }
    }

    fun decrypt(enc: File, out: File) {
        DataInputStream(enc.inputStream().buffered()).use { i ->
            out.outputStream().buffered().use { o ->
                while (true) {
                    val len = try { i.readInt() } catch (_: EOFException) { break }
                    require(len in 1..(CHUNK + 64)) { "Повреждённый файл записи" }
                    val blob = ByteArray(len)
                    i.readFully(blob)
                    o.write(box.decrypt(blob))
                }
            }
        }
    }

    companion object { private const val CHUNK = 64 * 1024 }
}
