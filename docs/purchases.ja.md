# 購入

購入・復元と「この人はPremiumか」の答えを1か所で持つ。アプリはストアの結果の読み替えも、自分のPremiumのフラグも持たない。

[English](purchases.md)

## できること

- **購入の約束は1つ。** `StorePurchasing`は`offering(id)`・`purchase(pkg, option)`・`restore()`・`currentTransactions()`・`transactionUpdates()`・`storeEntitlement()`を持つ。`purchases-play`（`PlayBillingPurchasing`・既定）はGoogle Play Billingを直に使い、`purchases-revenuecat`（`RevenueCatPurchasing`）はRevenueCatで買う。アプリはどちらか1つを選ぶ
- **売る物は組から読む。** `PurchaseCatalog`はマニフェストの`paywall`の部分。名前の付いたOfferingごとに、packageの`id`・`plan`・App Storeの商品・Playの商品と基本プランを持つ。RevenueCatのOfferingとpackageも同じ名前を使う
- **Playのオファー。** 購読は`PurchaseOption.PlayOffer(tag)`のタグのオファーで買う。無ければ基本プランに付いたタグの無いオファーのうち一番安い物、それも無ければ基本プランで買う。購入にはinstall_idを`obfuscatedAccountId`として付け、すぐに承認する
- **RevenueCatは指定のOfferingだけを読む。** 無ければ`ProductNotFound`にし、今のOfferingに落とさない
- **Premiumの答えは1つ。** `EntitlementResolver`は`Entitlement`（`isPremium`・`state`・`productId`・`plan`・`expiresAt`・`willRenew`・`source`（`STORE`・`GRANT`・`OVERRIDE`・`LOCAL`）・`grant`・`checkedAt`）を返す。サーバーの答えを正とし、15分のあいだ手元に保存する。サーバーに届かない時は保存した答えをその期限まで使い、ストアだけの答えがPremiumならPremiumにする（`LOCAL`）
- **自分のサーバーを使う。** `EntitlementServer`に要るのは`read()`と`send()`だけ。ほかの所でも権利を読むなら`latest`と`changes`を渡すと、読み直さずにその答えを使う
- **購入はサーバーに送る。** 購入と復元をサーバーに送り、その答えで保存した答えを書き換える。Playの購入は`POST /v1/entitlements/google/purchases`に20件ずつ送る。送れなかった購入は50件まで溜め、次の起動・前面に戻った時・読み直しで再送する
- **ストアなしで試す。** `purchases-testing`に`FakePurchasing`と`FakeEntitlementServer`がある

## はじめ方

```kotlin
val purchases = stack.purchases(
    purchasing = Purchasing.playBilling(context) { foreground.activity },
    store = FileEntitlementStore(filesDir),
    catalog = { PurchaseCatalog.of(paywallJson) ?: PurchaseCatalog.EMPTY },
)
purchases.entitlements.start(appScope)

lifecycle.onForeground { appScope.launch { purchases.entitlements.foreground() } }

val offering = purchases.purchasing.offering(OfferingID.DEFAULT).getOrNull()
val outcome = purchases.entitlements.purchase(offering!!.packages.first())

purchases.entitlements.updates.collect { entitlement -> showPremium(entitlement.isPremium) }
```

## API

| 型 | すること |
|---|---|
| `StorePurchasing` | ストアの約束。`purchase`は`PurchaseOutcome`（`Purchased(transaction)`・`Cancelled`・`Pending`・`Failed(failure)`）を返す |
| `Purchasing` | `PurchasingContext`（install_id・時計・売る物）から実装を作る。`Purchasing.playBilling(context, activity)`・`Purchasing.revenueCat(context, apiKey, activity)`・`Purchasing.fake(fake)` |
| `PurchaseOffering`・`PurchasePackage`・`PurchaseIntroOffer`・`PurchaseCommitment` | ストアが売る物。packageは`id`・`productId`・`plan`・`price`・`priceAmountMicros`・`currencyCode`・`period`・`introOffer`・`introEligible`・`commitment`・`basePlan`を持つ |
| `PurchaseFailure` | `StoreUnavailable`・`ProductNotFound`・`NotAllowed`・`Network`・`Verification`・`AlreadyOwned`・`Store(code)` |
| `RestoreOutcome` | `Restored(transactions)`・`NothingToRestore`・`Failed(failure)` |
| `StoreTransaction`・`StoreEntitlement` | ストアの購入（Playでは`originalId`と`signed`が購入のトークン）と、ストアだけで決めたPremiumの答え |
| `PurchaseCatalog` | 組のOffering。`of(json)`・`plan(productId, basePlan)` |
| `EntitlementResolver` | `current`・`updates`・`ready(timeout)`・`start(scope)`・`foreground()`・`refresh(force)`・`record(transactions)`・`purchase(pkg, option)`・`restore()`・`forget()` |
| `EntitlementRules` | 1つの答えの決め方。ほかのOSと同じ判定の表を通る |
| `EntitlementOverriding` | 何よりも先に使うテスト用の上書き（`PREMIUM`・`FREE`・`EXPIRED`）を渡す |
| `EntitlementStore` | サーバーの答え・送れなかった購入・前に送った物を保存する。`FileEntitlementStore`・`MemoryEntitlementStore` |
| `AppGrowStackEntitlementServer`・`stack.purchases(...)`（`purchases-appgrowstack`） | スタックのinstall_idと時計で、`stack.me`の権利（`GET /v1/people/me`）を読み、購入を送る |
| `Entitlement.facts()` | キャンペーンの条件に使う`entitlement.active`・`entitlement.state`・`entitlement.plan`・`entitlement.source` |
