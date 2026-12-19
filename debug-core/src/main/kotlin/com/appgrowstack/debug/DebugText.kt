package com.appgrowstack.debug

import java.util.Locale

public class DebugText private constructor(private val ja: Boolean) {
    public fun title(itemId: String, resets: List<DebugReset> = emptyList(), scenarios: List<DebugScenario> = emptyList()): String {
        if (itemId.startsWith(DebugItems.SCENARIO_PREFIX)) {
            val id = itemId.removePrefix(DebugItems.SCENARIO_PREFIX)
            return scenarios.firstOrNull { it.id == id }?.title ?: id
        }
        if (itemId.startsWith(DebugItems.RESET_PREFIX) && itemId != DebugItems.RESET_EVERYTHING) {
            val id = itemId.removePrefix(DebugItems.RESET_PREFIX)
            if (id == DebugReset.ONBOARDING) return pick("Start onboarding again", "オンボーディングをやり直す")
            return resets.firstOrNull { it.id == id }?.title ?: SDK_RESETS[id]?.let { pick(it.first, it.second) } ?: id
        }
        return ITEMS[itemId]?.let { pick(it.first, it.second) } ?: itemId
    }

    public val actual: String get() = pick("Actual", "実際のまま")
    public val premium: String get() = "Premium"
    public val free: String get() = pick("Free", "無料")
    public val expired: String get() = pick("Expired", "期限切れ")
    public val confirm: String get() = pick("Erase", "消す")
    public val cancel: String get() = pick("Cancel", "やめる")
    public val close: String get() = pick("Close", "閉じる")
    public val refresh: String get() = pick("Read again", "今読み直す")
    public val copy: String get() = pick("Copy", "コピー")
    public val sendNow: String get() = pick("Send now", "今送る")
    public val open: String get() = pick("Open", "開く")
    public val reset: String get() = pick("Reset", "戻す")
    public val apply: String get() = pick("Apply", "当てる")
    public val none: String get() = pick("None", "無い")
    public val production: String get() = pick("Production", "本番")
    public val staging: String get() = "Staging"
    public val local: String get() = pick("Local", "手元")
    public val unknownScenario: String get() = pick("Unknown scenario", "知らないシナリオ")
    public val confirmReset: String get() = pick("Erase this on this device?", "この端末で消しますか？")
    public val purchaseQuestion: String get() = pick("Simulated purchase", "模擬の購入")
    public val restoreQuestion: String get() = pick("Simulated restore", "模擬の復元")

    public fun answer(answer: DebugAnswer): String = when (answer) {
        DebugAnswer.SUCCESS -> pick("Success", "成功")
        DebugAnswer.CANCELLED -> pick("Cancelled", "取り消し")
        DebugAnswer.PENDING -> pick("Pending", "保留")
        DebugAnswer.FAILED -> pick("Failed", "失敗")
        DebugAnswer.RESTORED -> pick("Something to restore", "戻す物あり")
        DebugAnswer.NOTHING -> pick("Nothing to restore", "戻す物無し")
    }

    public fun clock(offsetS: Long): String {
        val sign = if (offsetS < 0) "-" else "+"
        val s = kotlin.math.abs(offsetS)
        return when {
            s % DebugClock.DAY == 0L -> "$sign${s / DebugClock.DAY}${pick("d", "日")}"
            s % DebugClock.HOUR == 0L -> "$sign${s / DebugClock.HOUR}${pick("h", "時間")}"
            else -> "$sign${s}${pick("s", "秒")}"
        }
    }

