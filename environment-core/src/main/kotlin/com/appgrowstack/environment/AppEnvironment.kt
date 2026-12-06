package com.appgrowstack.environment

public data class AppEnvironment(val reason: Reason) {
    public enum class Value(public val wire: String) { PRODUCTION("production"), SANDBOX("sandbox") }

    public enum class Reason(public val wire: String) {
        APP_STORE("app_store"),
        TESTFLIGHT("testflight"),
        XCODE("xcode"),
        SIMULATOR("simulator"),
        DEBUG_BUILD("debug_build"),
        DEVELOPMENT_SIGNED("development_signed"),
        PLAY_STORE("play_store"),
        PLAY_TEST("play_test"),
        DEBUGGABLE("debuggable"),
        SIDELOADED("sideloaded"),
        ;

        public companion object {
            public fun of(wire: String?): Reason? = entries.firstOrNull { it.wire == wire }
        }
    }

    val value: Value get() = if (reason == Reason.APP_STORE || reason == Reason.PLAY_STORE) Value.PRODUCTION else Value.SANDBOX

    val isSandbox: Boolean get() = value == Value.SANDBOX

    val channel: String
        get() = when (reason) {
            Reason.APP_STORE -> "appstore"
            Reason.TESTFLIGHT -> "testflight"
            Reason.PLAY_STORE -> "play"
            Reason.PLAY_TEST -> "play_test"
            Reason.XCODE, Reason.SIMULATOR, Reason.DEBUG_BUILD, Reason.DEVELOPMENT_SIGNED, Reason.DEBUGGABLE, Reason.SIDELOADED -> "debug"
        }

    val header: String get() = "${value.wire}/${reason.wire}"

    public companion object {
        public const val PLAY_STORE_INSTALLER: String = "com.android.vending"

        public fun resolve(debuggable: Boolean, playTest: Boolean, installer: String?): AppEnvironment = AppEnvironment(
            when {
                debuggable -> Reason.DEBUGGABLE
                playTest -> Reason.PLAY_TEST
                installer != PLAY_STORE_INSTALLER -> Reason.SIDELOADED
                else -> Reason.PLAY_STORE
            },
        )
    }
}
