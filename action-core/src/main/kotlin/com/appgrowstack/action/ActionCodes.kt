package com.appgrowstack.action

public object ActionCode {
    public const val MAX_LENGTH: Int = 40

    private val VALID = Regex("^[a-z][a-z0-9_]{0,39}$")

    public fun isValid(code: String): Boolean = VALID.matches(code)

    internal fun normalized(code: String): String {
        if (isValid(code)) return code
        var text = code.lowercase().map { if (it in 'a'..'z' || it in '0'..'9') it else '_' }.joinToString("")
        if (text.isNotEmpty() && text.first() !in 'a'..'z') text = "x$text"
        return text.take(MAX_LENGTH).ifEmpty { "unknown" }
    }
}

public class ActionReason private constructor(public val code: String) {
    override fun equals(other: Any?): Boolean = other is ActionReason && other.code == code

    override fun hashCode(): Int = code.hashCode()

    override fun toString(): String = code

    public val isCommon: Boolean get() = this in COMMON

    public companion object {
        public fun of(code: String): ActionReason = ActionReason(ActionCode.normalized(code))

        public val OFFLINE: ActionReason = of("offline")
        public val LIMIT: ActionReason = of("limit")
        public val NOT_ALLOWED: ActionReason = of("not_allowed")
        public val NO_DATA: ActionReason = of("no_data")
        public val SERVER: ActionReason = of("server")
        public val TIMEOUT: ActionReason = of("timeout")
        public val BUSY: ActionReason = of("busy")
        public val NOT_SIGNED_IN: ActionReason = of("not_signed_in")
        public val UNAVAILABLE: ActionReason = of("unavailable")
        public val CANCELLED: ActionReason = of("cancelled")
        public val UNKNOWN: ActionReason = of("unknown")

        public val COMMON: List<ActionReason> = listOf(
            OFFLINE, LIMIT, NOT_ALLOWED, NO_DATA, SERVER, TIMEOUT, BUSY, NOT_SIGNED_IN, UNAVAILABLE, CANCELLED, UNKNOWN,
        )
    }
}

public class ActionId private constructor(public val code: String) {
    override fun equals(other: Any?): Boolean = other is ActionId && other.code == code

    override fun hashCode(): Int = code.hashCode()

    override fun toString(): String = code

    public companion object {
        public fun of(code: String): ActionId = ActionId(ActionCode.normalized(code))
    }
}
