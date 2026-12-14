package com.appgrowstack.media

import java.io.File
import java.time.Clock

public class MediaFileStore(
    public val directory: File,
    public val limit: Long = DEFAULT_LIMIT,
    private val clock: Clock = Clock.systemUTC(),
) {
    public fun file(name: String): File? = File(directory, name).takeIf { it.isFile }

    @Synchronized
    public fun touch(name: String) {
        file(name)?.setLastModified(clock.millis())
    }

    @Synchronized
    public fun write(bytes: ByteArray, name: String): File {
        directory.mkdirs()
        val target = File(directory, name)
        val partial = File(directory, "$name.part")
        partial.writeBytes(bytes)
        if (!partial.renameTo(target)) {
            partial.delete()
            target.writeBytes(bytes)
        }
        target.setLastModified(clock.millis())
        return target
    }

    public val totalBytes: Long get() = files().sumOf { it.length() }

    @Synchronized
    public fun sweep(keep: Set<String>): List<String> {
        val stored = files()
        var total = stored.sumOf { it.length() }
        if (total <= limit) return emptyList()
        val ordered = stored.sortedWith(compareBy<File> { it.name in keep }.thenBy { it.lastModified() })
        val removed = mutableListOf<String>()
        for (file in ordered) {
            if (total <= limit) break
            val bytes = file.length()
            if (file.delete()) {
                total -= bytes
                removed += file.name
            }
        }
        return removed
    }

    private fun files(): List<File> = directory.listFiles()?.filter { it.isFile }.orEmpty()

    public companion object {
        public const val DEFAULT_LIMIT: Long = 200_000_000
    }
}
