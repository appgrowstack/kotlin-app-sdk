package com.appgrowstack.campaign

public enum class PaywallGate(public val wire: String) {
    PURCHASE("purchase"), NONE("none");

    public companion object {
        public fun of(wire: String?): PaywallGate? = entries.firstOrNull { it.wire == wire }
    }
}

public enum class PaywallCloseButton(public val wire: String) {
    ALWAYS("always"), NEVER("never"), IF_FOLLOW_UP("if_follow_up");

    public companion object {
        public fun of(wire: String?): PaywallCloseButton? = entries.firstOrNull { it.wire == wire }
    }
}

public data class CampaignPaywall(
    val gate: PaywallGate? = null,
    val closeButton: PaywallCloseButton? = null,
    val offering: String? = null,
) {
    val resolvedGate: PaywallGate get() = gate ?: PaywallGate.NONE
    val resolvedCloseButton: PaywallCloseButton get() = closeButton ?: PaywallCloseButton.ALWAYS

    public companion object {
        public val MINIMAL: CampaignPaywall = CampaignPaywall(PaywallGate.PURCHASE, PaywallCloseButton.NEVER)
        public val CLOSABLE_MINIMAL: CampaignPaywall = CampaignPaywall(PaywallGate.PURCHASE, PaywallCloseButton.ALWAYS)
    }
}

public data class PaywallPlacement(
    val name: String,
    val fallbackGate: PaywallGate = PaywallGate.NONE,
    val forEntitled: Boolean = name in FOR_ENTITLED,
) {
    public companion object {
        public val FOR_ENTITLED: Set<String> = setOf("subscriber_monthly")
    }
}

public enum class PaywallOutcomeKind(public val wire: String) {
    ENTITLED("entitled"), PURCHASED("purchased"), RESTORED("restored"), CLOSED("closed"), SKIPPED("skipped"),
}

public enum class PaywallShownKind(public val wire: String) {
    PURCHASED("purchased"), RESTORED("restored"), CLOSED("closed"), ENTITLED_WHILE_SHOWN("entitled_while_shown"), SCREEN_FAILED("screen_failed"),
}

public enum class PaywallFollowUpResult(public val wire: String) { PURCHASED("purchased"), CLOSED("closed") }

public data class PaywallShownResult(
    val kind: PaywallShownKind,
    val followUp: PaywallFollowUpResult? = null,
    val minimal: PaywallShownKind? = null,
)

public enum class PaywallShown(public val wire: String) { NOTHING("nothing"), CAMPAIGN("campaign"), BUNDLED("bundled"), MINIMAL("minimal") }

public enum class PaywallFollowUp(public val wire: String) { NONE("none"), OVER_ORIGINAL("over_original"), AFTER_CLOSE("after_close") }

public data class PaywallGateInput(
    val entitled: Boolean,
    val placement: PaywallPlacement,
    val campaign: CampaignPaywall?,
    val bundled: CampaignPaywall?,
    val followUp: Boolean,
    val result: PaywallShownResult?,
    val minimalClosable: Boolean = false,
)

public data class PaywallGateDecision(
    val shown: PaywallShown,
    val gate: PaywallGate?,
    val closeButtonShown: Boolean?,
    val backCloses: Boolean?,
    val followUp: PaywallFollowUp,
    val backToOriginal: Boolean,
    val featureCalled: Boolean,
    val outcome: PaywallOutcomeKind?,
)

public object PaywallRules {
    public fun closeShown(button: PaywallCloseButton, followUp: Boolean): Boolean =
        button == PaywallCloseButton.ALWAYS || (button == PaywallCloseButton.IF_FOLLOW_UP && followUp)

    public fun shown(input: PaywallGateInput): Pair<PaywallShown, CampaignPaywall>? = when {
        input.entitled && !input.placement.forEntitled -> null
        input.campaign != null -> PaywallShown.CAMPAIGN to input.campaign
        input.placement.fallbackGate == PaywallGate.NONE -> null
        input.bundled != null -> PaywallShown.BUNDLED to input.bundled
        else -> PaywallShown.MINIMAL to if (input.minimalClosable) CampaignPaywall.CLOSABLE_MINIMAL else CampaignPaywall.MINIMAL
    }

    public fun gate(input: PaywallGateInput): PaywallGateDecision {
        if (input.entitled && !input.placement.forEntitled) return nothing(PaywallOutcomeKind.ENTITLED)
        val (shown, values) = shown(input) ?: return nothing(PaywallOutcomeKind.SKIPPED)
        val gate = values.resolvedGate
        val close = closeShown(values.resolvedCloseButton, input.followUp)
        val base = PaywallGateDecision(shown, gate, close, close, PaywallFollowUp.NONE, backToOriginal = false, featureCalled = false, outcome = null)
        val result = input.result ?: return base
        return when (result.kind) {
            PaywallShownKind.PURCHASED -> base.copy(featureCalled = true, outcome = PaywallOutcomeKind.PURCHASED)
            PaywallShownKind.RESTORED -> base.copy(featureCalled = true, outcome = PaywallOutcomeKind.RESTORED)
            PaywallShownKind.ENTITLED_WHILE_SHOWN -> base.copy(featureCalled = true, outcome = PaywallOutcomeKind.ENTITLED)
            PaywallShownKind.SCREEN_FAILED -> {
                if (gate == PaywallGate.NONE) return base.copy(featureCalled = true, outcome = PaywallOutcomeKind.SKIPPED)
                val minimal = base.copy(shown = PaywallShown.MINIMAL, closeButtonShown = input.minimalClosable, backCloses = input.minimalClosable)
                when (result.minimal) {
                    null -> minimal
                    PaywallShownKind.CLOSED -> minimal.copy(outcome = PaywallOutcomeKind.CLOSED)
                    PaywallShownKind.ENTITLED_WHILE_SHOWN -> minimal.copy(featureCalled = true, outcome = PaywallOutcomeKind.ENTITLED)
                    PaywallShownKind.RESTORED -> minimal.copy(featureCalled = true, outcome = PaywallOutcomeKind.RESTORED)
                    else -> minimal.copy(featureCalled = true, outcome = PaywallOutcomeKind.PURCHASED)
                }
            }
            PaywallShownKind.CLOSED -> {
                val followUp = when {
                    !input.followUp || result.followUp == null -> PaywallFollowUp.NONE
                    gate == PaywallGate.PURCHASE -> PaywallFollowUp.OVER_ORIGINAL
                    else -> PaywallFollowUp.AFTER_CLOSE
                }
                val withFollowUp = base.copy(followUp = followUp)
                when {
                    followUp != PaywallFollowUp.NONE && result.followUp == PaywallFollowUpResult.PURCHASED ->
                        withFollowUp.copy(featureCalled = true, outcome = PaywallOutcomeKind.PURCHASED)
                    gate == PaywallGate.NONE -> withFollowUp.copy(featureCalled = true, outcome = PaywallOutcomeKind.CLOSED)
                    followUp != PaywallFollowUp.NONE -> withFollowUp.copy(backToOriginal = true)
                    else -> withFollowUp.copy(outcome = PaywallOutcomeKind.CLOSED)
                }
            }
        }
    }

    internal fun nothing(outcome: PaywallOutcomeKind) = PaywallGateDecision(
        PaywallShown.NOTHING, null, null, null, PaywallFollowUp.NONE, backToOriginal = false, featureCalled = true, outcome = outcome,
    )
}
