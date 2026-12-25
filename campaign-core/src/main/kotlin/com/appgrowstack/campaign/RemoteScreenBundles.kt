package com.appgrowstack.campaign

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

public fun interface RemoteScreenBundleFetching {
    public suspend fun fetch(sha256: String): ByteArray
}

public sealed interface RemoteScreenBundleOpen {
    public data class Ready(val file: File) : RemoteScreenBundleOpen
    public data class Failed(val reason: RemoteScreenFailure) : RemoteScreenBundleOpen
}

public class RemoteScreenBundles(directory: File) {
    public val directory: File = File(directory, "screens")

    public suspend fun prefetch(hashes: Collection<String>, source: RemoteScreenBundleFetching): Set<String> = coroutineScope {
        hashes.toSet().filter { SHA256.matches(it) }.map { sha -> async { if (keep(sha, source)) sha else null } }.awaitAll().filterNotNull().toSet()
    }

    public suspend fun seed(bundles: Map<String, ByteArray>) {
        prefetch(bundles.keys, RemoteScreenBundleFetching { bundles.getValue(it) })
    }

    private suspend fun keep(sha: String, source: RemoteScreenBundleFetching): Boolean {
        if (has(sha)) return true
        val bytes = try {
            source.fetch(sha)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return false
        }
        if (sha256(bytes) != sha) return false
        withContext(Dispatchers.IO) {
            directory.mkdirs()
            val temp = File(directory, "$sha.${java.util.UUID.randomUUID()}.tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file(sha))) {
                file(sha).writeBytes(bytes)
                temp.delete()
            }
        }
        return true
    }

    public suspend fun prune(keep: Set<String>): Unit = withContext(Dispatchers.IO) {
        directory.listFiles()?.forEach { f -> if (f.name.substringBefore(".") !in keep) f.delete() }
    }

    public fun has(sha256: String): Boolean = SHA256.matches(sha256) && file(sha256).isFile

    public fun open(sha256: String): RemoteScreenBundleOpen {
        if (!has(sha256)) return RemoteScreenBundleOpen.Failed(RemoteScreenFailure.BUNDLE_MISSING)
        val f = file(sha256)
        if (sha256(f.readBytes()) != sha256) {
            f.delete()
            return RemoteScreenBundleOpen.Failed(RemoteScreenFailure.HASH_MISMATCH)
        }
        return RemoteScreenBundleOpen.Ready(f)
    }

    private fun file(sha256: String) = File(directory, "$sha256.html")

    public companion object {
        private val SHA256 = Regex("^[0-9a-f]{64}$")

        public fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
