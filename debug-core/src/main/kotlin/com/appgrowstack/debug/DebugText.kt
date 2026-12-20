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
            SDK_RESETS[id]?.let { return pick(it.first, it.second) }
            return resets.firstOrNull { it.id == id }?.title?.let(::erase) ?: id
        }
        return ITEMS[itemId]?.let { pick(it.first, it.second) } ?: itemId
    }

    public fun erase(title: String): String = pick("Erase $title", "${title}を消す")

    public fun section(section: DebugSection): String = when (section) {
        DebugSection.MAIN -> pick("Common", "よく使う")
        DebugSection.SHOW -> pick("Show a screen now (ignores conditions)", "条件を無視して画面を出す")
        DebugSection.ERASE -> pick("Erase", "消す")
        DebugSection.DEVICE -> pick("This device", "この端末")
        DebugSection.INSPECT -> pick("Inspect", "中身を見る")
        DebugSection.DEVELOPMENT -> pick("Development", "開発用")
    }

    public val menuTitle: String get() = pick("Debug", "デバッグ")
    public val actual: String get() = pick("Don't change", "変えない")
    public val premium: String get() = "Premium"
    public val free: String get() = pick("Free", "無料")
    public val expired: String get() = pick("Expired", "期限切れ")
    public val product: String get() = pick("Plan", "プラン")
    public val confirm: String get() = pick("Erase", "消す")
    public val cancel: String get() = pick("Cancel", "やめる")
    public val cannotUndo: String get() = pick("This can't be undone.", "元に戻せません。")
    public val close: String get() = pick("Close", "閉じる")
    public val back: String get() = pick("Back", "戻る")
    public val reload: String get() = pick("Reload", "読み直す")
    public val copy: String get() = pick("Copy", "コピー")
    public val copied: String get() = pick("Copied", "コピーしました")
    public val sendNow: String get() = pick("Send now", "今すぐ送る")
    public val open: String get() = pick("Open", "開く")
    public val run: String get() = pick("Run", "実行")
    public val none: String get() = pick("Not set", "決めない")
    public val production: String get() = pick("Production", "本番")
    public val staging: String get() = pick("Staging", "ステージング")
    public val local: String get() = pick("Local", "手元")
    public val restartNote: String get() = pick("Switch and close the app", "切り替えてアプリを閉じる")
    public val unknownScenario: String get() = pick("Unknown scenario", "見つからないシナリオ")
    public val noChanges: String get() = pick("No changes", "変更なし")
    public val changed: String get() = pick("Changed for testing", "テスト用に変更中")
    public val simulatedPurchases: String get() = pick("Purchases skip the store", "ストアを通さない購入")
    public val date: String get() = pick("Date", "日付")
    public val today: String get() = pick("Today", "今日")
    public val experiments: String get() = pick("Experiments", "実験")
    public val server: String get() = pick("Server", "サーバー")
    public val clockSteps: List<String> get() = listOf(pick("+1 hour", "+1時間"), pick("+1 day", "+1日"), pick("+7 days", "+7日"), pick("+30 days", "+30日"))
    public val setDate: String get() = pick("Go to this date", "この日時にする")
    public val resetClock: String get() = pick("Back to today", "今日に戻す")
    public val purchaseQuestion: String get() = pick("Test purchase", "購入のテスト")
    public val restoreQuestion: String get() = pick("Test restore", "復元のテスト")

    public fun answer(answer: DebugAnswer): String = when (answer) {
        DebugAnswer.SUCCESS -> pick("Success", "成功")
        DebugAnswer.CANCELLED -> pick("Cancelled", "キャンセル")
        DebugAnswer.PENDING -> pick("Pending", "保留")
        DebugAnswer.FAILED -> pick("Failed", "失敗")
        DebugAnswer.RESTORED -> pick("Restored", "復元できる")
        DebugAnswer.NOTHING -> pick("Nothing to restore", "復元する物がない")
    }

    public fun entitlement(kind: DebugEntitlementKind?): String = when (kind) {
        null -> actual
        DebugEntitlementKind.PREMIUM -> premium
        DebugEntitlementKind.FREE -> free
        DebugEntitlementKind.EXPIRED -> expired
    }

    public fun source(source: DebugSource?): String = when (source) {
        null -> production
        DebugSource.Staging -> staging
        is DebugSource.Local -> local
    }

    public fun clock(offsetS: Long): String {
        if (offsetS == 0L) return today
        val sign = if (offsetS < 0) "-" else "+"
        val s = kotlin.math.abs(offsetS)
        return when {
            s % DebugClock.DAY == 0L -> "$sign${s / DebugClock.DAY}${pick("d", "日")}"
            s % DebugClock.HOUR == 0L -> "$sign${s / DebugClock.HOUR}${pick("h", "時間")}"
            else -> "$sign${s}${pick("s", "秒")}"
        }
    }

    public fun summary(overrides: DebugOverrides): String {
        val parts = buildList {
            overrides.entitlement?.let { e ->
                val kind = entitlement(e.kind)
                add(if (e.productId != null) "$kind${pick(" (", "（")}${e.productId}${pick(")", "）")}" else kind)
            }
            if (overrides.purchaseSimulation) add(simulatedPurchases)
            if (overrides.clockOffsetS != 0L) add("$date ${clock(overrides.clockOffsetS)}")
            if (overrides.experiments.isNotEmpty()) add("$experiments ${overrides.experiments.size}${pick("", "件")}")
            overrides.source?.let { add("$server ${source(it)}") }
        }
        if (parts.isEmpty()) return noChanges
        return "$changed: " + parts.joinToString(pick(" · ", "・"))
    }

    private fun pick(en: String, ja: String): String = if (this.ja) ja else en

    public companion object {
        public val EN: DebugText = DebugText(false)
        public val JA: DebugText = DebugText(true)

        public fun of(locale: Locale = Locale.getDefault()): DebugText = if (locale.language == "ja") JA else EN

        private val ITEMS = mapOf(
            DebugItems.ENTITLEMENT_OVERRIDE to ("Subscription status" to "課金の状態"),
            DebugItems.CLOCK_OFFSET to ("Move the app's date" to "アプリの日付を進める"),
            DebugItems.PURCHASE_SIMULATE to ("Test purchases without paying" to "お金を払わずに購入を試す"),
            DebugItems.EXPERIMENT_PIN to ("Choose A/B test variants" to "A/Bテストの案を選ぶ"),
            DebugItems.PRESENT_PLACEMENT to ("Show by placement" to "場面を選んで出す"),
            DebugItems.PRESENT_SCREEN to ("Show a screen" to "画面を選んで出す"),
            DebugItems.PRESENT_CAMPAIGN to ("Show a campaign" to "キャンペーンを選んで出す"),
            DebugItems.PRESENT_LINK to ("Open from a link" to "リンクを入れて開く"),
            DebugItems.OFFERS_CLEAR to ("Reset all offers" to "オファーを全部やり直す"),
            DebugItems.RESET_EVERYTHING to ("Erase everything and start over" to "全部消して最初から"),
            DebugItems.INTERNAL_DEVICE to ("Leave this device out of analytics" to "この端末を集計から外す"),
            DebugItems.EXPORT to ("Copy the current state" to "今の状態をまとめてコピー"),
            DebugItems.BOARD_ENTITLEMENT to ("Subscription details" to "課金の状態の詳細"),
            DebugItems.BOARD_TRACES to ("Why a screen showed or not" to "画面を出した・出さなかった理由"),
            DebugItems.BOARD_EXPLAIN to ("Which screen would show now" to "今どの画面が出るか"),
            DebugItems.BOARD_EVENTS to ("Sent events" to "送ったイベント"),
            DebugItems.BOARD_CAMPAIGNS to ("Campaigns" to "キャンペーンの一覧"),
            DebugItems.BOARD_OFFERS to ("Offer timers" to "オファーの残り期間"),
            DebugItems.BOARD_SET to ("Settings from the server" to "サーバーから読んだ設定"),
            DebugItems.BOARD_SESSIONS to ("Session recording status" to "操作の録画の状態"),
            DebugItems.BOARD_STATE to ("App and device" to "アプリと端末の情報"),
            DebugItems.SOURCE to ("Server" to "接続先のサーバー"),
        )

        private val SDK_RESETS = mapOf(
            DebugReset.ONBOARDING to ("Redo onboarding" to "オンボーディングをやり直す"),
            DebugReset.OVERRIDES to ("Undo all test changes" to "テスト用の変更を全部戻す"),
            DebugReset.CAMPAIGN_COUNTS to ("Erase screen show counts" to "画面を出した回数を消す"),
            DebugReset.FIRST_LAUNCH to ("Erase the first open date" to "初めて開いた日を消す"),
            DebugReset.CAMPAIGN_SIDES to ("Erase A/B test groups" to "A/Bテストの振り分けを消す"),
            DebugReset.OFFERS to ("Erase offer timers" to "オファーの残り期間を消す"),
            DebugReset.ENTITLEMENT_CACHE to ("Erase the saved purchase check" to "保存した購入の確認を消す"),
            DebugReset.CAMPAIGN_SET to ("Erase settings from the server" to "サーバーから読んだ設定を消す"),
        )
    }
}
