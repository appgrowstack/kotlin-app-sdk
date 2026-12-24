# Purchases

Buy, restore and answer "is this person Premium" in one place. The app does not map store results or keep its own Premium flag.

[Japanese](purchases.ja.md)

## Features

- **One contract for buying.** `StorePurchasing` offers `offering(id)`, `purchase(pkg, option)`, `restore()`, `currentTransactions()`, `transactionUpdates()` and `storeEntitlement()`. `purchases-play` (`PlayBillingPurchasing`, the default) uses Google Play Billing directly; `purchases-revenuecat` (`RevenueCatPurchasing`) buys through RevenueCat. An app picks one
- **The catalog comes from the set.** `PurchaseCatalog` is the `paywall` part of the manifest: named Offerings, each package with its `id`, `plan`, App Store product and Play product with base plan. RevenueCat Offerings and packages use the same names
- **Play offers.** A subscription is bought with the offer tagged by `PurchaseOption.PlayOffer(tag)`; without one, the base plan's cheapest untagged offer, else the base plan itself. Purchases carry the install id as `obfuscatedAccountId` and are acknowledged right away
- **RevenueCat reads only the asked Offering.** A missing Offering is `ProductNotFound`; it never falls back to the current Offering
- **One answer for Premium.** `EntitlementResolver` answers `Entitlement` with `isPremium`, `state`, `productId`, `plan`, `expiresAt`, `willRenew`, `source` (`STORE`, `GRANT`, `OVERRIDE`, `LOCAL`), `grant` and `checkedAt`. The server's answer is the truth and is kept for 15 minutes; when the server cannot be reached the kept answer is used until it expires, and the store's own answer still makes the person Premium (`LOCAL`)
- **Your own server.** An `EntitlementServer` needs only `read()` and `send()`. Give `latest` and `changes` when something else also reads the entitlement, and the resolver uses that answer without asking again
- **Purchases reach the server.** A purchase or restore is sent to the server and its answer replaces the kept one. Play purchases go to `POST /v1/entitlements/google/purchases` 20 at a time. Unsent purchases wait (up to 50) and are sent again on the next launch, return to the foreground or refresh
- **Tests without a store.** `purchases-testing` has `FakePurchasing` and `FakeEntitlementServer`

## Quick Start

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

| Type | What it does |
|---|---|
| `StorePurchasing` | The store contract. `purchase` returns `PurchaseOutcome`: `Purchased(transaction)`, `Cancelled`, `Pending` or `Failed(failure)` |
| `Purchasing` | Makes the implementation from a `PurchasingContext` (install id, clock, catalog). `Purchasing.playBilling(context, activity)`, `Purchasing.revenueCat(context, apiKey, activity)` and `Purchasing.fake(fake)` |
| `PurchaseOffering`, `PurchasePackage`, `PurchaseIntroOffer`, `PurchaseCommitment` | What the store sells. A package has `id`, `productId`, `plan`, `price`, `priceAmountMicros`, `currencyCode`, `period`, `introOffer`, `introEligible`, `commitment` and `basePlan` |
| `PurchaseFailure` | `StoreUnavailable`, `ProductNotFound`, `NotAllowed`, `Network`, `Verification`, `AlreadyOwned` or `Store(code)` |
| `RestoreOutcome` | `Restored(transactions)`, `NothingToRestore` or `Failed(failure)` |
| `StoreTransaction`, `StoreEntitlement` | A store purchase (`originalId` and `signed` are the Play purchase token) and the store's own Premium answer |
| `PurchaseCatalog` | The Offerings of the set. `of(json)`, `plan(productId, basePlan)` |
| `EntitlementResolver` | `current`, `updates`, `ready(timeout)`, `start(scope)`, `foreground()`, `refresh(force)`, `record(transactions)`, `purchase(pkg, option)`, `restore()` and `forget()` |
| `EntitlementRules` | The decision for one answer, shared with the other platforms |
| `EntitlementOverriding` | Gives a test override (`PREMIUM`, `FREE`, `EXPIRED`) that wins over everything |
| `EntitlementStore` | Keeps the server answer, unsent purchases and what was last sent. `FileEntitlementStore`, `MemoryEntitlementStore` |
| `AppGrowStackEntitlementServer`, `stack.purchases(...)` (`purchases-appgrowstack`) | Reads the entitlement of `stack.me` (`GET /v1/people/me`) and sends purchases with the stack's install id and clock |
| `Entitlement.facts()` | `entitlement.active`, `entitlement.state`, `entitlement.plan` and `entitlement.source` for campaign rules |
