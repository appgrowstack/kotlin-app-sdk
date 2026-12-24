package com.appgrowstack.campaign

public data class ScreenFlowStep(
    val screen: CampaignScreenRef,
    val offering: String? = null,
    val offer: String? = null,
    val next: Map<String, String> = emptyMap(),
)

public data class ScreenFlow(val start: String, val steps: Map<String, ScreenFlowStep>) {
    public fun step(offer: String): String? = steps.keys.sorted().firstOrNull { steps.getValue(it).offer == offer }

    public companion object {
        public const val END: String = "end"
        public const val MAX_STEPS: Int = 12
    }
}

public enum class ScreenFlowResult(public val wire: String) {
    CLOSE("close"), PURCHASED("purchased"), RESTORED("restored"), FAILED("failed"), EXPIRED("expired");

    public companion object {
        public fun of(wire: String): ScreenFlowResult? = entries.firstOrNull { it.wire == wire }
    }
}

public sealed interface ScreenFlowInput {
    public data class Sdk(val result: ScreenFlowResult) : ScreenFlowInput
    public data class Bridge(val name: String) : ScreenFlowInput
}

public enum class ScreenFlowPresentation(public val wire: String) { REPLACE("replace"), OVERLAY("overlay"), POP("pop"), CLOSE("close") }

public enum class ScreenFlowCampaignResult(public val wire: String) { PURCHASED("purchased"), CLOSED("closed") }

public data class ScreenFlowMove(
    val error: String?,
    val to: String?,
    val skipped: List<String>,
    val presentation: ScreenFlowPresentation?,
    val stack: List<String>,
    val outcome: ScreenFlowCampaignResult?,
)

public data class ScreenFlowProblem(val check: String, val step: String?)

public data class ScreenFlowOffer(val id: String, val offering: String? = null, val windowMinutes: Int? = null)

public object ScreenFlowRules {
    public const val UNKNOWN_STEP: String = "unknown_step"
    private val OVERLAY_KINDS = setOf(RemoteScreenKind.SHEET, RemoteScreenKind.MODAL)

    private fun targetOf(step: ScreenFlowStep, result: String): String =
        step.next[result] ?: if (result == ScreenFlowResult.EXPIRED.wire) step.next[ScreenFlowResult.CLOSE.wire] ?: ScreenFlow.END else ScreenFlow.END

    private fun skipClosed(flow: ScreenFlow, from: String, windows: Map<String, OfferWindowState?>): Pair<String, List<String>> {
        val skipped = mutableListOf<String>()
        var current = from
        while (current != ScreenFlow.END && current !in skipped) {
            val step = flow.steps[current] ?: break
            val offer = step.offer ?: break
            val window = windows[offer]
            if (window != OfferWindowState.USED && window != OfferWindowState.EXPIRED) break
            skipped += current
            current = targetOf(step, ScreenFlowResult.CLOSE.wire)
        }
        return current to skipped
    }

    private fun refused(stack: List<String>) = ScreenFlowMove(UNKNOWN_STEP, null, emptyList(), null, stack, null)

    public fun step(
        flow: ScreenFlow?,
        kinds: Map<String, RemoteScreenKind>,
        windows: Map<String, OfferWindowState?>,
        stack: List<String>,
        input: ScreenFlowInput?,
    ): ScreenFlowMove {
        if (flow == null) return refused(stack)
        val current = stack.lastOrNull()
        var resultName: String? = null
        val wanted = if (input == null || current == null) {
            flow.start
        } else {
            val step = flow.steps[current] ?: return refused(stack)
            resultName = when (input) {
                is ScreenFlowInput.Bridge -> input.name.also { name ->
                    if (!RemoteScreenFlowStep.NAME.matches(name) || name in RemoteScreenFlowStep.RESERVED || name !in step.next) return refused(stack)
                }
                is ScreenFlowInput.Sdk -> input.result.wire
            }
            targetOf(step, resultName)
        }
        val (to, skipped) = skipClosed(flow, wanted, windows)
        if (to == ScreenFlow.END) {
            val bought = resultName == ScreenFlowResult.PURCHASED.wire || resultName == ScreenFlowResult.RESTORED.wire
            return ScreenFlowMove(null, to, skipped, ScreenFlowPresentation.CLOSE, emptyList(), if (bought) ScreenFlowCampaignResult.PURCHASED else ScreenFlowCampaignResult.CLOSED)
        }
        val below = stack.indexOf(to)
        if (below >= 0) return ScreenFlowMove(null, to, skipped, ScreenFlowPresentation.POP, stack.take(below + 1), null)
        if (stack.isNotEmpty() && (kinds[to] ?: RemoteScreenKind.FULLSCREEN) in OVERLAY_KINDS) {
            return ScreenFlowMove(null, to, skipped, ScreenFlowPresentation.OVERLAY, stack + to, null)
        }
        return ScreenFlowMove(null, to, skipped, ScreenFlowPresentation.REPLACE, listOf(to), null)
    }

    public fun check(flow: ScreenFlow, offers: List<ScreenFlowOffer>, otherOfferSteps: List<String>): List<ScreenFlowProblem> {
        val out = mutableListOf<ScreenFlowProblem>()
        val ids = flow.steps.keys.toList()
        if (ids.size > ScreenFlow.MAX_STEPS) out += ScreenFlowProblem("flow.too_many_steps", null)
        if (flow.start !in flow.steps) out += ScreenFlowProblem("flow.unknown_start", null)
        val seenOffers = otherOfferSteps.toMutableSet()
        for (id in ids) {
            val step = flow.steps.getValue(id)
            for (target in step.next.values) if (target != ScreenFlow.END && target !in flow.steps) out += ScreenFlowProblem("flow.unknown_target", id)
            val offerId = step.offer ?: continue
            val offer = offers.firstOrNull { it.id == offerId }
            if (offer?.windowMinutes == null) out += ScreenFlowProblem("flow.unknown_offer", id)
            else if (step.offering != null && step.offering != offer.offering) out += ScreenFlowProblem("flow.offering_mismatch", id)
            if (offerId in seenOffers) out += ScreenFlowProblem("flow.offer_twice", id)
            seenOffers += offerId
        }
        fun edges(id: String): Set<String> {
            val next = flow.steps[id]?.next.orEmpty()
            val targets = next.values.toMutableSet()
            for (result in ScreenFlowResult.entries) if (result != ScreenFlowResult.EXPIRED && result.wire !in next) targets += ScreenFlow.END
            return targets
        }
        val reached = linkedSetOf<String>()
        fun walk(id: String) {
            if (id in reached || id !in flow.steps) return
            reached += id
            edges(id).forEach(::walk)
        }
        walk(flow.start)
        for (id in ids) if (id !in reached) out += ScreenFlowProblem("flow.unreachable_step", id)
        val endsAt = mutableSetOf<String>()
        var grew = true
        while (grew) {
            grew = false
            for (id in ids) {
                if (id in endsAt || edges(id).none { it == ScreenFlow.END || it in endsAt }) continue
                endsAt += id
                grew = true
            }
        }
        for (id in ids) if (id in reached && id !in endsAt) out += ScreenFlowProblem("flow.no_end", id)
        return out
    }
}
