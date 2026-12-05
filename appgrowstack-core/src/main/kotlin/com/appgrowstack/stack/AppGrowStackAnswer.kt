package com.appgrowstack.stack

public enum class AppGrowStackAnswer {
    Accepted,
    RetryLater,
    Rejected,
    ;

    public companion object {
        public fun of(status: Int): AppGrowStackAnswer = when (status) {
            in 200..299 -> Accepted
            401, 403, 408, 429 -> RetryLater
            in 400..499 -> Rejected
            else -> RetryLater
        }
    }
}
