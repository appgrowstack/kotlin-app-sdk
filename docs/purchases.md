# Purchases

Buy, restore and answer "is this person Premium" in one place. The app does not map store results or keep its own Premium flag.

[Japanese](purchases.ja.md)

## Features

- **One contract for buying.** `StorePurchasing` offers `offering(id)`, `purchase(pkg, option)`, `restore()`, `currentTransactions()`, `transactionUpdates()` and `storeEntitlement()`. `purchases-play` (`PlayBillingPurchasing`, the default) uses Google Play Billing directly; `purchases-revenuecat` (`RevenueCatPurchasing`) buys through RevenueCat. An app picks one
- **The catalog comes from the set.** `PurchaseCatalog` is the `paywall` part of the manifest: named Offerings, each package with its `id`, `plan`, App Store product and Play product with base plan. RevenueCat Offerings and packages use the same names
- **Play offers.** A subscription is bought with the offer tagged by `PurchaseOption.PlayOffer(tag)`; without one, the base plan's cheapest untagged offer, else the base plan itself. Purchases carry the install id as `obfuscatedAccountId` and are acknowledged right away. A second purchase during a purchase opens no screen and gives `Cancelled`
- **RevenueCat reads only the asked Offering.** A missing Offering is `ProductNotFound`; it never falls back to the current Offering
- **One answer for Premium.** `EntitlementResolver` answers `Entitlement` with `isPremium`, `state`, `productId`, `plan`, `expiresAt`, `willRenew`, `source` (`STORE`, `GRANT`, `OVERRIDE`, `LOCAL`), `grant` and `checkedAt`. The server's answer is the truth and is kept for 15 minutes; when the server cannot be reached the kept answer is used until it expires, and the store's own answer still makes the person Premium (`LOCAL`). When the store says Premium, that is the first answer, and the server's answer corrects it. After a refund the server is asked first
- **Your own server.** An `EntitlementServer` needs only `read()` and `send()`. `send()` returns `EntitlementSending`: the answer, the purchases that did not arrive (`unsent`), the ones the server put off with the reason (`postponed`) and the refused ones (`rejected`). When people sign in to your app, give `person` too (`null` when nobody is signed in); `send()` gets the person the purchases belong to, in `asked` what a person bought or restored in the app, and in `refreshing` all others. Move a purchase to that person only for `asked`. Answer for the others, and give them to that person only when they have no person yet. Give `mergedPeople(from)` when your server merges people: it returns those of the given ids that are now the current person. Return `false` from `readsPurchases` while `read()` does not see the purchases of the device. Give `latest` and `changes` when something else also reads the entitlement, and the resolver uses that answer without asking again
- **Purchases reach the server.** A purchase or restore is sent to the server and its answer replaces the kept one. Play purchases go to `POST /v1/entitlements/google/purchases` 20 at a time. Unsent purchases wait and are sent again on the next launch, return to the foreground or refresh. The server answers for each one. A refused one is given to `onRejected` with its reason and is not sent again until the person restores. It is also sent once more after the version of the app or the SDK changes, for the person who bought it, unless the reason is `purchase_gone` or `test_store`. This does not change when another person signs in, and the same purchase is reported once. One that the server put off, for example because the payment is not finished, stays and is sent once each time the app opens. When one request fails, its purchases stay and the others are still sent. Without a connection, all of them stay
- **Restoring asks the server.** Every purchase of the Google Account is sent, products that left the catalog too. The result is `Restored` when the answer is Premium and `Failed(Network)` when something could not be sent or the server could not reach Google Play. A purchase that the server put off for another reason does not make it fail
- **Passes end.** Write `pass_length` (`{ "unit": "day", "count": 30 }`) on each pass in the `paywall` of the manifest. A pass ends that long after its purchase time, and one bought before another ends starts when that one ends. Without a length it is not Premium. `PlayBillingPurchasing` consumes an ended pass before it is bought again, but only when an answer of the server that saw this pass also says that the person is not Premium. A pass that still runs cannot be bought again until it ends
- **A year paid by month.** A base plan with installments has `commitment`: the price of one payment, the number of payments and the total. A `12mo_commitment` package without installments is not sold
- **Passes are checked in a debug build.** `Purchasing.playBilling` stops the app when the catalog sells a pass without a length, and `Purchasing.revenueCat` when it sells any pass on Android, because RevenueCat does not say when a pass ends. The message names the products. A release build is not stopped
- **One subscription at a time.** Before a subscription is bought, `PlayBillingPurchasing` reads the subscriptions of this Google account, paused ones and ones on account hold too. When one is a product of the catalog, or one of `retiredSubscriptions`, the purchase replaces it. When they cannot be read, nothing is bought. A longer plan is paid at once and the unused days are added to it (`CHARGE_FULL_PRICE`); a plan of the same length or shorter is paid from the next renewal (`WITHOUT_PRORATION`). A paused subscription, one on account hold and a prepaid plan are paid at once. The same plan bought again before it ends is not a replacement, and Google Play charges nothing until the next renewal. Play does not say which base plan is owned, so the SDK keeps it on the device at the purchase. When it is not known, the new plan is never paid at once
- **What is not replaced.** Play shows only the subscriptions of the Google account in use, so one of another account goes on, and so does a product that is neither in the catalog nor in `retiredSubscriptions`. When you stop selling a subscription, pass its product: `Purchasing.playBilling(context, activity, retiredSubscriptions = setOf("old_product"))`. A lifetime product or a pass does not end a subscription. Play refuses a change from a plan with installments to one without them inside one product, so put the installments in a product of their own
- **A failed payment is told.** When the app comes to the front, `PlayBillingPurchasing` lets Google Play show its own message about a failed payment or a price increase that needs consent, at most once a day. The app adds no code. When the person fixes the payment, the purchase is sent to the server again. The message is not shown during a purchase and never changes its result
- **The end while the app is open.** After `start(scope)`, the resolver reads the store and the server again when the answer ends, and at the end of a grace. The person stays Premium until the new answer is there. When the renewal of a subscription is not there yet, `foreground()`, `refresh()` and a transaction keep Premium too, until it reads a second time 30 seconds after the end and decides. When the subscription ended there and may still renew, it reads once more 15 minutes later. A refund, another person and the first answer after launch do not wait. When the answer stays past its end, it reads once every 15 minutes. Cancel the `Job` of `start(scope)` to cancel the check
- **Grace.** Google Play keeps the purchase during its own grace, and the end from the server (`grace_until`) is used too. `grace` keeps a subscription Premium for that long after `grace_until`, or after `expiresAt` when there is none, when nothing newer can be read (`GRACE`). It is 3 days unless you pass it, so a person without a connection on the day of the renewal stays Premium. An answer that the subscription ended is believed at once. Google Play does not tell the device about a refund, so a refund during `grace` without a connection ends with the next answer of the server. A subscription that will not renew and a pass have no grace
- **What only the app knows.** `app` adds an entitlement from the app's own server, such as one shared by a family. It is read only when neither the server nor the store says Premium, and is kept for 15 minutes. `Unavailable` keeps the last answer until its end. The result has `source` `GRANT` and `grant.kind` `APP`
- **When the person changes.** The purchases belong to the Google Account, so the store has no sign-in, and nothing is checked before a purchase or a restore. When the person of the stack changes (`stack.adopt(...)` or `stack.forgetPerson()`), the resolver drops the answers kept for the person before, sends the purchases of this Google Account again and reads the new person's entitlement. The person of the stack goes with the request as `AppGrowStack-Person` (the adopted id, or `none` after `forgetPerson()`). A purchase that already has a person moves to another person only when that person restores or buys in the app. Opening the app, coming back to it and signing in never move it, so two people who share one Google Account keep what they have. The person who signs in is Premium on this device, because the server answers for the purchases that were sent. Your own server and the other devices of that person see Premium only after the restore. The same holds after an app without a sign-in was installed again. A restore while nobody is signed in is not a restore of the person who signs in later. A started resolver does this by itself; call `foreground()` when the next screen must wait. Switch the app's session first. With a resolver of your own, call `personChanged()`. A purchase that could not be sent for a person waits until that person is back and is not sent for anyone else. It moves to another person only when the server says that the person was merged into them: `mergedFrom` of the identity given to `adopt(...)` names the person, and for the others that still wait the resolver asks `POST /v1/people/me/merges` at launch and after an identity. The server knows a merge for 30 days
- **At launch.** When people sign in to your app, call `stack.forgetPerson()` at launch when nobody is signed in. While the request carries a person or `none`, a read may not see the purchases of the device. So when the answer is 15 minutes old, the resolver sends the purchases again instead of only reading. These carry `AppGrowStack-Purchase-Refresh: 1`: the server answers for them and leaves them with the person who has them. A purchase that has no person yet goes to the current person. Every send carries the header, also the first one after an installation or a sign-in, a renewal and a purchase that arrives by itself. Only what a person bought or restored in the app goes in a request without it. When that could not be sent, it is still sent without it later, also after the app was started again
- **A purchase made while signed out.** It is remembered and sent for the next person who signs in, when it still belongs to this Google Account. One that Google Play returns now is sent. A subscription that it no longer returns is not sent, and is forgotten once the server has said when it ends and that time has passed. A pass that is used up is no longer returned after it is consumed, which happens only after its end, so an ended pass is sent. The account changed when Google Play does not return a pass that still runs, a lifetime purchase, or a subscription that the server says still runs. Then a pass that still runs is forgotten at once, and the ended passes stay on the device without being sent, neither for the next person nor while signed out. They are sent again when Google Play returns one of the missing purchases. While Google Play returns another remembered purchase, the account counts as the same and the ended passes are sent. In return, a pass that was refunded before its end may be missing from the purchases of the person who bought it, and after a refund or a change of the subscription an ended pass may stay unsent. An ended pass gives no Premium itself, but a pass bought on top of it can then end earlier. A subscription whose end is not known says nothing about the account
- **Tests without a store.** `purchases-testing` has `FakePurchasing`, `FakeEntitlementServer`, `FakeAppEntitlement` and `StorePurchasingConformance`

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

