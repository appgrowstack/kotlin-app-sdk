package com.appgrowstack.sessions

import java.io.File

public class SessionLaunchGuard(directory: File, public val version: String) {
    public val file: File = File(directory, "sessions/launch")

    public val unfinishedLaunches: Int
        get() {
            val parts = runCatching { file.readText() }.getOrNull()?.split('\n', limit = 2) ?: return 0
            if (parts.size != 2 || parts[1] != version) return 0
            return parts[0].toIntOrNull()?.coerceAtLeast(0) ?: 0
        }

    public fun begin(): Boolean {
        val unfinished = unfinishedLaunches
        if (unfinished >= UNFINISHED_LIMIT) return false
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText("${unfinished + 1}\n$version")
        }
        return true
    }

    public fun finish() {
        runCatching { file.delete() }
    }

    public companion object {
        public const val UNFINISHED_LIMIT: Int = 2
        public const val SETTLE_MS: Long = 5000
    }
}