    public fun banner(overrides: DebugOverrides): String? {
        if (!overrides.isActive) return null
        val parts = buildList {
            overrides.entitlement?.let { e ->
                val kind = when (e.kind) {
                    DebugEntitlementKind.PREMIUM -> premium
                    DebugEntitlementKind.FREE -> free
                    DebugEntitlementKind.EXPIRED -> expired
                }
                add(if (e.productId != null) "$kind${pick(" (", "（")}${e.productId}${pick(")", "）")}" else kind)
            }
            if (overrides.purchaseSimulation) add(pick("Simulated purchases", "模擬の購入"))
            if (overrides.clockOffsetS != 0L) add("${pick("Clock", "時計")} ${clock(overrides.clockOffsetS)}")
            if (overrides.experiments.isNotEmpty()) add(overrides.experiments.entries.joinToString(pick(", ", "・")) { "${it.key}=${it.value}" })
            overrides.source?.let { add("${pick("Source", "取得先")} ${if (it is DebugSource.Local) local else staging}") }
        }
        return pick("Overriding: ", "上書き中: ") + parts.joinToString(pick(" · ", "・"))
    }

    private fun pick(en: String, ja: String): String = if (this.ja) ja else en

    public companion object {
        public val EN: DebugText = DebugText(false)
        public val JA: DebugText = DebugText(true)

        public fun of(locale: Locale = Locale.getDefault()): DebugText = if (locale.language == "ja") JA else EN

        private val ITEMS = mapOf(
            DebugItems.BOARD_STATE to ("State" to "状態"),
            DebugItems.BOARD_ENTITLEMENT to ("Entitlement" to "権利"),
            DebugItems.BOARD_SET to ("Loaded set" to "読んだ組"),
            DebugItems.BOARD_CAMPAIGNS to ("Campaigns" to "件の一覧"),
            DebugItems.BOARD_TRACES to ("Decision traces" to "判定の跡"),
            DebugItems.BOARD_EXPLAIN to ("Try with current values" to "今の値で試す"),
            DebugItems.BOARD_EVENTS to ("Recent events" to "最近の計測"),
            DebugItems.BOARD_SESSIONS to ("Session" to "セッション"),
            DebugItems.BOARD_OFFERS to ("Offer windows" to "オファーの期間"),
            DebugItems.EXPORT to ("Export" to "書き出す"),
            DebugItems.INTERNAL_DEVICE to ("Leave this device out of counts" to "この端末を集計から外す"),
            DebugItems.ENTITLEMENT_OVERRIDE to ("Override entitlement" to "権利の上書き"),
            DebugItems.PURCHASE_SIMULATE to ("Simulate purchases" to "模擬の購入"),
            DebugItems.PRESENT_PLACEMENT to ("Show a placement" to "プレースメントを出す"),
            DebugItems.PRESENT_CAMPAIGN to ("Show a campaign" to "件を出す"),
            DebugItems.PRESENT_SCREEN to ("Show a screen" to "画面を出す"),
            DebugItems.PRESENT_LINK to ("Open a link" to "リンクで出す"),
            DebugItems.RESET_EVERYTHING to ("Start as a new person" to "新しい人として始める"),
            DebugItems.CLOCK_OFFSET to ("Move the clock" to "時計を進める"),
            DebugItems.EXPERIMENT_PIN to ("Pin experiment variants" to "実験の案の固定"),
            DebugItems.OFFERS_CLEAR to ("Erase offer records" to "オファーの記録を消す"),
            DebugItems.SOURCE to ("Source" to "取得先"),
        )

        private val SDK_RESETS = mapOf(
            DebugReset.CAMPAIGN_COUNTS to ("Erase campaign counts" to "件の回数の記録を消す"),
            DebugReset.CAMPAIGN_SIDES to ("Erase holdout sides" to "holdoutの側を消す"),
            DebugReset.CAMPAIGN_SET to ("Erase the loaded set" to "手元の組を消す"),
            DebugReset.ENTITLEMENT_CACHE to ("Erase the entitlement cache" to "権利のキャッシュを消す"),
            DebugReset.OFFERS to ("Erase offer windows" to "オファーの期間を消す"),
            DebugReset.FIRST_LAUNCH to ("Erase the first launch" to "初回の起動を消す"),
            DebugReset.OVERRIDES to ("Erase all overrides" to "上書きを全部消す"),
        )
    }
}