A grace and an entitlement of the app:

```kotlin
val purchases = stack.purchases(
    purchasing = Purchasing.playBilling(context) { foreground.activity },
    store = FileEntitlementStore(filesDir),
    catalog = { PurchaseCatalog.of(paywallJson) ?: PurchaseCatalog.EMPTY },
    app = {
        runCatching { api.family() }.fold(
            onSuccess = { if (it.isPremium) AppEntitlement.Granted("family", it.until) else AppEntitlement.None },
            onFailure = { AppEntitlement.Unavailable },
        )
    },
    grace = Duration.ofDays(7),
)
```

Check a `StorePurchasing` of your own with the same rules as the SDK's. Report what it opens, charges, acknowledges and replaces to `script.record`. The result is the names of the rules that were broken:

```kotlin
val conformance = StorePurchasingConformance(PurchaseStore.PLAY_STORE) { script -> MyPurchasing(script) }
assertEquals(emptyList(), conformance.violations())
```

## API

| Type | What it does |
|---|---|
| `StorePurchasing` | The store contract. `purchase` returns `PurchaseOutcome`: `Purchased(transaction)`, `Cancelled`, `Pending` or `Failed(failure)` |
| `Purchasing` | Makes the implementation from a `PurchasingContext` (install id, clock, catalog). `Purchasing.playBilling(context, activity, retiredSubscriptions)`, `Purchasing.revenueCat(context, apiKey, activity)` and `Purchasing.fake(fake)` |
| `PurchaseOffering`, `PurchasePackage`, `PurchaseIntroOffer`, `PurchaseCommitment` | What the store sells. A package has `id`, `productId`, `plan`, `price`, `priceAmountMicros`, `currencyCode`, `period`, `introOffer`, `introEligible`, `commitment` and `basePlan` |
| `PurchaseFailure` | `StoreUnavailable`, `ProductNotFound`, `NotAllowed`, `Network`, `Verification`, `AlreadyOwned` or `Store(code)` |
| `RestoreOutcome` | `Restored(transactions)`, `NothingToRestore` or `Failed(failure)` |
| `StoreTransaction`, `StoreEntitlement` | A store purchase (`originalId` and `signed` are the Play purchase token) and the store's own Premium answer |
| `PurchaseCatalog` | The Offerings of the set. `of(json)`, `plan(productId, basePlan)` (`null` when the product has several plans and the base plan is not known), `passLength(productId)`, `end(productId, basePlan, purchasedAt, expiresAt)` |
| `EntitlementResolver` | `current`, `updates`, `ready(timeout)`, `start(scope)`, `foreground()`, `refresh(force)`, `record(transactions)`, `purchase(pkg, option)`, `restore()`, `personChanged()` and `forget()` |
| `EntitlementRules` | The decision for one answer, shared with the other platforms |
| `EntitlementOverriding` | Gives a test override (`PREMIUM`, `FREE`, `EXPIRED`) that wins over everything |
| `EntitlementStore`, `EntitlementRecord` | Keeps one `record`, which must be saved in one write: the server answer, the last store answer, the app's entitlement, unsent purchases, what was last sent and whose purchases they are (`ownership`). `FileEntitlementStore`, `MemoryEntitlementStore` |
| `AppGrowStackEntitlementServer`, `stack.purchases(...)` (`purchases-appgrowstack`) | Reads the entitlement of `stack.me` (`GET /v1/people/me`) and sends purchases with the stack's install id and clock |
| `AppEntitlementReading`, `AppEntitlement` | What the app's own server knows: `Granted(reason, until)`, `None` or `Unavailable` |
| `StorePurchasingConformance`, `StoreScript` (`purchases-testing`) | The rules every `StorePurchasing` follows |
| `Entitlement.facts()` | `entitlement.active`, `entitlement.state`, `entitlement.plan` and `entitlement.source` for campaign rules |
