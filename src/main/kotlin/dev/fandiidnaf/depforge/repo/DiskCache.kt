package dev.fandiidnaf.depforge.repo

import java.io.File
import java.security.MessageDigest

class DiskCache(
    private val cacheDir: File = File(System.getProperty("user.home"), ".cache/depforge")
) {
    init {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
    }

    fun getIfFresh(key: String, maxAgeMillis: Long): String? {
        val file = fileForKey(key)
        if (!file.isFile) return null
        val age = System.currentTimeMillis() - file.lastModified()
        return if (age in 0..maxAgeMillis) {
            runCatching { file.readText() }.getOrNull()
        } else {
            null
        }
    }

    fun put(key: String, content: String) {
        runCatching {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            fileForKey(key).writeText(content)
        }
    }

    private fun fileForKey(key: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray())
        val hex = digest.joinToString("") { "%02x".format(it) }.take(32)
        return File(cacheDir, "$hex.cache")
    }
}
