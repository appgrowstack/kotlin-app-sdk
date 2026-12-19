package com.appgrowstack.debug

import com.appgrowstack.environment.AppEnvironment

public enum class DebugBuildKind(public val wire: String) {
    DEVELOPMENT("development"), TEST("test"), STORE("store");

    public companion object {
        public fun of(reason: AppEnvironment.Reason): DebugBuildKind = when (reason) {
            AppEnvironment.Reason.DEBUG_BUILD, AppEnvironment.Reason.SIMULATOR, AppEnvironment.Reason.XCODE,
            AppEnvironment.Reason.DEVELOPMENT_SIGNED, AppEnvironment.Reason.DEBUGGABLE -> DEVELOPMENT
            AppEnvironment.Reason.TESTFLIGHT, AppEnvironment.Reason.PLAY_TEST -> TEST
            AppEnvironment.Reason.APP_STORE, AppEnvironment.Reason.PLAY_STORE, AppEnvironment.Reason.SIDELOADED -> STORE
        }
    }
}

public enum class DebugGroup(public val wire: String) { READ("read"), OVERRIDE("override"), DEVELOPMENT("development") }

public enum class DebugOpening(public val wire: String) {
    SHAKE("shake"), TAP("tap"), LINK("link"), LAUNCH("launch");

    public companion object {
        public fun of(wire: String): DebugOpening? = entries.firstOrNull { it.wire == wire }
    }
}

public data class DebugVisibility(
    val build: DebugBuildKind,
    val groups: Set<DebugGroup>,
    val readsOverrides: Boolean,
    val opens: Set<DebugOpening>,
) {
    public fun shows(group: DebugGroup): Boolean = group in groups

    public fun opens(via: DebugOpening): Boolean = via in opens

    public companion object {
        public const val OWNER: String = "internal_owner"
        public const val TESTER: String = "internal_tester"
        public val MARKS: Set<String> = setOf(OWNER, TESTER)

        public fun of(reason: AppEnvironment.Reason, marks: Set<String>): DebugVisibility {
            val build = DebugBuildKind.of(reason)
            val marked = marks.any { it in MARKS }
            return when (build) {
                DebugBuildKind.DEVELOPMENT -> DebugVisibility(build, DebugGroup.entries.toSet(), true, DebugOpening.entries.toSet())
                DebugBuildKind.TEST -> DebugVisibility(
                    build,
                    if (marked) setOf(DebugGroup.READ, DebugGroup.OVERRIDE) else setOf(DebugGroup.READ),
                    marked,
                    setOf(DebugOpening.SHAKE, DebugOpening.TAP, DebugOpening.LINK),
                )
                DebugBuildKind.STORE -> DebugVisibility(
                    build,
                    if (marked) setOf(DebugGroup.READ) else emptySet(),
                    false,
                    if (marked) setOf(DebugOpening.TAP, DebugOpening.LINK) else emptySet(),
                )
            }
        }
    }
}
