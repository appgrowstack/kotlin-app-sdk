package com.appgrowstack.campaign

public object CampaignScreenMapping {
    public fun spec(screen: CampaignScreen): RemoteScreenSpec? {
        val kind = RemoteScreenKind.of(screen.kind) ?: return null
        return RemoteScreenSpec(
            id = screen.id,
            sha256 = screen.sha256,
            kind = kind,
            scriptSha256 = screen.scriptSha256,
            fallback = screen.fallback,
            minHost = screen.minHost["android"],
            facts = screen.facts,
            swipeToDismiss = screen.swipeToDismiss,
            presentation = RemoteScreenPresentation.of(screen.presentation),
            close = RemoteScreenClose.of(screen.close),
            dismissAfterSeconds = screen.dismissAfterSeconds,
            surface = screen.surface,
        )
    }

    public fun specs(set: CampaignSet): Map<String, RemoteScreenSpec> = set.screens.values.mapNotNull(::spec).associateBy { it.id }

    public fun ladder(tiers: List<CampaignPriceTier>): List<RemoteScreenPriceTier> =
        tiers.map { RemoteScreenPriceTier(it.id, it.offering, it.default) }

    public fun presented(presented: RemoteScreenPresented, sinceTapMs: Long, factsMs: Long?, tappedAtMs: Long, decidedAtMs: Long): CampaignScreenPresented {
        fun since(at: Long?): Long? = at?.let { maxOf(0L, it - tappedAtMs) }
        return CampaignScreenPresented(
            screen = presented.screen,
            render = CampaignScreenPresented.Render.entries.first { it.code == presented.render.code },
            miss = CampaignScreenPresented.Miss.entries.first { it.code == presented.miss.code },
            registerMs = maxOf(0L, sinceTapMs),
            decideMs = maxOf(0L, decidedAtMs - tappedAtMs),
            factsMs = factsMs?.coerceAtLeast(0L),
            readyMs = since(presented.readyAtMs),
            presentMs = since(presented.presentAtMs),
            presentedMs = since(presented.presentedAtMs),
            fallbackReason = presented.fallbackReason?.let { reason -> CampaignScreenPresented.FallbackReason.entries.first { it.code == reason.code } },
        )
    }

    public fun request(
        choice: CampaignScreenChoice,
        set: CampaignSet,
        source: String? = null,
        facts: Map<String, CampaignValue> = emptyMap(),
        personTier: String? = null,
        assignmentSource: String? = null,
        storefront: String? = null,
        offering: String? = null,
    ): RemoteScreenRequest? {
        val spec = spec(choice.screen) ?: return null
        val pinned = offering ?: choice.paywall?.offering
        val tier = if (pinned == null) RemoteScreenPricing.tier(ladder(set.pricing), personTier, assignmentSource, storefront) else null
        return RemoteScreenRequest(
            screen = spec,
            screens = specs(set),
            placement = choice.placement,
            source = source,
            campaign = choice.campaign,
            priceTier = tier?.id,
            offering = pinned ?: tier?.offering,
            setVersion = choice.setVersion,
            assignmentSource = assignmentSource,
            facts = facts.mapValues { it.value.toJson() },
        )
    }
}
