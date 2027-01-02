package com.appgrowstack.debug

import java.net.URI
import java.time.Instant

public class DebugReset(public val id: String, public val title: String, public val reset: suspend () -> Unit) {
    init {
        require(ID.matches(id) && id !in SDK && id != EVERYTHING) { "DebugReset: id は [a-z][a-z0-9_.-]{0,63} で、SDK の消す項目と重ならない（$id）" }
    }

    public companion object {
        public const val ONBOARDING: String = "onboarding"
        public const val CAMPAIGN_COUNTS: String = "campaign.counts"
        public const val CAMPAIGN_SIDES: String = "campaign.sides"
        public const val CAMPAIGN_SET: String = "campaign.set"
        public const val ENTITLEMENT_CACHE: String = "entitlement.cache"
        public const val OFFERS: String = "offers"
        public const val FIRST_LAUNCH: String = "first_launch"
        public const val OVERRIDES: String = "overrides"
        public const val EVERYTHING: String = "everything"
        public val SDK: List<String> = listOf(CAMPAIGN_COUNTS, CAMPAIGN_SIDES, CAMPAIGN_SET, ENTITLEMENT_CACHE, OFFERS, FIRST_LAUNCH, OVERRIDES)
        internal val ID = Regex("[a-z][a-z0-9_.-]{0,63}")
    }
}

public interface DebugScenarioContext {
    public fun fixClock(at: Instant)
    public fun overrideEntitlement(override: DebugEntitlementOverride?)
    public fun simulatePurchases(on: Boolean)
    public fun isolate()
}

public enum class DebugScenarioBuilds(public val group: DebugGroup) {
    DEVELOPMENT(DebugGroup.DEVELOPMENT), DEVELOPMENT_AND_TEST(DebugGroup.OVERRIDE)
}

public class DebugScenario(
    public val id: String,
    public val title: String,
    public val builds: DebugScenarioBuilds = DebugScenarioBuilds.DEVELOPMENT,
    public val apply: suspend (DebugScenarioContext) -> Unit,
) {
    init {
        require(ID.matches(id)) { "DebugScenario: id は [a-z][a-z0-9_-]{0,63}（$id）" }
    }

    public companion object {
        public val ID: Regex = Regex("[a-z][a-z0-9_-]{0,63}")
    }
}

public data class DebugLaunchRequest(val opensMenu: Boolean = false, val scenario: String? = null) {
    val isEmpty: Boolean get() = !opensMenu && scenario == null

    public companion object {
        public val NONE: DebugLaunchRequest = DebugLaunchRequest()
    }
}

public sealed interface DebugLink {
    public data object Menu : DebugLink
    public data class Preview(val url: String) : DebugLink
    public data class OwnerClaim(val url: String) : DebugLink

    public companion object {
        public const val MENU_PATH: String = "/app/debug"
        public const val PREVIEW_PATH: String = "/app/preview/"
        public const val OWNER_CLAIM_PATH: String = "/app/owner-claim/"

        public fun parse(url: String, webDomain: String? = null): DebugLink? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            if (!uri.scheme.equals("https", ignoreCase = true)) return null
            if (webDomain != null && !uri.host.equals(webDomain, ignoreCase = true)) return null
            val path = uri.rawPath ?: return null
            return when {
                path == MENU_PATH || path == "$MENU_PATH/" -> Menu
                path.startsWith(PREVIEW_PATH) && path.length > PREVIEW_PATH.length -> Preview(url)
                path.startsWith(OWNER_CLAIM_PATH) && path.length > OWNER_CLAIM_PATH.length -> OwnerClaim(url)
                else -> null
            }
        }
    }
}
