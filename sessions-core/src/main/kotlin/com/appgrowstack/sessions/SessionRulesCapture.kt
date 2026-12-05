package com.appgrowstack.sessions

public enum class SessionBlankReason(public val value: String) {
    NO_CAPTURE("no_capture"),
    SECURE("secure"),
    MASKING_FAILED("masking_failed"),
    UNSUPPORTED("unsupported"),
}

public data class SessionCaptureScene(
    val noCaptureHeld: Boolean = false,
    val overlayShown: Boolean = false,
    val secure: Boolean = false,
    val screen: String? = null,
)

public fun SessionRules.blankReason(scene: SessionCaptureScene, noCaptureScreens: Set<String> = emptySet()): SessionBlankReason? = when {
    scene.secure -> SessionBlankReason.SECURE
    scene.noCaptureHeld || scene.overlayShown -> SessionBlankReason.NO_CAPTURE
    scene.screen != null && scene.screen in noCaptureScreens -> SessionBlankReason.NO_CAPTURE
    else -> null
}

public class NoCaptureHold internal constructor(private val onEnd: (NoCaptureHold) -> Unit) {
    private var hasLeft = false

    @Volatile public var ended: Boolean = false
        private set

    public fun left(ownerResumed: Boolean) {
        hasLeft = true
        if (ownerResumed) end()
    }

    public fun ownerResumed() {
        if (hasLeft) end()
    }

    public fun ownerDestroyed(): Unit = end()

    private fun end() {
        if (ended) return
        ended = true
        onEnd(this)
    }
}
