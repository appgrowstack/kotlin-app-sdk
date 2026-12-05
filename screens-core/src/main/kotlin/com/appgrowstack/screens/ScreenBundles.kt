package com.appgrowstack.screens

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

public fun interface ScreenBundleSource {
    public suspend fun fetch(sha256: String): ByteArray
}

public sealed interface ScreenBundleOpen {
    public data class Ready(val file: File) : ScreenBundleOpen
    public data class Failed(val reason: ScreenFailure) : ScreenBundleOpen
}

public class ScreenBundleStore(directory: File) {
    public val directory: File = File(directory, "screens")

    public suspend fun prefetch(hashes: Collection<String>, source: ScreenBundleSource): Set<String> {
        val kept = mutableSetOf<String>()
        for (sha in hashes.toSet()) {
            if (!SHA256.matches(sha)) continue
            if (has(sha)) { kept += sha; continue }
            val bytes = try {
                source.fetch(sha)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            if (sha256(bytes) != sha) continue
            withContext(Dispatchers.IO) {
                directory.mkdirs()
                val temp = File(directory, "$sha.tmp")
                temp.writeBytes(bytes)
                if (!temp.renameTo(file(sha))) {
                    file(sha).writeBytes(bytes)
                    temp.delete()
                }
            }
            kept += sha
        }
        return kept
    }

    public suspend fun prune(keep: Set<String>): Unit = withContext(Dispatchers.IO) {
        directory.listFiles()?.forEach { f -> if (f.name.substringBefore(".") !in keep) f.delete() }
    }

    public fun has(sha256: String): Boolean = SHA256.matches(sha256) && file(sha256).isFile

    public fun open(sha256: String): ScreenBundleOpen {
        if (!has(sha256)) return ScreenBundleOpen.Failed(ScreenFailure.BUNDLE_MISSING)
        val f = file(sha256)
        if (sha256(f.readBytes()) != sha256) {
            f.delete()
            return ScreenBundleOpen.Failed(ScreenFailure.HASH_MISMATCH)
        }
        return ScreenBundleOpen.Ready(f)
    }

    private fun file(sha256: String) = File(directory, "$sha256.html")

    public companion object {
        private val SHA256 = Regex("^[0-9a-f]{64}$")

        public fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
