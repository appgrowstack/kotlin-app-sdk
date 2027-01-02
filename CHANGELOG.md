# Changelog

All notable changes to the SDK are listed here. Swift and Kotlin share one version.

## [Unreleased]

## [0.42.0] - 2027-01-02

### Before you update

- The debug menu leaves out the items of what the app did not connect. Swift: an app that uses `debug.entitlementOverriding` passes its purchases to `connect(purchases:)`, or the subscription items are gone. Kotlin: `debugMenu` needs `entitlements` for them.
- Swift: a `DebugConnection` of your own has `features` (a set of the new `DebugFeature`) in place of `hasSessions` and `asksForRefunds`, and `DebugItems.all` takes `features` and the scenarios themselves.
- Kotlin: a `DebugHost` of your own needs `hasPurchases`; `DebugFeature` is new, and `DebugItems.all` and `visible` take `features` and the scenarios themselves.

### Added

- `builds` on `DebugScenario` (`DebugScenario.Builds`): with `.developmentAndTest` (Kotlin `DebugScenarioBuilds.DEVELOPMENT_AND_TEST`) the scenario is also in the debug menu of a TestFlight or Google Play test build, for a person with a mark. Without it a scenario stays in development builds. A store build never shows or runs one.

### Changed

- The debug menu shows the items for purchases, experiments, campaigns and offers only when the app connected them.

### Fixed

- Swift: an app updated from TestFlight to the App Store could still read the saved test environment and count as TestFlight until the next `AppEnvironment.refresh()`. A build without `embedded.mobileprovision` whose receipt is named `receipt` is now always `app_store`.
- A person who loses the mark stops using the saved overrides as soon as the SDK reads the groups again. Before, it took opening the debug menu or a new launch.
- Swift: `isolate()` in a scenario does nothing outside development builds, as in Kotlin.

## [0.41.0] - 2026-12-30

### Added

- The minimal paywall shows the name of each plan, its price and period, what is paid today, and both prices of an intro offer. For plans that renew it also says that they renew automatically and where to cancel. It scrolls when it does not fit the screen, on Android too.
- `fallbackLegal` on `Paywall`: the links to your terms and privacy policy for the minimal paywall when the campaign set has none or was never read. Set it at launch. Without it nothing changes.
- `displayName` on `PurchasePackage`: the name of the product in the App Store or Google Play. `RevenueCatPurchasing` does not give it.
- Kotlin: `MinimalPaywallModel` has `packages`, `PurchasePackage` has `prepaid`, and `PurchaseIntroOffer` has `next`, the discount after the free days.

### Changed

- Kotlin: `MinimalPaywallHost` uses the language of the device (Japanese or English) when you pass no `text`. It was always English before.

### Fixed

- Swift: `StoreKitPurchasing` no longer keeps a no in `introEligible` until the app is closed. A no is asked again each time the offering is read, for 1 second at most, and reads at the same time share one question. Before, one no from the App Store hid the intro offer until the next launch.
- Swift: `introEligible` is asked again after a purchase, a restore or a new transaction. Before, it stayed `true` after the person used the intro offer.

## [0.40.0] - 2026-12-28

### Before you update

- `recommend` returns `skipped` when the screen of a `gate: none` campaign could not be shown. It was `closed` before, as if the person had closed it. If your app shows something of its own for `skipped`, it now does so here too.
- The minimal paywall that `open` shows always has a close button, because the person asked for it. Before, it had none for a `gate: purchase` campaign and for a placement whose `fallback_gate` is `purchase`, unless the placement was in `closableMinimalPlacements`. `recommend` and `register` are as before.
- Kotlin: a second `open` while a paywall is being shown answers `Unavailable`, and `recommend` and `register` answer `Skipped` without calling the feature, as in Swift. Before, a second paywall could open on top.
- Kotlin: keep `MinimalPaywallHost(paywall, appName)` in your content. Without it, `open` returns `Unavailable`, and `recommend` and `register` answer `Closed` without calling the feature, 1 second after the minimal paywall was needed. They waited forever before.
- `purchase` returns as soon as the store's purchase makes the person Premium. It waited for the server before. If your app asks its own server right after a purchase, call `refresh()` first: it waits until the purchase was sent. `updates` can come twice for one purchase, first with `source` `local` and then with `store`.
- Kotlin: a `StorePurchasing` of your own throws a `PurchaseFailure` from `storeEntitlement()` when the store could not be read. `null` means that there is no purchase, and ends Premium. `RevenueCatPurchasing` throws too.
- `PurchasePlan` has the new case `consumable`. Add it where your app switches over every plan. `RemoteScreenProduct(package:)` (Swift) and `RemoteScreenProduct.of` (Kotlin) return `nil`/`null` for it.
- Swift: a `StorePurchasing` of your own gets `finish(_:)` for a consumable only after the server accepted it. Return the consumables that are not finished from the new `unfinishedTransactions()`; without it the list is empty. If your `StorePurchasing` wraps another one, pass `unfinishedTransactions()` to that one.
- Swift: `DebugItem.Kind` has the new case `sandboxRefund`, `DebugItems.all` has the new parameter `refunds`, and a `DebugConnection` of your own needs `asksForRefunds` and `sandboxPurchaseToRefund()`.
- `forget()` of `EntitlementResolver` also returns `current` and `updates` to not Premium. Call `foreground()` after it for the next answer.

### Added

- iOS: "Ask for a sandbox refund" in the debug menu. It opens Apple's refund sheet for the latest sandbox purchase that is not refunded yet. It is there in development builds, and in TestFlight for a person with a mark.
- Consumables: a product with the plan `consumable` in the manifest can be bought again and again, for example a seat. It never makes a person Premium. The purchase is finished (App Store) or consumed (Google Play) only after the server accepted it, and one that could not be sent is sent again later. See `docs/purchases.md`.
- Swift: `StorePurchasing` has `unfinishedTransactions()`, and `FakePurchasing` has `unfinished`.
- Kotlin: `StorePurchasing` has `finish(transaction)`, and `FakePurchasing` has `finished`.
- `prepare(placement)` on `Paywall`: makes the screen that `open` would show before the person taps, also for a person whom the campaign's conditions leave out.
- Kotlin: `FakePurchasing` has `readFailure`, for a store that cannot be read.
- Test helpers: `FakePaywallPresenter` has `refusesMinimal` and `beforeOpening`, and `replaceStep` follows `refusesOpen`.

### Fixed

- A person whose entitlement comes from your app or your server, without a purchase in the store, is Premium from the first moment after launch while the kept answer has not ended. Before, they looked free until the server answered, and could see a paywall.
- When another person signs in or the person signs out, they no longer see the Premium of the person before while the server is asked. A purchase in the store of the device still makes them Premium at once.
- `signInExisting` sends the current session, so your server can join the anonymous person to the account. `findExisting` does not send it, because the person can still cancel. A switch with `findExisting` does not join them.
- Android: a person who bought stays Premium when Google Play cannot be read, also after the app was started again. A read that finds no purchase and a later answer from the server that it ended still end Premium. Before, one failed read ended Premium in an app whose server does not know the purchase.
- A purchase makes the person Premium before it is sent to the server. On a slow connection the paywall kept its progress indicator for up to 40 seconds after the payment.
- `open` always shows something. When the picked screen is not ready in time, the minimal paywall opens. When that cannot open either, the answer is `unavailable`. Before, nothing was shown and the answer was `closed`. This happened mostly right after an installation, when the screen was made for the first time.
- A screen has 3 seconds to get ready, not 1.5. On Android a paywall also waits 3 seconds after its sheet opened, not 0.3.
- A person who becomes Premium while the paywall is being made gets `entitled`. The minimal paywall is not shown to them. On the placements in `forEntitled`, a paywall shown to a person who was already Premium stays open when their entitlement is read again.
- iOS: `paywall_gate_resolved` is also sent for the minimal paywall that `open` shows last, as in Kotlin.

## [0.39.0] - 2026-12-27

### Before you update

- A purchase that belongs to someone else no longer moves to the person who signs in, or to the new installation of an app without a sign-in. This device is still Premium, but your own server and the other devices of that person see Premium only after a restore. If your server decides what a person may use, keep the restore button within reach. A merge of two people still moves their purchases. A restore that 0.38 or older could not send yet does not count as a restore after the update.
- An `EntitlementServer` of your own: `send` has new parameters. The first one is now only what a person bought or restored in the app, and `refreshing` (was `taken`) is everything else. Move a purchase to another person only for the first one.
- Swift: `reason` on `StoreTransaction` and `StoreTransactionReason` are gone. A renewal never moves a purchase now, so nothing reads them. Remove the argument in your own `StorePurchasing`.

### Fixed

- iOS: the close button of a remote screen no longer sits under the window controls of iPadOS 26. An iPhone app in a window on iPad could not close its paywall.
- A purchase no longer moves to another person when the app opens, comes back to the foreground, is installed on a second device or gets a renewal. It moves only when a person restores or buys in the app. Before, when two people used one Apple Account or Google Account, the one who opened the app last could take the purchase. A restore that could not be sent is still a restore after the app was started again.
- `paywall_shown` of a remote paywall sends `nth` as the band of the common catalog (`1_1`, `11_plus`). It was a number, so a strict event endpoint refused the event and the paywall was never counted.
- An app without sign-in keeps a person Premium on a second device when the product was bought there before and has left the catalog.
- iOS: a restore through `RevenueCatPurchasing` also sends the products that left the catalog.
- Kotlin: a purchase or a restore is still sent when its screen closes while an earlier request is running.

## [0.38.0] - 2026-12-26

### Before you update

- Swift: `ScreenSurface`, `ScreenSurfaceState` and `ScreenSurfaceStreamReader` moved from `CampaignCore` to the new `SurfaceCore`. Add `import SurfaceCore` where your app names them. An app that only presents remote screens changes nothing.

### Added

- Swift: Talk (`TalkCore`, `TalkAppGrowStack`). It sends what a person wrote in their own words and gives the answer as typed cards that your app draws, one at a time: words to say, steps, choices, a plan with a date, the next question, and where to get help. `stack.talk(userToken:)` connects it. See `docs/talk.md`.
- Swift: `person()` and `userToken()` on `SessionAuthenticator`. The user token your server attaches to a session is kept and renewed before it ends. A refresh that carries no person keeps the last one.
- Swift: `deleteAccount` succeeds when the server says the account is already deleted, so a retry after a lost answer clears the device.

## [0.37.1] - 2026-12-26

### Fixed

- iOS: a remote screen and a paywall end when the app removes the screen under them, for example with `dismiss(animated:)` on that screen or with another `rootViewController`. `present` returns `closed`. It never returned before, and no other screen could open until the app was started again. During a purchase or a restore, the call waits for its result first, so a purchase is still `purchased`. A removed screen is not a decline: `paywall_declined`, `campaign_dismissed`, `screen_closed` and `paywall_closed` are not sent for it, and no follow-up offer, no other step and not the paywall itself opens on the app's next screen. A screen or a purchase sheet on top, and an app in the background, do not end it.

## [0.37.0] - 2026-12-26

### Added

- Swift: `latestTransaction(productID:)` on `StorePurchasing`: the last transaction of a product, also when it was refunded. `StoreKitPurchasing` answers it. Your own `StorePurchasing` keeps working without it. If it wraps another `StorePurchasing`, pass `latestTransaction(productID:)` and `accountID()` to that one. Without this, a refund during `grace` is not seen.

### Fixed

- iOS: a refund during `grace` ends Premium at once, also without a connection, with `state` `revoked`. Premium stayed until the server answered or `grace` ended before. A purchase that only disappears from the store keeps `grace`, because a late renewal looks the same. So does a purchase of a product that the person had twice, for example an own one and one from the family. After a refund the SDK reads again 30 seconds later and then every 15 minutes while `grace` would last, so a renewal that arrives late is found. Google Play does not tell the device about a refund, so on Android it still ends with the answer of the server.
- Swift: the debug menu passes the account of the store (`accountID()`) and the last transaction to the SDK. In a build with the debug menu, the SDK did not know the account before.

## [0.36.1] - 2026-12-26

### Fixed

- Android: a card with an AI surface stays when its `RemoteScreenSlot` leaves the composition and comes back, for example when the person switches tabs. The answers and the way to undo stay too. The card was thrown away before, and the campaign's `min_hours_between` kept it from coming back.

## [0.36.0] - 2026-12-26

### Before you update

- iOS: a card that the person closed now waits for `after_dismiss_days` before it appears again. It did not wait before, so check that number in your campaigns.
- iOS records more `campaign_dismissed`, and both platforms record fewer `campaign_shown` for cards. Do not compare these counts across this version.

### Added

- Swift: `onInlineClosed` on `CampaignScreenPresenting` and `RemoteScreenHost`: which card the person closed, and how. `CampaignRuntime` uses it. Your own `CampaignScreenPresenting` keeps working without it.

### Fixed

- A card that is composed again because its facts changed is counted as shown once. Each new composition counted before, so the card reached the limit of the campaign too early.
- Swift: closing a card is recorded as `campaign_dismissed` and kept as a dismissal, as in Kotlin.
- Swift: `RemoteScreenSlot` at the end of a scroll view moves smoothly when the card gets shorter. The scroll view jumped in one frame before.

## [0.35.1] - 2026-12-26

### Fixed

- A subscription, a pass or a grant that ends while the app stays open now ends at that time. A started `EntitlementResolver` reads the store and the server again at the end of the answer, and at the end of a grace. It stayed Premium until the app came back to the foreground before. When a renewal is late, Premium stays until a second read, 30 seconds after the end, also after `foreground()`, `refresh()` or a transaction. With `grace` `0` it stays for these 30 seconds too. A subscription that ended there and may still renew is read once more 15 minutes later. An answer that stays past its end is read once every 15 minutes, and `stop()` (the `Job` of `start(scope)` in Kotlin) cancels the check. Kotlin: a test that calls `start(scope)` with a clock that never moves must use `backgroundScope` and `runCurrent()`, because `advanceUntilIdle()` waits for the end without stopping.

## [0.35.0] - 2026-12-25

### Before you update

- **Your app sells a pass (a purchase that ends after some days) through RevenueCat: do not only raise the version.** People who buy or own a pass lose Premium with `Purchasing.revenueCat`, even when the manifest has the lengths. In the same update, move to `Purchasing.storeKit` or `Purchasing.playBilling` and write `pass_length` on each pass in the `paywall` of the manifest. A debug build stops at launch and names the passes until this is done.
- **People sign in to your app: call `stack.forgetPerson()` at launch when nobody is signed in**, after you have read the session. A device that signed out with 0.34 or older kept nothing about it, so the SDK takes it for one that nobody ever signed in to, and it still reads the entitlement of the person before.
- People sign in to your app: pass `mergedFrom` of the session's person to `AppGrowStackIdentity`. Without it, the SDK asks the server whether the people whose purchases still wait were merged.
- iOS: publish your sets with `script_sha256` for each screen before you release this version. A screen without it is not read, so its paywall or page does not appear.
- Android: you stopped selling a subscription that some people still have: pass its product to `Purchasing.playBilling(…, retiredSubscriptions = setOf("old_product"))`. Otherwise a person who buys another plan pays for two.
- `grace` is 3 days when you do not pass it. Pass `0` (`Duration.ZERO`) to end a subscription at its expiry without a connection.
- Your app has its own `EntitlementStore`: it now has one property, `record`. Save the whole `EntitlementRecord` in one write. `MemoryEntitlementStore` takes a record too.
- Your app has its own `EntitlementServer`: `send` also gets `person`, the person the purchases belong to, and `taken`, the purchases that the server has taken before and that must not move to another person. It returns `EntitlementSending`, which says what did not arrive (`unsent`), what the server put off (`postponed`) and what it refused (`rejected`). Give `readsPurchases` `false` when `read()` does not see the purchases of the device.
- Kotlin: your app has its own `StorePurchasing`: `serverAnswered` also gets `unchecked`, the purchases that the answer does not cover. `currentTransactions()` throws when the store cannot be read, and `PlayBillingPurchasing` does so. It returned an empty list before.
- Your app runs `StorePurchasingConformance` for Google Play: report `replaced` (`Replaced` in Kotlin) to `script.record` when a purchase replaces a subscription.
- Swift: your app has its own `StorePurchasing`, or buys without `EntitlementResolver`: `finish(_:)` is new. `StoreKitPurchasing` no longer finishes a transaction by itself. The resolver finishes it after it is saved. Without the resolver, call `finish(_:)` after you have given what was bought.

### Added

- `PlayBillingPurchasing` replaces the subscription that the person has when they buy another one of the catalog, so nobody pays for two. A longer plan is paid at once and keeps the unused days; another plan is paid from the next renewal. The same plan bought again, or a plan that is not known, is never paid at once. It bought a second subscription before.
- `PlayBillingPurchasing` lets Google Play tell the person about a failed payment when the app comes to the front. The app adds no code.
- A debug build stops when the catalog sells a pass that can never be Premium.
- `PurchasesStoreKit` reads the monthly plan with a 12-month commitment of an annual product and sells it on iOS 26.4 and later. The annual package has `commitment`, and `offering.package("12mo_commitment")` is the package to buy. On older versions there is no commitment, and buying its package gives `notAllowed`. The page can buy it too: the bridge refused the package before.
- `pass_length` on a pass in the `paywall` of the manifest, read into `PurchaseCatalogPackage.passLength`. A pass ends that long after its purchase time.
- `AppGrowStack-Person` on the reads of the entitlement and on the purchases: the adopted person, or `none` after `forgetPerson()`. It is kept on the device. A signed-out device no longer reads the entitlement of the person before.
- `grace` on `stack.purchases(…)` and `EntitlementResolver`: how long a subscription stays Premium after its end when nothing newer can be read. It is counted from the end of the store's billing grace when the server gives one. It is 3 days by default, the time the RevenueCat SDK keeps an entitlement without a connection. A refund, an ended subscription, a cancelled one and a pass get none.
- `app` on `stack.purchases(…)` and `EntitlementResolver` (`AppEntitlementReading`): an entitlement that only the app's server knows, such as one shared by a family.
- `entitlements.personChanged()`. `stack.purchases(…)` calls it when the person of the stack changes: the answers kept for the person before are dropped, the purchases of this store account are sent again, and the new person's entitlement is read. The next person saw the kept answer for up to 15 minutes, and the purchase stayed with the person before.
- `StorePurchasingConformance` in `PurchasesTesting` and `purchases-testing`: the rules every `StorePurchasing` follows, for the implementations of the SDK and your own. It also checks that updates are passed on, that purchases are finished or acknowledged, that a waiting, ended or refunded purchase gives nothing, that a payment in grace keeps Premium, that a second tap or the same plan is not charged again, that an update is not finished before it is handed over, that Premium ends with the billing grace, and that another plan on Google Play replaces the one before.
- `graceUntil` on the server's answer, and on `StoreTransaction` and `StoreEntitlement` in Swift: the end of the store's billing grace.
- `person` on `EntitlementServer`: who is signed in. Without it, all purchases are treated as made by nobody in particular.
- `basePlan` on the server's answer. When one product has several plans, the answer says which one the person has.
- `retiredSubscriptions` on `Purchasing.playBilling(…)`: subscriptions that are no longer sold but that a new purchase must replace.
- Swift: `reason` on `StoreTransaction`: whether it is a purchase or a renewal. `StoreKitPurchasing` reads it from StoreKit. Give it in your own `StorePurchasing`; without it, a renewal counts as a new purchase.
- Swift: `accountID()` on `StorePurchasing`, the id of the store account in use. `StoreKitPurchasing` gives the `appTransactionID`. It is `nil` in an implementation that does not have it.
- The first answer no longer waits for the server when the store says Premium. The server's answer then corrects it. When the last answer was a refund, the server is asked first.
- `mergedFrom` on `AppGrowStackIdentity` and on the person of the session. When the server says that a person was merged into another one, the purchases that wait for the old id go to the new one. For ids it did not name, the SDK asks `POST /v1/people/me/merges` at launch and after an identity. Your own `EntitlementServer` can give `mergedPeople(from)`.
- `purchase_rejected` in the common catalog, which is now version 20.
- A purchase that the server refuses is recorded with its reason: `purchase_rejected` in Swift, `onRejected` on `stack.purchases(…)` in Kotlin.
- `BundledCampaigns` and `stack.bundledCampaignSource(…)`: `appgrowstack-campaigns.json` as the fallback of `stack.campaignSource(fallback:)`. It checks the signature of the set and puts the screens of the file in the screen store. `AppGrowStack.bundledCampaigns(_:subdirectory:)` and `context.bundledCampaigns(subdirectory)` find the file in a folder.

### Changed

- `PurchaseCommitment` has `packageID` and `priceAmountMicros`, and `StoreEntitlement.strongest` takes the catalog. `EntitlementStore` keeps one `EntitlementRecord`: the answers, the unsent purchases and whose they are. It is saved in one write, so an app that stops in between does not lose a purchase or give it to another person. The unsent purchases and the answer that 0.34 left on the device are read. The limit of 50 unsent purchases is gone, and so are `unsentLimit` and `UNSENT_LIMIT`: a purchase is dropped only when the server refuses it.
- A pass bought while another one runs adds its days to the end, by the same rule as the server. A refunded pass takes its days back.
- Restoring no longer ignores products that left the catalog. They are sent, and the restore succeeds when the server says Premium. When the server, or Google Play behind it, cannot be reached, it fails with `network`. A purchase that the server put off for another reason does not make it fail.
- When one product has several plans and the base plan is not known, `plan` is `nil` instead of the first one.
- A pass whose length is not given is no longer Premium. It was Premium without an end. See "Before you update".
- iOS: a screen of a set without a valid `script_sha256` is not read, as on Android. A campaign that shows it is recorded as `campaign_rejected`.

### Fixed

- Kotlin: `PlayBillingPurchasing` consumes an ended pass before it is bought again. The second purchase failed with `alreadyOwned`. It does this only when an answer that saw the pass also says that the person is not Premium, so a wrong device clock does not remove a pass that still runs.
- iOS: a person whose payment is in the store's billing grace stays Premium until the grace ends.
- iOS: a transaction is saved on the device before it is finished. It could be lost when the app stopped in between.
- One purchase that the server refuses no longer holds back all the others. The server answers for each one: a refused one leaves the queue, and one it could not check yet stays. A failed request keeps its purchases for later.
- A failed request no longer stops the ones after it. Purchases go 20 at a time, and those after a failed 20 were never sent.
- A purchase made while signed out is linked to the person who signs in next. A pass that is used up is linked too, although the store no longer returns it. What the store account in use did not buy is not linked: a subscription that the store no longer returns, and a pass bought with another store account. On Android such a pass is forgotten as soon as Google Play no longer returns it before its end.
- A person who is signed out, or whose id the server does not know for this device, keeps Premium from a product that is no longer sold. The purchases on the device are sent again when the answer is 15 minutes old, with `AppGrowStack-Purchase-Refresh: 1`, so they stay with the person who has them. On iOS a renewal is sent the same way once the server has taken the subscription for this person. In return, a person whose subscription moved to someone else gets it back by restoring, not at the next renewal.
- A purchase that the server refuses is sent once and recorded once. It was sent and recorded each time the app opened. A restore sends it again, and so does the first launch after a new version of the app or the SDK, unless the reason is `purchase_gone` or `test_store`.
- One purchase that the server puts off no longer makes the SDK send everything twice, fail every restore and keep an ended pass. It is sent once each time the app opens.
- A purchase that could not be sent for one person is no longer sent for the next one.
- A renewal, or the same subscription bought again, is sent to the server. It was taken for one already sent.
- A kept answer is read again when the device clock was set back, or when the entitlement ended.
- A second purchase during a purchase opens no second screen and gives `cancelled`.
- Kotlin: a purchase of another product no longer ends the purchase that waits, and a plan change that waits for its payment gives `Pending`.
- An answer with an unknown `source` or kind of grant is read. Swift dropped the whole answer.

## [0.34.0] - 2026-12-25

### Added

- A screen with a `surface` can go on after an answer. The page sends the option that the person tapped (`turn`), the SDK asks the server for the next contents, and hands them to the page with the number of the turn. The page shows its own fixed contents when nothing arrives.
- The page can change a setting of the app (`apply`), such as how many days a week a habit is planned for. Declare what may be changed when you create the host: `applies: [RemoteScreenAppApply(…)]` in Swift, `applies` and `onApply` in Kotlin. Your code answers `done`, `refused` or `failed`, and the page shows that answer. The SDK calls your code once per tap, even when the page asks again, and lets it finish when the card is closed. Each answer is recorded as `screen_action` with `action: "apply"`.
- `report` can name a turn, so the person reports the contents they are looking at.

### Changed

- `RemoteScreenSlot` moves smoothly to a new height when the contents of the card change, instead of jumping. It does not animate when the person has turned motion off.
- A card that the person is answering is not composed again when facts change. It stays for 30 minutes after the last answer. It still goes away when the person changes or closes it.
- Kotlin: a message from the page is handled to the end even when the page is destroyed meanwhile, so its result is always recorded.
- Swift: `RemoteScreenHostEffect.report`, `RemoteScreenHostInput.surface` and `RemoteScreenHostPush.surface` carry an optional turn. Kotlin: `RemoteScreenHostEffect.Report` is a class instead of an object, and `RemoteScreenHostMachine`, `RemoteScreenHost`, `AiSurfaceContent` and `AiSurfaceRequest` have new optional parameters. Only code that uses these types itself needs a change.

## [0.33.0] - 2026-12-25

### Fixed

- A card with a `surface` no longer keeps old numbers when the app passes new facts to `RemoteScreenSlot`. It is composed again with the new values, and the card on screen stays until the new one is ready. Facts that the screen does not read, cards without a `surface`, and cards the person closed are left alone.

### Changed

- Kotlin: `RemoteScreenHost.whileInline` has a new optional parameter, `factChanges`. `RemoteScreenSlot` passes it for you. Only code that calls `whileInline` itself needs to be compiled again.

## [0.32.0] - 2026-12-25

### Added

- Surfaces: a remote screen whose `screen.json` has `surface` can show content that the server composes for one person. The SDK asks `POST /v1/ai/surfaces` once when the screen is made, reads the answer as it streams, and hands each message to the page over the bridge (`surface`). The page shows its own fixed content when nothing arrives. The SDK stops reading after 20 seconds, never asks twice at the same time for the same content, and keeps the 20 newest finished contents on the device for the same person, language and values.
- `runtime.prepareSurface(_:)` (Swift) and `runtime.prepareSurface(placement)` (Kotlin) make the content of a placement ready before the app shows it. They return `true` when it is ready.
- `stack.remoteScreenHost(…, userToken:)` (Swift) takes the token of the signed-in person. In Kotlin, pass `aiSurfaces = stack.aiSurfaces(userToken, context.aiSurfaceStorage())` to `stack.remoteScreenHost(…)`. Call `stack.adopt(…)` before the first screen: the SDK tells people apart by the person id that the app adopted, and asks nothing without it.
- `stack.forgetPerson()` removes only the person id. Call it when the person signs out. Prices, the first launch time and assignments stay.
- The page can report content with `report`, which sends a `bad` rating to `POST /v1/ai/calls/:call/feedback`.
- When the person changes (`adopt` with another person, `forgetPerson()`, `forgetIdentity()`, and `forgetLocalState()` in Kotlin), the SDK deletes the kept contents, stops the answers it is reading and throws away the prepared pages. Cards with a `surface` are made again. Other open screens with a `surface` close with the result `closed`, and no `screen_closed` or `campaign_dismissed` is recorded. Values that the SDK keeps (`facts.provide(_:cached:)` in Swift, `facts.provideCached` in Kotlin) are dropped and read again. The next decision, for any screen, waits for them for up to 3 seconds.
- The upper height limit of an inline card or banner with a `surface` (and of an overlay banner on iOS) is multiplied twice by the device's text size, because larger text makes both taller lines and more lines. Screens without a `surface` keep their limit.

### Changed

- Swift: `PaywallPresenting` has two new requirements, `leaveStep(_:)` and `leftWithThePerson(_:)`. Only apps that implement the protocol themselves need to add them. `PaywallStepEnd` has a new case, `personChanged`: a `switch` over it without `default` must handle it.
- Swift: a full screen or a sheet that is told to close while it is still appearing now closes after it has appeared. UIKit could ignore the request before. A screen opened right after a sheet of the app, and closed before UIKit attached it, no longer stays on the screen.

### Fixed

- Kotlin: the price per month and per day of a remote screen product use the decimals of the currency, not of the device region. $29.99 a year on a Japanese device is now $2.50 a month (it was $2), and ¥6,000 a year on a US device is ¥500 (it was ¥500.00), as on iOS.
- Kotlin: on a full remote screen, the icons of the status bar and the navigation bar are dark over a light page and white over a dark page. They were white on every page, so the clock and the battery could not be read on a light page. The window of the app keeps its own icons.

## [0.31.0] - 2026-12-25

### Added

- `AppAction.stoppedByReadiness` (Swift) and `AppAction.buttonState()` (Kotlin), for a button of your own that shows the same reasons as `ActionButton`.
- Common catalog 19: the reasons `limited_max_per_session`, `limited_max_per_day` and `limited_min_minutes_between` of `campaign_skipped`. When a product limit stops a campaign that this device has not shown yet and whose device conditions match, the engine records it once per campaign.

### Fixed

- `ActionButton` no longer keeps the reason of a tap that `readiness` stopped once `readiness` is `ready`. A reason that the work itself returned stays until the next tap or `clearResult()`.

## [0.30.0] - 2026-12-24

### Added

- iOS: `RulesCore`, one module for what config and campaigns decide the same way: `JSONValue`, `SetSignature` and `SigningKey`, `RuleCondition`, `AppVersion` and `AppVersionRange`.
- Common catalog 17: `sdk_misconfigured` (`sdk`, `reason`), and the reasons `unknown_screen` and `bad_signature` of `campaign_rejected`. On iOS `stack.remoteScreenHost` records `sdk_misconfigured(reason: signing_keys_missing)` once per launch when the production server is used without signing keys.
- Kotlin: `rules-core`, one module for what config and campaigns decide the same way, with the names of the Swift `RulesCore`: `RuleCondition`, `RuleCount`, `AppVersion`, `AppVersionRange`, `SetSignature` and `SigningKey`.
- Kotlin: `setup-appgrowstack` and `setup-android-appgrowstack`, the counterpart of the Swift `SetupAppGrowStack`. `appGrowStackSetup(application, publicKey, signingKeys, installId, …)` makes the stack, the session record, the recording and the attribution reporter in one call. `AppGrowStackSetup` has the `record` functions for campaigns, remote screens and config, the event tap, `links(…)`, `start()` and `refresh()`. `analytics.actionReporter()` and `analytics.startup(steps, scope)` send `action_result` and `startup_stage`. `context.bundledCampaigns()` reads `assets/appgrowstack-campaigns.json`.
- Kotlin: `stack.startConfig(storage, record, bundled)`, as in Swift. `stack.misconfiguration`, and `stack.remoteScreenHost` records `sdk_misconfigured` (`reason`: `signing_keys_missing`) once per launch when the production server is used without signing keys.
- Common catalog 18: `config_rejected` (`key`, `reason`, `set_version`), so the session record and the analytics receivers keep its parameters.
- `stack.me` reads the person's segments, price tier, entitlement and offer windows in one request (`GET /v1/people/me`). `me.refresh()` reads when any of them is over 15 minutes old, `me.refresh(force: true)` always. Calls at the same time share one request. `me.saved` has each value with the time it was read. A value the server could not read keeps the previous one.
- `EntitlementServer` has `latest`, `changes` and `forget()`, and `OfferWindowServer` has `latest` and `forget()`. All have defaults, so a server of your own needs no change.

### Changed

- Breaking, iOS: the signing keys are given once, to `AppGrowStack(publicKey:signingKeys:…)` or `AppGrowStackSetup(publicKey:signingKeys:…)`, and the campaigns, the paywalls, the config and the media catalog all check with them. `signingKeys` has no default. On the production server an empty list stops a debug build. To move: add `signingKeys: [SigningKey(id: "…", base64: "…")!]` and remove `publicKeys:` from `CampaignEngine`, `Paywall`, `RemoteConfigValues`, `stack.paywall`, `stack.startConfig`, `stack.mediaSource` and `stack.startMedia`.
- Breaking, iOS: `CampaignSetFetching` and `ConfigSetSource` have `signingKeys`. A source that wraps the connector's returns the wrapped source's keys; one that reads its own sets returns `[]`. They also have a new result, `.bundled(data, etag:)`, for a set shipped in the app: it is used without a signature, is saved only when its signature matches, and never records `bad_signature`.
- Breaking, iOS: types that existed twice are one, in `RulesCore`. Add `import RulesCore` and rename: `ConfigJSON`, `ScreenJSON`, `PreviewJSON` and `DebugJSON` to `JSONValue`; `ScreenObject` to `[String: JSONValue]`; `CampaignSigningKey` and `ConfigSigningKey` to `SigningKey`; `CampaignSignature` and `ConfigSignature` to `SetSignature`; `CampaignVersion` to `AppVersion`; `DebugJSON.text` to `JSONValue.prettyText`.
- Breaking, iOS: `stack.configContext`, `stack.startConfig` and `stack.exposePriceTier` moved from `AppGrowStackCore` to `ConfigAppGrowStack`. Add `import ConfigAppGrowStack`. `AppGrowStackCore` no longer depends on `ConfigCore`.
- iOS: a condition with `"not": false` on a segment is refused by campaigns too, as the server does. Only `"not": true` is read.
- Breaking, Kotlin: remote screens and paywalls are part of the campaign modules, with the same names as the Swift SDK. `screens-core` is now `campaign-core`, `screens-android` is `campaign-android`, `screens-appgrowstack` is `campaign-appgrowstack` and `screens-testing` is `campaign-testing` (which also holds the campaign test doubles). The old modules are gone. To move:
  - Dependencies: replace the module names above. Imports: `com.appgrowstack.screens` is `com.appgrowstack.campaign`, `com.appgrowstack.screens.android` is `com.appgrowstack.campaign.android`, `com.appgrowstack.stack.screens` is `com.appgrowstack.stack.campaign`.
  - Types: `ScreenBundleRef` is `RemoteScreenSpec`, `ScreenBundleStore` is `RemoteScreenBundles`, `ScreenBundleSource` is `RemoteScreenBundleFetching`, `ScreenPurchases`, `ScreenProduct`, `ScreenKind`, `ScreenEvent`, `ScreenResult`, `ScreenOffer` and `ScreenWebViews` start with `RemoteScreen`, `ScreenAction` is `RemoteScreenAppAction`, `ScreenPaywallClose` is `CampaignPaywallClose`, `MinimalPaywall` is `MinimalPaywallModel`, `CampaignSetFetcher` is `CampaignSetFetching`. The Compose view `RemoteScreenHost(screens, webViews)` is `RemoteScreenHostView(host, webViews)`.
  - Setup: `stack.remoteScreens(engine, placements, store, …)` is `val host = stack.remoteScreenHost(purchasing, directory, record, …)` and `val runtime = stack.campaignRuntime(campaigns, host, record, …)`. `ScreenPlacement` and `ScreenDecider` are gone: the campaigns name the placements. `screens.prefetch(…)` and `campaigns.refresh()` are one `runtime.refresh()`.
  - Showing: `screens.register(placement, facts, source, tappedAt, factsMs) { result -> }` is the suspend function `runtime.register(placement, source, tappedAt = …)`, which returns `CampaignPlacementResult`. `screens.paywallClosed(…)` is `runtime.paywallClosed(close, source)`, and `screens.visible(…)` is `runtime.visible(placement, source)` and `runtime.hidden(placement)`.
  - Facts: give the values once with `runtime.facts.provide("name") { … }` (or `provideCached` for a slow read, read again by `invalidate`). A page gets only the facts its bundle lists.
  - Paywalls: `stack.paywall(screens, engine, entitlements)` is `stack.paywall(runtime, host, entitlements, record)`.
  - Engine: `engine.place`, `engine.peek` and `screenOpener` are `engine.decideScreen`, `engine.peekScreen` and `presentScreen`.
- Kotlin: a person assigned by the install id, or with a storefront in the EU or the UK, is sold the default price tier, as in Swift. `price_tier` is the default tier's id when the person has none, and the price exposure is sent only when the person's own tier was shown.
- Kotlin: `paywall_declined`, `paywall_purchase_abandoned` and `paywall_purchase_failed` are recorded by the campaign engine's `record` instead of the screens' one.
- Kotlin: requests for screen bundles and offer windows name the client `kotlin-app-campaign`, as Swift uses `swift-app-campaign` for them.
- Breaking, Kotlin: the signing keys are given once, to `AppGrowStack(publicKey, signingKeys, …)`, and campaigns, paywalls, config and the media catalog all check with them. `signingKeys` is now a `List<SigningKey>` without a default, and a set is checked with the key its `key_id` names. On the production server an empty list stops a debuggable build. A stored set is checked too. To move: pass `signingKeys = listOf(SigningKey.of("<key id>", "<base64>")!!)`, and remove `stack.setVerifier` and `verify = …` from `CampaignEngine`, `Paywall` and `RemoteConfigValues`.
- Breaking, Kotlin: `CampaignSetFetching` and `ConfigSetSource` have `signingKeys`, so they can no longer be written as a lambda. A source that wraps the connector's returns the wrapped source's keys; one that reads its own sets returns `emptyList()`. They also have a new result, `Bundled(text, etag)`, for a set shipped in the app: it is used without a signature, is saved only when its signature matches, and never records `bad_signature`.
- Breaking, Kotlin: types that existed twice are one, in `com.appgrowstack.rules`. `CampaignCondition` is `RuleCondition`, `CampaignVersion` is `AppVersion`, `ResolvedVersionRange` is `AppVersionRange`.
- Kotlin: a condition with `"not": false` on a segment is refused by campaigns too, as the server does. Only `"not": true` is read.
- The set on hand decides at once while the next one is fetched. Before, iOS waited for the launch's fetch and Kotlin for any fetch under way. Without a usable set, a placement waits up to one second for the first fetch of the launch and then shows nothing, and an event waits for that fetch to end. Kotlin used to forget those events. The first decision of a launch can come from the previous set, so a campaign stopped since then can still be shown until the fetch ends.
- The parameters of a flow's step are exposed when that step is shown. Before, iOS never exposed those of the later steps, and Kotlin exposed those of every step with the first one.
- `campaign_presented` of a paywall counts from the tap, or from the call without `tappedAt`. Before, Kotlin always sent `register_ms: 0`, iOS sent the time of the showing as `register_ms` and `decide_ms`, and without `tappedAt` every time was 0.
- iOS: `campaign_shown` of a screen no longer has `screen`, which the catalog does not list. `campaign_presented` has it.
- Kotlin: `paywall_gate_resolved.ms` counts from the call, `paywall_gate_resolved.campaign` also names a bundled campaign, and `offer_window_started.ends_at` is a number (epoch milliseconds), as in Swift.
- Kotlin: `engine.forcedScreen(placement, campaign)` finds active campaigns only, as in Swift.
- Breaking: the segments, the price tier, the entitlement and the offer windows come from the one answer of `stack.me`, so they agree with each other. The segments and the price tier are read again after 15 minutes (it was an hour). `GET /v1/people/me/segments`, `GET /v1/entitlements/me` and `GET /v1/pricing/offer-windows` are no longer called.
  - iOS: `stack.refreshSegments(force:assignment:storefront:)` is `stack.me.refresh(force:)`. `AppGrowStackSegmentStore`, `UserDefaultsAppGrowStackSegmentStore`, `MemoryAppGrowStackSegmentStore` and `AppGrowStackSegmentMembership` are `AppGrowStackMeStore`, `UserDefaultsAppGrowStackMeStore`, `MemoryAppGrowStackMeStore` and `AppGrowStackMeSaved`, and `segmentStore:` is `meStore:`. `AppGrowStack.segmentsMaxAge` is `AppGrowStackMeSaved.freshFor`.
  - Kotlin: `stack.segments.refreshIfStale(maxAge, storefront)` is `stack.me.refresh(force)`. `stack.segments.membership` is `stack.me.saved`, with `ids()`, `priceTier()` and `priceExperiment()` on `stack.segments`. `AppGrowStackStorage.segments` and `segmentsFetchedAt` are `AppGrowStackStorage.me`: a storage of your own has to keep it.
  - The segments and the price tier saved by an earlier version are not carried over. They are empty until the first read after the update.
- Breaking: the assignment and the storefront are given once, to the stack, so that every read sends them and the price tier is never decided without them.
  - iOS: `AppGrowStack(…)` takes `assignment:`, which has no default. Pass `assignment: { await .resolve(installID: installID) }` with `import ConfigAppGrowStack`. `AppGrowStackSetup(installID:…)` does this itself. `storefront:` is the App Store's country by default (`AppGrowStackStorefront.current()`, which was `AppGrowStack.storefrontCountry()`). Remove `assignment:` and `storefront:` from `stack.campaignRuntime(…)`. `stack.campaignPricing(assignment:storefront:)` is the property `stack.campaignPricing`, and `CampaignPricing.assignmentSource` is an async closure.
  - Kotlin: pass `storefront` to `AppGrowStack(…)` or `appGrowStackSetup(…)`, not to `stack.campaignRuntime(…)` or `stack.campaignPricing(…)`.
- `stack.claimOwner(…)` reads the same answer, so the owner's mark is in `stack.segments` as soon as it returns.
- `FakePaywallPresenter` (iOS) reports the times of a showing, and `openTakesMs` sets how long opening takes.
- Leaving a flow without buying records `paywall_declined` (or `paywall_purchase_abandoned`, `paywall_purchase_failed`) once for each showing of a paywall in it, also when the flow ends on a screen after the paywall. The placement of the last of them (`after_decline` and so on) is then opened, as after a single paywall. Counts of these events, and showings of the offers that follow them, go up for flows that go on after a paywall.
- Buying or restoring in an offer opened again from the banner records `campaign_action_completed` once for the offer's campaign. It was missing. `campaign_shown` and `campaign_dismissed` still count the first showing only.
- iOS: a screen of a flow records `screen_closed`, and `paywall_closed` if it is a paywall, when the flow leaves it for the next screen or ends under it (`how: action`, `via: continue_free`), as in Kotlin. The same goes for a paywall that closes because the person bought in the offer above it or got the entitlement elsewhere. Before, these showings had no closing event, so the counts go up.
- Breaking, for a presenter of your own: iOS `PaywallPresenting.paywallClose(_:)` is `endStep(_:)`, which closes the page of the step if it is still open and returns its close. Kotlin `PaywallPresenting.closeStep(handle)` suspends and returns the close.

### Fixed

- iOS: the screens in the bundled file `appgrowstack-campaigns.json` are read as the HTML text the server writes. Before, they were read as base64, so every bundled screen was dropped and only the minimal paywall could be shown offline on the first launch.
- Kotlin: the screens in a bundled `appgrowstack-campaigns.json` are read as HTML, as the file holds them. Before, they were read as base64 and every one was dropped, so a paywall without the network was always the minimal one.
- iOS: closing an offer that opened after a paywall left its screen on top of the app, with a close button that did nothing, when the paywall's gate was `none` or the app reported its own paywall with `paywall.reportClosed(_:)`. The offer closes, and its `campaign_dismissed` is recorded. Buying in the offer already closed it, and Kotlin did not have this.
- iOS: a flow that opens the same screen again reuses the loaded page. It loaded it again, which could show a white screen for a moment.
- iOS: two calls of `ConfigAssignment.resolve` at the same time answer the same id. One could time out and answer the install id while the other got the App Store's.
- iOS: a paywall was counted twice when its first step was shown and once more for each later step. `campaign_shown` and the limits of a campaign now count one per showing, and the price tier is exposed once per paywall step shown.
- iOS: `campaign_dismissed.via` of a paywall says how it was closed. It was always `close_button`.
- iOS: `campaign_presented` of a flow's screen that replaces another has its real `ready_ms` and `present_ms`. They were always 0.
- iOS: a paywall shown again without having been closed (back from a sheet above it, or from an offer opened from the banner) keeps its record, so its `paywall_closed` is no longer lost.
- iOS: the screens of the debug menu no longer record `campaign_presented`.
- iOS: when a person is held out of the campaign with the highest priority, the next one is shown, and a campaign that lost to another records `campaign_skipped` (`lower_priority`).
- iOS: `AppGrowStackEventKinds` gives every event of the SDK the kind of the catalog.
- Kotlin: `campaign_shown` is recorded for screens. It was missing.
- Kotlin: a flow counts one showing and one dismissal. Before, each step counted.
- Kotlin: buying or restoring in the follow-up of a paywall answers `Purchased` or `Restored`. It answered `Closed`, so a hard paywall did not call the feature after the purchase.
- Kotlin: a placement's screen is not shown from a set older than `cache_hours`, `not_after_in_launch` holds it back, and its audience can use counts of events.
- Kotlin: the `signal_where` of a placement sees only the facts and the signal. `placement` was always the placement being decided, so an offer after a declined paywall could not look at where the paywall was.
- Kotlin: an event's screen waits while another event's screen is open.
- Kotlin: `paywall.reportClosed` runs the follow-up as a paywall, with its flow and its offer window.
- Kotlin: a store subscription that has expired no longer skips a paywall while the server has not answered.
- iOS: a prepared paywall keeps the products it already has when reading them again fails or finds none. Before, the plans and prices were removed and the paywall was shown without them, and nothing was recorded.
- Kotlin: the same when the store answers with an offering that has no packages.

## [0.29.1] - 2026-12-22

### Fixed

- iOS: a card in a `RemoteScreenSlot` whose view goes away while it is loading no longer counts as `screen_failed(bundle_missing)`, and it loads again as soon as the view is back. Before, the canceled load was recorded as a failure and could block the next one, so the card stayed hidden until the view appeared once more.

## [0.29.0] - 2026-12-22

### Added

- Actions: every tap gives exactly one result. `AppAction` (Swift `ActionCore`, Kotlin `action-core`) has one `readiness` (`ready` or `blocked(reason)`) that decides both what the button shows and whether the tap runs, and `run()` returns `done`, `blocked(reason)` or `failed(reason)`. Each run reports one `ActionRecord` (`action`, `result`, `reason`, `ms`), a second tap while running returns `blocked(busy)`, and each action has a time limit (30 seconds by default) that ends in `failed(timeout)`. Thrown errors become reasons (`ActionFailure`, network errors as `offline`, others as `unknown`). Reasons are a fixed set (`offline`, `limit`, `not_allowed`, `no_data`, `server`, `timeout`, `busy`, `not_signed_in`, `unavailable`, `cancelled`, `unknown`) plus the app's own.
- `ActionButton` (Swift `ActionSwiftUI`, Kotlin `action-compose`): runs an action, cannot be tapped twice while it runs, and always shows the reason when it is blocked or failed. The label is the app's; only the reason's font and color can change. `ActionTesting.ActionRecorder` (Swift) records results in tests.
- Startup stages: `Startup` (Swift `AppLaunchCore`, Kotlin `launch-core`) runs the launch as named stages, each with a time limit. A stage past its limit is left running and the launch moves on, and stages in `together` start at once. Each stage reports a `StartupStageRecord` (`stage`, `ms`, `result`: `ok`, `timeout`, `failed`).
- Common catalog 16: `action_result` and `startup_stage`. Swift `SetupAppGrowStack` sends them with `ActionReporter.analytics(_:)` and `Startup(_:analytics:)`.
- The analytics catalog can list the app's actions under `actions` (`id`, `description`, `reasons`). The generator writes `ActionID` constants, `ActionID.catalog` and the app's own `ActionReason`s for Swift, and `actions` into the JSON and TypeScript catalogs. Catalogs without `actions` generate the same output as before.
- `Paywall.open(_:)` (Swift and Kotlin) for a paywall the person tapped to open. It never ends silently: when the campaign's conditions pick nothing it shows the placement's campaign without its conditions, then the minimal paywall with a close button. It returns `PaywallOpenOutcome`, which has no `skipped`. Kotlin: `CampaignSet.placementDecision(_:)`.

### Changed

- Breaking: `Paywall.present(_:)` is now `Paywall.recommend(_:)` (Swift and Kotlin), for a paywall the app offers on its own. It still follows the campaign's conditions and can return `skipped`. Use `open(_:)` behind buttons.

## [0.28.1] - 2026-12-22

### Fixed

- iOS: closing a full screen no longer restarts the app's own screens. Remote full screens and the minimal paywall now stay over the app's window (`.overFullScreen`) instead of taking the app's view out of it (`.fullScreen`). Before, a SwiftUI app got `onDisappear` and `onAppear` and its `.task` ran again every time such a screen closed, also when the screen was not ready in time and only flashed. An app that starts its session in the root `.task` rebuilt its views, so a paywall it set in `@State` right after `.skipped` never showed and new people were stuck at the end of onboarding. Remote full screens now behave like SwiftUI's `fullScreenCover`.
- iOS: `CampaignRuntime.register` and `RemoteScreenHost.present` always come back when the screen cannot be shown. Preparing a screen that was not tapped waits up to 3 seconds, a screen still being prepared is waited for up to 1.5 seconds more, and a dismissal UIKit never reports back counts as done after 1.5 seconds.

## [0.28.0] - 2026-12-21

### Added

- The recording cannot keep an app from starting. `SessionCapture` (Swift and Kotlin) saves a mark when it starts and removes it 5 seconds later. When the app ends before that twice in a row in the same version of the app and of the SDK, the capture (sessions, screen recording, diagnostics) stays off until the app is updated, and says so in the system log. Apps do nothing for this. `SessionLaunchGuard` holds the mark. Swift: `SessionCapture.isHeldBack`, `SessionCapture.init(sessions:store:diagnostics:launchGuard:)`. Kotlin: `SessionCapture.install(launchGuard = …)` and `SessionCapture.launchGuard(context)`.
- An app can make the minimal paywall closable on the placements it names: `Paywall.closableMinimalPlacements` (Swift and Kotlin, empty by default). On those placements the minimal paywall has a close button (and the back gesture on Android), closing it returns `closed` without running the feature, and `presentationResult` says the close button is shown. Everywhere else it still cannot be closed. `MinimalPaywallModel.closable` and `close()` (Kotlin: `MinimalPaywall.closable` and `close()`), `PaywallGateInput.minimalClosable`, `PaywallShownResult.minimalClosed` (Swift), `CampaignPaywall.closableMinimal` (Kotlin: `PaywallValues.CLOSABLE_MINIMAL`), and `MinimalPaywallText.close` in English and Japanese.
- Kotlin: `MinimalPaywallText.ENGLISH`, `JAPANESE` and `preferred()`, which picks one by the device language.

### Changed

- iOS: MetricKit's call stack tree is never opened on the device. `SessionDiagnostic.stack` and `SessionDiagnosticDraft.stack` are the `Data` MetricKit gave, `SessionDiagnostic.jsonData()` puts those bytes into the body as they are, and `SessionRules.trimStack` measures the bytes and picks the attributed threads by reading the bytes in order, without recursion. The body the server gets has the same shape. `SessionDiagnostic.emptyStack` is a tree without threads.
- iOS: a diagnostic's envelope (its type, signal, termination reason) is always sent. When the tree is missing, broken or too large even with the attributed threads only, `stack_trim` is `dropped`. Before, a tree of more than about 250 frames could not be read, and the whole report was lost.
- iOS: `meta` of `SessionDiagnostic` and `SessionDiagnosticDraft` is `[String: SessionValue]`.
- A saved diagnostic that ends the app is not read again. Its file is renamed before it is read and before it is sent. At the next launch a file that was being read is deleted unread, and one that was being sent is tried once more, then deleted. Files kept by older versions are read the same safe way and sent. Swift and Kotlin; the Kotlin crash file is handled the same way.
- iOS: at the largest text sizes `MinimalPaywall` puts the price under the plan's name instead of cutting both off, stacks the legal links, and scrolls when it does not fit.
- `SessionDiagnosticOutbox.pending()` is now `waitingIDs()` (Kotlin: `waitingIds()`), which does not read the files.

### Removed

- iOS: `SessionJSON` and the thread with an 8 MB stack that read and wrote it, and `Codable` on `SessionDiagnostic` (use `jsonData()` and `decoded(from:)`).

## [0.27.2] - 2026-12-21

### Fixed

- iOS: an app no longer crashes with `EXC_BAD_ACCESS` (`SIGBUS`) when MetricKit hands over a hang, CPU or crash report with a deep call stack. Encoding and decoding the call stack tree (`SessionJSON`) went through `JSONEncoder` and `JSONDecoder` one level per frame, and on a Swift concurrency thread (512 KB of stack) a stack of about 90 frames used it all up. `SessionJSON.byteCount`, `SessionDiagnostic.jsonData()`, reading MetricKit's call stack tree and reading the saved reports now run on a thread with an 8 MB stack. `SessionJSON.decoded(from:)` and `SessionDiagnostic.decoded(from:)` read a tree and a report the same way.

## [0.27.1] - 2026-12-20

### Fixed

- Kotlin: apps no longer crash on Android 8 to 12 (API 26 to 32). The SDK called `URLEncoder.encode(String, Charset)` and `URLDecoder.decode(String, Charset)`, which Android adds in API 33. The first request with query parameters (the notices feed when the app comes to the foreground) threw `NoSuchMethodError` and killed the app, and decoding a Play install referrer or a preview link quietly failed. The SDK now passes `"UTF-8"` as a string. `scripts/check-sdk-core.py` stops these two calls.

## [0.27.0] - 2026-12-20

### Changed

- The debug menu is laid out like the iOS Settings app, in Swift and Kotlin alike. Each item is one line with a colored icon and its current value. The items are grouped into sections (`DebugSection`: common, show a screen, erase, this device, inspect, development) and ordered by how often they are used: the subscription override (Premium or free) is first, read-only boards are last. `DebugItem` has `section`. The labels are rewritten in plain Japanese and English (for example "Subscription status" for the entitlement override and "Why a screen showed or not" for the decision traces). An app reset shows as "Erase <title>" (and the same in Japanese), so register its title as a noun.
- The first line of the menu says what is changed ("Changed for testing: Premium · Date +3d" or "No changes", and the same in Japanese): `DebugMenu.summary` and `isChanged` (Kotlin: `summary(text)` and `isChanged`), `DebugText.summary(_:)`.

### Removed

- The banner over the app while an override is on, and the space `.debugMenu(_:)` added above the app for it: `DebugBanner`, `DebugMenu.bannerText` and `DebugScenarioContext.hideBanner()` (Kotlin: `DebugMenu.banner()`, `DebugText.banner()`, `DebugScenarioContext.hideBanner()`, `DebugOverrides.bannerHidden` and `DebugMenuTags.BANNER`). Events sent while overriding still carry `context.debug`.

## [0.26.2] - 2026-12-20

### Fixed

- iOS: the banner shown while an override is on no longer covers the top of the app. `.debugMenu(_:)` adds the banner's height (`DebugBanner.height`, 22 pt) to the top safe area of the app's view while the banner shows, and the banner keeps that height at every text size.
- A screen campaign whose `min_hours_between` or `after_dismiss_days` is 0 is no longer limited when the clock moves back past the last time it was shown or dismissed (the debug menu fixing the clock on every launch, or a changed device clock). Before, a hard paywall then fell to the minimal paywall. Swift and Kotlin.

## [0.26.1] - 2026-12-20

### Added

- The analytics catalog generator reads `titles:` on an `enum` parameter (a map from value to the name people read, up to 40 characters) and writes it to `--json` as `titles`. `extend:` can add titles to a common enum parameter. appgrowstack shows these names on the console answers screen.

## [0.26.0] - 2026-12-19

### Changed

- Breaking (iOS): a screen's `fallback` that shows nothing is `skip` (was `app`); `RemoteScreenFallback.app` is now `RemoteScreenFallback.skip`. This matches the contract, where the campaign `select` ends with `skip`.
- Breaking (iOS): `RemoteScreenBridgeError` has the new case `unknownStep` (`unknown_step`), so a `switch` over it needs one more branch.
- Breaking (Kotlin): a screen's `fallback` that shows nothing is `skip` (was `app`); `ScreenBundleRef.APP` is now `ScreenBundleRef.SKIP`.
- Breaking (Kotlin): remote screens buy through `StorePurchasing`. `RemoteScreens(store = …)` is now `RemoteScreens(purchases = ScreenPurchases(purchasing, entitlements))`, and `stack.remoteScreens(…, store = …)` is now `stack.remoteScreens(…, purchasing = …, entitlements = …)`. `ScreenStore`, `ScreenPurchaseResult`, `ScreenRestoreResult`, `ScreenPricingPhase`, `ScreenIntroOffer.fromPricingPhases` and `FakeScreenStore` are gone; `ScreenProduct.of(PurchasePackage)` makes the screen values, and `screens-testing` has `FakeScreenPurchasing`.
- Breaking (Kotlin): the set's `placement_offerings` is gone (`CampaignSet.placementOfferings`). A campaign's `paywall.offering` picks the Offering instead, and the set has `offerings`, `entitlement`, `legal`, `placements` (`fallback_gate`) and `offers`.
- Breaking (Kotlin): the offer window reaches the screen as `context.offer`, not as the facts `offer.id`, `offer.state` and `offer.ends_at`. `OfferWindows.facts(offer)` is now `OfferWindows.screenOffer(offer)`, `RemoteScreens.show(…, extraFacts = …)` is now `show(…, offer = …)`, and `ScreenRun.update` and `ScreenInput.Update` take `offer` and `closable`.
- Breaking (Kotlin): `AppGrowStack.clock` is now `AppGrowStackClock`, a `java.time.Clock` with an offset that the debug menu moves. The constructor still takes any `Clock`.
- Breaking (iOS): `RemoteScreenPurchasing` is gone. `RemoteScreenHost`, `RemoteScreenOpener` and `RemoteScreenRun` buy through `StorePurchasing` (and `EntitlementResolver` when given), and `stack.remoteScreenHost(purchases:)` takes the `AppGrowStackPurchases`. `FakeRemoteScreenPurchasing` is replaced by `FakePurchasing(screens:)`, and `RemoteScreenFixturePurchasing` is a `StorePurchasing`.
- Breaking (iOS): the set's `placement_offerings` is no longer read (`CampaignSet.placementOfferings` is gone). A campaign chooses what it sells with `paywall.offering`.

### Added

- iOS: purchases and entitlements. `PurchasesCore` has the store contract `StorePurchasing` (`offering`, `purchase`, `restore`, `currentTransactions`, `transactionUpdates`, `storeEntitlement`), the factory `Purchasing` with `PurchasingContext`, the catalog `PurchaseCatalog` read from the manifest's `paywall`, and `EntitlementResolver`, the one answer for Premium (`Entitlement`: `isPremium`, `state`, `productID`, `plan`, `expiresAt`, `willRenew`, `source` `store`/`grant`/`override`/`local`, `grant`, `checkedAt`; `current`, `updates`, `ready`, `start`, `foreground`, `refresh`, `record`, `purchase`, `restore`, `forget`). The server's answer is kept for 15 minutes and read again on return to the foreground; when the server cannot be reached the kept answer is used until it expires and the store's own answer (`Transaction.currentEntitlements`) still makes the person Premium. Purchases and restores are sent to the server and unsent ones wait (up to 50). It follows the shared table `paywall/entitlement`.
- iOS: `PurchasesStoreKit` (`StoreKitPurchasing`, `Purchasing.storeKit`) buys with StoreKit 2: the install id as `appAccountToken`, only verified transactions, promotional offers signed by the server and win-back offers. `PurchasesRevenueCat` (`RevenueCatPurchasing`, `Purchasing.revenueCat(apiKey:)`) buys through RevenueCat and reads only the asked Offering. `PurchasesTesting` has `FakePurchasing`, `FakeEntitlementServer` and `FakeEntitlementOverriding`. `PurchasesAppGrowStack` reads `GET /v1/entitlements/me`, sends App Store transactions to `/v1/entitlements/transactions`, asks `/v1/pricing/offer-signatures` and keeps the answer in `UserDefaults` (`stack.purchases(...)`, `AppGrowStackPurchases`, `AppGrowStackEntitlementServer`, `AppGrowStackOfferSigner`, `UserDefaultsEntitlementStore`).
- iOS: the remote screen bridge has `next(name)` and `openOffer()` for steps of a campaign `flow` (`RemoteScreenFlowStep`, `RemoteScreenHostEffect.next`, `RemoteScreenHostEffect.openOffer`), and session recordings keep the parameters of the catalog version 15 events.
- iOS: the debug menu. `DebugCore` has `DebugMenu` (the items of every app in one order and with fixed ids, `open(via:)`, `handle(_:)` for `/app/debug`, `/app/preview/` and `/app/owner-claim/`, `start(_:)` for launch arguments), `DebugVisibility` (who sees the read, override and development groups and how the menu opens, from the build and the server marks `internal_owner` and `internal_tester`; the shared table `debug/visibility`), `DebugOverrides` saved on the device and read only while the override group shows, `DebugReset` and `DebugScenario` that the app registers (scenarios run only in development builds), `DebugClockRules` (the shared table `debug/clock`), `DebugLaunch`, `DebugExport` (the JSON copied by `debug.export`) and the ports `DebugConnection`, `DebugPaywallPresenting` and `DebugOfferClearing`. `DebugSwiftUI` has `DebugMenuView`, `DebugBanner`, `.debugMenu(_:)` (the banner while overriding, the menu, the simulated purchase sheet and shaking) and `.debugMenuTrigger(_:)` (seven taps). `DebugAppGrowStack` has `stack.debugMenu(resets:scenarios:)`, `AppGrowStackDebug`, `entitlementOverriding` for `EntitlementResolver`, `purchasing(_:)` for simulated purchases and restores, `recording(_:)` for the recent events board, `envelopeDebug`, `DebugMenu.server(_:)` and the launch keys `-AppGrowStackDebug`, `-AppGrowStackScenario`, `APPGROWSTACK_SCENARIO` and `-AppGrowStackPreview`.
- iOS: `stack.clock` (`AppGrowStackClock`) is the one clock of the SDK; `now()` adds the debug menu's offset, `deviceNow()` is the real time, and `stack.campaignClock` passes it to `CampaignEngine`. `AnalyticsBatchSink(debug:)` puts `context.debug` (`overrides`, `clock_offset_s`) in the envelope of events sent while an override is on, and sends such events in their own envelope. `CampaignEngine.resetState(_:)` (`CampaignResetPart`) and `loadedSet`, `Campaign.status` and `Campaign.placements`, `ConfigSession.experimentVariants`, `AppGrowStack.forgetIdentity()` and `AnalyticsInternalDevice.reset(defaults:)` are public. `AppGrowStackEntitlementServer.send` reads the entitlement when nothing in the list can be sent.
- iOS: the paywall. `Paywall` (`register`, `present`, `presentationResult`, `reportClosed`) shows the paywall a placement's campaign chose, follows the campaign's `paywall` (`gate` `purchase`/`none`, `close_button` `always`/`never`/`if_follow_up`, `offering`), runs the follow-up campaign over a hard paywall and comes back with the offer banner, closes when the entitlement arrives, and records `paywall_step_shown`, `paywall_gate_resolved` and `offer_window_started`. A screen campaign can have a `flow` (`ScreenFlow`, `PaywallRules.flowStep`), and the set's `offerings`, `entitlement`, `legal`, `placements` (`fallback_gate`) and `offers` (`CampaignTimedOffer`) are read. It follows the shared tables `paywall/gate` and `paywall/flow`.
- iOS: offer windows. `OfferWindows` opens a window on the device first, sends it with `startOfferWindow` and resends at the next `sync()`, merges `listOfferWindows` (the earlier start wins), marks it used with `useOfferWindow` and clears it with `clearOfferWindows`. `AppGrowStackOfferWindowServer` and `stack.offerWindows()` connect it to the server and the stack's clock. It follows the shared table `paywall/offer-window`.
- iOS: when no set can be read, the bundled file `appgrowstack-campaigns.json` (`{"set", "bundles"}`, the set's signature and each bundle's hash checked; `PaywallBundledFile`, `AppGrowStack.bundledCampaigns()`) is used, then `MinimalPaywall` (`CampaignSwiftUI`). The remote screen context has `offer` and `closable` (`RemoteScreenOffer`, also read from preview fixtures). `RemoteScreenHost` is the `PaywallPresenting`; `CampaignTesting` has `FakePaywallPresenter` and `FakeOfferWindowServer`. `DebugAppGrowStack` makes `Paywall` a `DebugPaywallPresenting` (`debugPlacements`, `debugScreens`, `presentIgnoringConditions`, `present(screen:placement:)`, `explain` as `DebugRow`) and `OfferWindows` a `DebugOfferClearing` (`debugOfferWindows` as `DebugOfferWindow`, `clearOfferWindows`), so `debug.connect(paywall: paywall, offers: windows)` fills the menu. `stack.paywall` and `stack.offerWindows()` read `stack.clock`, so moving the menu's clock moves the offer windows too.
- `SDKFlow` has the `paywall` store (`launch`, `open`, `sync`, `purchased`) for the shared flow tables `flows/paywall`.
- `SDKFlow` has the `purchases` store (`launch`, `foreground`, `refresh`, `purchase`) for the shared flow tables `flows/purchases`.
- Kotlin: purchases and entitlements. `purchases-core` has the store contract `StorePurchasing` (`offering`, `purchase`, `restore`, `currentTransactions`, `transactionUpdates`, `storeEntitlement`), the catalog `PurchaseCatalog` read from the manifest's `paywall`, and `EntitlementResolver`, the one answer for Premium (`Entitlement`: `isPremium`, `state`, `productId`, `plan`, `expiresAt`, `willRenew`, `source` `store`/`grant`/`override`/`local`, `grant`, `checkedAt`). The server's answer is kept for 15 minutes and read again on return to the foreground; when the server cannot be reached the kept answer is used until it expires and the store's own answer still makes the person Premium. Purchases and restores are sent to the server and unsent ones wait (up to 50). It follows the shared table `paywall/entitlement`.
- Kotlin: `purchases-play` (`PlayBillingPurchasing`, `Purchasing.playBilling`) buys with Google Play Billing 9: the install id as `obfuscatedAccountId`, acknowledgement right after the purchase, and the offer chosen by tag or else the base plan's cheapest untagged offer. `purchases-revenuecat` (`RevenueCatPurchasing`, `Purchasing.revenueCat`) buys through RevenueCat and reads only the asked Offering. `purchases-testing` has `FakePurchasing` and `FakeEntitlementServer`. `purchases-appgrowstack` reads `GET /v1/entitlements/me` and sends Play purchases to `recordGooglePurchases` (`stack.purchases(...)`, `AppGrowStackEntitlementServer`).
- Kotlin: the remote screen bridge has `next(name)` and `openOffer()` for steps of a campaign `flow` (`ScreenFlowStep`, `ScreenEffect.Next`, `ScreenEffect.OpenOffer`), and session recordings keep the parameters of the catalog version 15 events.
- Kotlin: `Paywall` (`screens-core`) opens a paywall from a placement name: `paywall.register("onboarding_end") { openApp() }` or `paywall.present(…)` (`PaywallOutcome`: `Entitled`, `Purchased`, `Restored`, `Closed`, `Skipped`), plus `presentationResult` (`PaywallPreview`) and `reportClosed`. A campaign's `paywall.gate: "purchase"` makes it hard: no close button and back does nothing unless a follow-up would show (`close_button: "if_follow_up"`), the feature runs only after a purchase, restore or entitlement, and the paywall closes as soon as the entitlement arrives. A follow-up opens over the original and the original comes back after it. A campaign `flow` moves between steps (`ScreenFlow`, `ScreenFlowRules`): `next(name)` steps, a modal step stacks, `back` returns, and an offer step opens a timed window. When no campaign or bundle can be read, a placement with `fallback_gate: "purchase"` shows a minimal paywall (`Paywall.minimal`, `MinimalPaywall`). It follows the shared tables `paywall/gate` and `paywall/flow`.
- Kotlin: offer windows (`OfferWindows`, `OfferWindowRules`, `OfferWindowServer`, `OfferWindowStorage`). A window starts on the device and is kept locally, then sent to the server (`PUT /v1/pricing/offer-windows/:offer`), read back (`GET`), marked used when a matching purchase is made in it (`POST …/use`) and cleared for testers (`DELETE`). A window that could not be sent is sent on the next `sync`. The screen's `context` gets `offer` (`ScreenOffer`: `id`, `state`, `ends_at`) and `closable: false` when the native close button is hidden, and the offer step sells the store offer of the offer (`PurchaseOption.PlayOffer`). It follows the shared table `paywall/offer-window`.
- Kotlin: the screen gets the intro price and whether the person can use it. `has_intro_offer` is true only when the store says the person is eligible, and `intro_offer` is still sent so a screen can show the price.
- Kotlin: `screens-appgrowstack` has `stack.paywall(screens, engine, entitlements, …)`, `stack.offerWindows(engine)`, `AppGrowStackOfferWindowServer` and the bundled file `appgrowstack-campaigns.json` (`BundledPaywallFile`: the signed set and its bundles) used when the set cannot be fetched. `screens-android` has `MinimalPaywallHost`, and `RemoteScreenHost` shows the stacked screens and hides the close button of a screen that cannot be closed.
- Kotlin: `flow-cli` has the `paywall` store (`launch`, `open`, `sync`, `purchased`) for the shared flow table `flows/paywall`.
- Kotlin: the debug menu. `debug-core` has `DebugMenu` with the item ids and order shared with Swift (`DebugItems`), who sees which group and how it opens (`DebugVisibility`, the shared table `debug/visibility`), the clock offset (`DebugClock`, the shared table `debug/clock`), saved overrides that are not read where overrides are not shown (`DebugOverrides`, `FileDebugStorage`), the app's resets and scenarios (`DebugReset`, `DebugScenario`), simulated purchases, the `/app/debug`, `/app/preview/` and `/app/owner-claim/` links, and the export (`DebugExport`). `debug-compose` has `DebugMenuHost` (menu, banner, shake), `DebugMenuScreen` and `Modifier.debugMenuTrigger` (7 taps). `debug-appgrowstack` connects it (`stack.debugMenu(...)`, `entitlementOverriding`, `purchaseSimulating`, `envelopeDebug`, `tracking`, `debugServer`, `AppGrowStackDebugLaunch`, `CampaignEngineDebugging`).
- Kotlin: `stack.clock` is an `AppGrowStackClock` whose offset moves every part that reads it; `AppGrowStack.forgetFirstSeen`, `forgetLocalState` and `pinExperiments`. `EntitlementResolver` and `stack.purchases(...)` take `simulating: PurchaseSimulating`. `CampaignEngine` has `resetState(parts)`, `loadResult`, `fetchedAt` and `etag`. `AnalyticsBatchSink` takes `debug: () -> EnvelopeDebug?` and sends events made while overriding in their own batch with `context.debug` (`overrides`, `clock_offset_s`).
- Kotlin: the debug menu shows the paywall. `stack.debugMenu(…, paywall = { paywall })` connects `Paywall` and its `OfferWindows` to the menu: `PaywallDebugging` (each campaign's gate and last outcome, the steps of a flow, the gate traces from `Paywall.traces`, why a placement would show with the current values, and showing a placement, a campaign step or a screen through `Paywall.presentUnconditionally`) and `OfferWindowsDebugging` (each window's state, start, end and whether it was sent; reset clears it on the device, or also on the server for testers). Offer windows read `stack.clock`, so moving the menu's clock moves them too. `screens-appgrowstack` has `CampaignSet.screenDecision(campaign, step)` and `screenDecisionFor(screen)`.
- `flow-cli` has the `debug` store (`launch`, `open`, `override_entitlement`, `simulate`, `clock`, `purchase`, `answer`, `reset`) for the shared flow tables `flows/debug`.

## [0.25.1] - 2026-12-19

### Fixed

- iOS and Kotlin: session recordings keep the parameters of every event in the common catalog. The list the recorder used had only the first 22 events, so `screen_failed` (`reason`), `screen_shown`, `screen_closed`, `paywall_declined`, `sdk_start`, `app_updated`, `link_opened` and the other later events were kept with their name only. The list now matches `swift/Schema/common/common.yaml`, and a test fails when they differ.

## [0.25.0] - 2026-12-19

### Changed

- Breaking: the common catalog (version 14) gives `onboarding_completed` the required `steps` (the number of steps passed) and the optional `flow`, and adds the optional `flow` to `onboarding_step`. `flow` is a token of up to 64 characters that changes whenever the order of the screens changes; an app that builds the order from a config parameter sends the config set version it read (`c17`). `onboarding_completed` is sent once per person when they move forward past the last step of a flow, and not when they close or skip it. Apps that generate code from a catalog that includes `common` must pass `steps` to `onboardingCompleted`.

## [0.24.0] - 2026-12-14

### Changed

- Breaking (iOS): `AttributionRequest`, `Attribution`, `AttributionReporter`, `CampaignEngine` and `CampaignDecisionInput` take new parameters (`pastedURL`, `destination`, `deviceFacts`). Code that calls these initializers with every argument must add the new ones. `Attribution.MatchedBy` has the new case `pastedURL`, so an exhaustive `switch` needs it.

### Added

- iOS and Kotlin: deep links into the app. `AppLinks` reads the app's `links/routes.json` (`AppRoutesFile`, `AppRoutes`), opens `https://<domain>/app/<path>?c=<code>` and `<scheme>://app/<path>` with `handle(url:)` through the handlers given to `register(route:handler:)`, keeps a route whose `needs` (`onboarded`, `signed_in`, `premium`) are not there yet in `pendingDestination` until `markReady(_:)`, and opens the start screen for a route this version does not know. It sends `link_opened` with `kind` `app` or `deferred`, `code`, `route` and `unknown_route`. `AppRoutes` also builds link URLs (`url(for:code:)`) and fills link previews (`preview(for:override:)`); `match`, `build` and `preview` follow the shared table `links/routes.json`.
- iOS: starting from the link after install. `AppLinks.canOfferPaste` says whether the clipboard holds a web URL on the first launch without reading it; `LinkPasteButton` is the system paste button that reads it only on the person's tap and sends the `/app/` URL as `pasted_url` (`AttributionRequest.pastedURL`). `AttributionReporter` holds the first answer for the paste (`holdForPaste()`, `notePastedURL(_:)`, `releasePaste()`, up to `defaultPasteHold`). New events `link_paste_offered` and `link_paste_tapped` (`matched`).
- iOS and Kotlin: `Attribution.destination` and `matched_by` `pasted_url`. `AppLinks.deliver(_:)` opens the destination once.
- iOS and Kotlin: link values for campaigns. `AppLinks.facts` gives `acq_channel`, `acq_kind`, `acq_campaign`, `acq_matched_by`, `acq_route`, `last_link_channel`, `last_link_route` and `days_since_link_open`; they are SDK facts (`CampaignRegistry.sdkFacts`) read from the new `CampaignEngine(deviceFacts:)` and `CampaignDecisionInput.deviceFacts`. On iOS `AppGrowStackSetup.links(routes:track:)` makes the `AppLinks` that shares the attribution reporter and receives its destination, `AppLinks.campaignFacts` maps the values, and `AppGrowStackEventTap` passes `link_opened` with `kind` `app` or `deferred` to the campaigns.
- Android: `links-android` with `PlayInstallReferrerSource`, the default `InstallReferrerSource` over Google Play's Install Referrer library.

## [0.23.0] - 2026-12-14

### Added

- Media: images, Lottie files, videos and sounds by a logical name, changed without an app update. iOS `MediaCore`, `MediaSwiftUI` (`MediaImage(name:)`) and `MediaAppGrowStack` (`stack.startMedia`); Android `media-core`, `media-compose` (`MediaImage(name = …)`) and `media-appgrowstack`. The catalog is read with its ETag and the `AppGrowStack-Country` answer header and used from the next launch; the file for this device is picked by appearance (8), group (4), country (2) and language (1), then AVIF or WebP at the display width; `prefetch` keys are downloaded after the catalog; files are kept by SHA-256 up to 200 MB; premium files use signed URLs from `POST /v1/media/private-urls` with the user token. When nothing fits, the bundled `media_<name>` image is shown and `media_failed` is recorded once per key, reason and catalog version in a launch. Lottie, video and sound return the local file for the app's own player.

## [0.22.1] - 2026-12-14

### Fixed

- Android: `RemoteScreens.register` and `registerAfter` without `tappedAt` now hold the screen and wait for its page (up to the 1.5 s ready timeout) before presenting it, as `CampaignRuntime.register` does on iOS. Before, the page was opened cold when the sheet came up and had only 300 ms to send `ready`, so a 1 MB paywall fell back to the app's own screen with `campaign_presented(render: fallback, fallback_reason: not_ready)` almost every time. A call with `tappedAt` still presents at once.

## [0.22.0] - 2026-12-14

### Added

- iOS: screens after an event. A `screen` campaign whose `placements` is `["on_event"]` has `triggers` and is decided with the events, in the set's order, together with `review_ask` and `survey`; one campaign wins per event. A set reads it only with `triggers`, `app_version`, `limits`, `priority`, `starts_at` and `ends_at`, and only when `on_event` is its one placement (otherwise `rejected:invalid`). The chosen screen goes to the new `CampaignEngine.presentScreen`, which `CampaignRuntime` sets, and opens at `on_event` through the remote screen host; `CampaignRuntime.present(_:)` shows a `CampaignScreenChoice` the same way. With no bundle on the device it records `screen_failed(bundle_missing)` and shows nothing. A screen given by `{ "param": … }` that is not in the set skips the campaign as `screen_missing`.
- iOS: counts on the device. A trigger can have `count` (`eq`, `gte` or `lte`, with `within_days` up to 90) and an audience can read `event_count` and `days_since_event`. The engine keeps, per event and `where`, the days (90), the total, the first and the last time in `CampaignHistory.counts`, and drops a key 30 days after the set stopped naming it. A count the device cannot know yet skips the campaign as `count_not_ready`, and `campaign_skipped(count_not_ready)` is recorded once per campaign.
- iOS: `delay_seconds` (0 to 30) on a trigger. The engine waits that long after the decision; a new `screen_viewed` screen or going to the background drops the campaign and records `campaign_skipped(moved_on)`. A recheck after a busy wait reads the time as now + delay + busy. `AppGrowStackEventTap` passes `screen_viewed` to the campaigns (not to `stack.activity`).
- iOS: `session_started` (`cold`, `session_number`, `minutes_since_last`) at launch and when the app comes back after 30 minutes or more in the background. The engine watches the app on iOS; `CampaignEngine.enteredBackground()` and `enteredForeground()` do it by hand. `CampaignEngine.sessionNumber`, `CampaignStoredState.sessionNumber` and `backgroundedAt` keep the count. A new visit starts `max_per_session` again. Common catalog version 13 adds `session_started` and the skip reasons `count_not_ready`, `moved_on` and `screen_missing`.
- iOS: `policy.min_minutes_between` (`CampaignPolicy.minMinutesBetween`, 10 by default) with `CampaignHistory.lastPopupAt`. A full screen, sheet, modal, paywall or overlay banner that is shown sets the time; the offer after a declined paywall counts from the popup before that paywall.
- iOS: banners over the app. A banner with `presentation: "overlay"` slides in at the top of the window without blocking the screen under it and closes itself after `dismiss.after_seconds` (3 to 10, 6 by default). Closing by time records neither `screen_closed` nor `campaign_dismissed` and does not start `after_dismiss_days`. New: `RemoteScreenPresentation.overlay`, `RemoteScreenSpec.dismissAfterSeconds`, `isOverlay` and `isInline`, `CampaignScreen.dismissAfterSeconds` and `isPopup`.
- iOS: `CampaignScreenChoice.trigger` (the placement by default; the trigger's id for a screen after an event), used as `trigger` in `campaign_shown`, `campaign_presented` and how the screen ended. `CampaignDecision.Selection` gets `delaySeconds` and `screen`; `CampaignDecision` gets `notReadyReported`.
- Kotlin: `screen` campaigns with `placements: ["on_event"]` read `triggers` and are decided with the `review_ask` and `survey` campaigns when their event arrives. After the trigger's `delay_seconds` (0 to 30) the engine calls `CampaignEngine.screenOpener("on_event", props)`, which `remoteScreens(engine, …)` sets, and `place("on_event")` gives the picked screen once. A changed `screen_viewed` screen or a trip to the background during the delay records `campaign_skipped(moved_on)`; a parameter naming no screen of the set records `campaign_skipped(screen_missing)`.
- Kotlin: device counts. A trigger's `count` (`eq`, `gte` or `lte`, `within_days` 1 to 90) and the audience's `event_count` and `days_since_event` read counts kept per event and `where` in `CampaignHistory.counts` (`CampaignCounts`, 90 days by the device's date). A count that cannot answer yet gives `count_not_ready`, recorded as `campaign_skipped(count_not_ready)` once per campaign.
- Kotlin: `CampaignEngine.enterForeground()` and `enterBackground()`. The engine records and decides `session_started` (`cold`, `session_number`, `minutes_since_last`) at launch and after 30 minutes or more in the background, and keeps `sessionNumber` and `lastBackgroundAt` in `CampaignStoredState`.
- Kotlin: the set's `policy.min_minutes_between` (default 10, `CampaignPolicy.minMinutesBetween`) gives `limited:min_minutes_between`. `CampaignHistory.lastPopupAt` is written when an SDK-opened campaign or a full screen, sheet, modal or paywall is shown.
- Android: `RemoteScreens` registers `on_event` itself. A `banner` with `presentation: "overlay"` shows as a strip over the top that leaves the screen below usable and closes after `dismiss.after_seconds` (3 to 10, default 6, `ScreenBundleRef.dismissAfterSeconds`). Closing by time (`ScreenRun.expire()`, `ScreenInput.Expire`) records neither `screen_closed` nor `campaign_dismissed` and does not start `after_dismiss_days`.

### Changed

- Breaking (Swift): `CampaignOutcome` gets `countNotReady`, `screenMissing`, `movedOn` and `CampaignOutcome.Limit.minMinutesBetween`; `CampaignSkipReason` gets `countNotReady`, `movedOn` and `screenMissing`. An exhaustive `switch` on them needs the new cases.
- iOS: `decideScreen` holds back the placements the SDK opens (`after_decline`, `after_abandon`, `after_fail`, `after_survey`) by `max_per_session`, `max_per_day` and `min_minutes_between`. Placements the person opens are still not held back, and showing them no longer counts toward `max_per_session` and `max_per_day`.
- iOS: a stale set marks only the campaigns that are not of type `screen` as `stale`, like the core.
- Breaking (Kotlin): `ScreenDecider.shown(decision)` is `shown(decision, placement)`, and `CampaignEngine.screenShown(campaign, exposed)` is `screenShown(campaign, placement, popup, exposed)`.
- Breaking (Kotlin): `CampaignCondition` has a new case `Count`, and `CampaignSkipReason` has `COUNT_NOT_READY`, `MOVED_ON` and `SCREEN_MISSING`; an exhaustive `when` needs the new branches.
- Kotlin: `max_per_session`, `max_per_day` and `min_minutes_between` also stop the placements the SDK opens (`after_decline`, `after_abandon`, `after_fail`, `after_survey`, `on_event`), and a screen shown there counts toward them. After a decline the gap is counted from the popup before the declined paywall.
- Kotlin: `CampaignRules.recheck` keeps the trigger it picked instead of matching the event again, like the reference rules.

## [0.21.1] - 2026-12-13

### Fixed

- iOS and Android: the native close button of a remote screen stays visible on dark and light pages. iOS draws a white `xmark` on a 36 pt black circle at 35% opacity inside the 44 pt tap area, like Android; the old gray `xmark.circle.fill` all but vanished on a dark header. Android's tap area grows from 36 dp to 48 dp with the same 36 dp circle in the same place.

## [0.21.0] - 2026-12-13

### Added

- iOS: `SetupAppGrowStack` with `AppGrowStackSetup`, one value for the wiring every app wrote by hand. It makes the stack from `Info.plist`'s `APPGROWSTACK_PUBLIC_KEY` (only a key that starts with `pk_`), the session record with its recording and live view, and the attribution reporter. `tap` (`AppGrowStackEventTap`) passes the app's events to the campaigns, `stack.activity` and the session record, and leaves out the SDK's own events. `campaignRecord(_:)` turns a `CampaignEvent` into a `CampaignAnalyticsEvent` and remembers `campaign_shown` in `stack.activity`; `remoteScreenRecord(_:)` does the same for `RemoteScreenEvent` with `RemoteScreenAnalyticsEvent`. `start()` starts the recording and the attribution once; `refresh()` and `noteOpenedURL(_:)` pass on to the reporter
- iOS: `AppGrowStack.publicKey(bundle:)` and `AppGrowStack.installedAt()`. Swift `stack.attributionReporter()` and Kotlin `stack.attributionReporter(storage, installReferrer)` make the reporter with the stack's install id, version and first-seen date, and return `nil` on sandbox builds
- iOS and Android: the SDK sends the decline signal for every paywall and opens the follow-up placement itself (ADR 0078, decision 5). A remote paywall closed without a purchase records `paywall_declined` (`placement`, `campaign`, `screen`, `plan_selected`, `seconds`, `via`) and opens `after_decline` with those props as the signal; after a cancelled purchase sheet it records `paywall_purchase_abandoned` and opens `after_abandon`; after a failed purchase `paywall_purchase_failed` and `after_fail`. The app's own paywall reports its close with Swift `CampaignRuntime.paywallClosed(_:source:)` (`CampaignPaywallClose`) and Kotlin `RemoteScreens.paywallClosed(close, facts, source, onResult)` (`ScreenPaywallClose`). A follow-up placement does not open another one. `register` (Swift) and `onResult` (Kotlin) give `purchased` when the follow-up sold. The app no longer opens `after_decline` or `after_abandon` itself.
- iOS and Android: the SDK counts the declines on the device (Swift `CampaignEngine.paywallDeclines`, Kotlin `CampaignEngine.paywallDeclines`) and gives the count to a screen that lists the fact `paywall_declines`. The app no longer counts paywall closes.
- iOS and Android: a page can send `track("plan_selected")`, and the decline signal carries `plan_selected = true`.
- Common catalog version 12: `campaign_eligible` declares `propensity` (number) and `policy_version` (count), so they arrive as numbers when an app sends the props as text; `paywall_declined` gets an optional `via`.

### Changed

- Breaking (Kotlin): `AppGrowStack(storage:)` has no default. Pass `FileAppGrowStackStorage(context.filesDir)`. The default was `MemoryAppGrowStackStorage`, so an app that left it out got a new device id, first-seen date and person on every launch (iOS keeps them in `UserDefaults` by default).
- Kotlin: `AppGrowStack(clock:)` defaults to `Clock.systemDefaultZone()` instead of UTC. Campaigns and config read days and hours from `stack.clock.zone`, so an app that left it out counted days in UTC.
- Breaking: `analytics-gen.py` rejects unknown keys under `swift:`. `swift.descriptions` and `swift.module` are gone; they had no effect on the generated Swift. Remove them from the app's `analytics.yaml` when updating.
- The generated TypeScript catalog has no header comment. Generated Swift is found by its content, not by a header.
- The repository has no comments in any tracked source: app-release's shared `tools/strip-comments/run.sh --check` covers Swift, Kotlin, Python, shell, SQL and TypeScript (YAML and XML are not checked). Script usage moved from docstrings to `USAGE` strings.
- iOS: `AppGrowStack(firstSeenAt:)` defaults to `AppGrowStack.installedAt()`, so a person who used the app before the stack was added is not counted as new
- Swift: `CampaignScreenPresenting` gets `lastPaywallClose` (default `nil`); `RemoteScreenHost` fills it. Kotlin: `ScreenDecider` gets `declined(signal)` and `declines` (defaults do nothing); `RemoteScreens` registers `after_decline`, `after_abandon`, `after_fail` and `after_survey` when the app did not.
- The generated `common-catalog.generated.ts` for app-growth no longer starts with two comment lines.

## [0.20.4] - 2026-12-13

### Fixed

- iOS: MetricKit's crash reports (`MXCrashDiagnostic`) are sent as diagnostics of kind `crash` with their call stack tree. `meta` carries `exceptionType`, `exceptionCode`, `signal`, `terminationReason`, `exceptionName` and `exceptionClassName` (from `exceptionReason`). The exception message is not sent. Before, crash reports were only used to mark the previous session as `crashed`, so a crash's cause could not be read anywhere. `SessionDiagnosticType` (`.hang`, `.cpuException`, `.launch`, `.crash`) is new, with `SessionDiagnostic.type` and `SessionDiagnosticDraft.type` and inits that take it; `kind` stays for the three older kinds, so `SessionDiagnostic.Kind` gets no new case and an exhaustive `switch` on it keeps compiling. `SessionRules.crashMeta(...)` is new.
- iOS: `SessionCapture(sessions:)` sends diagnostics without a `diagnostics:` outbox when the sessions' sink is also a `SessionDiagnosticSink`. `AppGrowStackSessionSink` (`stack.sessionSink()`) is one now, so apps that only pass `stack.sessionSink()` send hang, CPU exception, slow launch and crash diagnostics after updating. Before, no app passed the outbox and nothing was sent.
- Android: the previous run's crash is sent as a diagnostic of kind `crash`. A Java or Kotlin crash is written by the uncaught exception handler (exception class, root cause class and up to 64 frames of the root cause; no message) and sent at the next launch. On Android 11 and later, `ApplicationExitInfo` adds ANRs (the main thread's frames from the ANR trace) and native crashes (the signal). `meta.exit` is `crash`, `crash_native` or `anr`. Each exit is sent once. New in `sessions-core`: `SessionDiagnostic`, `SessionDiagnosticKind`, `SessionDiagnosticSink`, `SessionDiagnosticOutbox`, `SessionCrashReport`, `SessionCrashRules`, `SessionCrashStore`, `AppSessions.crashReport(error)`, `AppSessions.crashDiagnostic(report)` and `SessionSink.diagnosticSink()` (default `null`). In `sessions-appgrowstack`: `AppGrowStackDiagnosticSink` and `stack.sessionDiagnosticSink()`; `AppGrowStackSessionSink.diagnosticSink()` returns one, and `SessionCapture.install` uses it without any change in the app.
- app-growth accepts kind `crash` once its matching change is deployed. Before that the server answers 400 and the SDK drops the report.

## [0.20.3] - 2026-12-13

### Fixed

- iOS: `campaign_dismissed` of a remote screen carries how the screen was closed (`swipe_down`, `close_button`, or `secondary` for a button on the page). It was always `close_button`, so it disagreed with `paywall_closed`. `CampaignScreenPresenting` gets `lastCloseHow` (default `nil`); `RemoteScreenHost` fills it, and `CampaignEngine.screenFinished(_:closedBy:)` takes it. `screenFinished(_:purchased:)` stays.
- Android: closing a remote screen records `campaign_dismissed` (with `via`) or `campaign_action_completed`, as iOS does. It recorded neither before. `ScreenDecider.closed(decision, placement, how)` is the new hook; the old `closed(campaign, purchased)` is still called by its default. `CampaignEngine.screenClosed(campaign, setVersion, placement, dismissal)` records the event.
- iOS and Android: a remote paywall that is open when the app goes to the background records `paywall_backgrounded` with `open_s`, so a person who left the app on the paywall is no longer recorded as if nothing happened.
- iOS and Android: a screen campaign's `signal_where` is read. Before, it was ignored, so a campaign on `after_decline` meant for one paywall also opened after the onboarding paywall was closed. The app passes the signal's props when it opens the placement: Swift `CampaignRuntime.register(_:source:signal:tappedAt:)` (and `CampaignEngine.decideScreen(placement:facts:signal:)`), Kotlin `RemoteScreens.registerAfter(placement, signal, …)` (and `ScreenDecider.decide(placement, signal)`, `CampaignEngine.place(placement, signal)`). A campaign with `signal_where` does not show without the props. app-growth sends such campaigns only to 0.20.3 and later.

## [0.20.2] - 2026-12-12

### Fixed

- iOS and Android: when a tapped remote screen falls back to the app's own screen because it was not ready (the bundle was not downloaded yet, or the held screen had failed), the SDK now prepares that screen in the background, so the next tap shows it as `prepared`. The tap itself still does not wait for a download.
- Android: a screen held ahead with `visible` fetches its bundle when it is not downloaded yet, instead of failing with `bundle_missing` until the next prefetch (the same as iOS 0.20.0). `RemoteScreens` takes `bundleSource`; `AppGrowStack.remoteScreens` passes `screenBundleSource()`.
- Android: `ScreenBundleStore.prefetch` downloads the bundles in parallel instead of one by one, so a new campaign set is ready sooner after launch.

### Added

- The paywall events of a remote screen (`paywall_shown`, `paywall_purchase_tapped`, `paywall_purchase_result`, `paywall_closed`) carry `placement`. An experiment's `rule.scope` in app-growth can count only the paywalls of its own placement.
- The common catalog has an optional `placement` (`CampaignPlacementName`) on those four events. An app that includes the common catalog regenerates its analytics code; existing calls keep compiling because the new argument defaults to `nil`.
- `app-growth.tag` is `contract/2026-12-12.2`.

## [0.20.1] - 2026-12-12

### Added

- Remote screens get each product's price as a number: `price_amount_micros` (the price times 1,000,000) and `currency_code` (ISO 4217). A screen uses them to show what 12 months of the monthly plan would cost next to the yearly plan. Swift: `RemoteScreenProduct.priceAmountMicros`, `currencyCode`, `with(priceAmountMicros:currencyCode:)` and `micros(_:)`; `RemoteScreenProduct.storeKit(_:packageID:passLength:)` fills them. Kotlin: `ScreenProduct(priceAmountMicros = …, currencyCode = …)`. With RevenueCat, take them from `StoreProduct.price` (Swift `price` and `currencyCode`, Kotlin `price.amountMicros` and `price.currencyCode`). A host that does not send them keeps working; the screen leaves the comparison out.

## [0.20.0] - 2026-12-12

### Breaking

- Swift: `ConfigAssignmentStore` has `pinnedInstallID`. `KeychainConfigAssignmentStore` keeps it in the keychain and `MemoryConfigAssignmentStore` takes it in `init(appTransactionID:pinnedInstallID:)`.

### Fixed

- iOS: the assignment unit no longer changes between launches. When `ConfigAssignment.resolve` cannot read the App Store transaction in time, it pins the install ID and keeps using it, so a later launch that can read the transaction does not move the person to another bucket. Before, the same person could be exposed to two variants (`install_id` on one launch, `app_transaction` on the next) and was not counted in the experiment.
- iOS: an inline card or banner whose bundle is not downloaded yet fetches that one bundle when it opens, instead of failing with `bundle_missing` until the view is created again. Screens held ahead with `visible` do the same. A screen opened by a tap does not wait for a download.
- iOS: `CampaignRuntime.register` without `tappedAt` (a placement opened by the app at launch or after an event, not by a tap) prepares the screen before presenting it, so it is shown as `prepared` instead of falling back with `not_ready` after 300 ms.

### Added

- Swift: `RemoteScreenBundles.storedOrFetched(sha256:)` and `fetchesMissing` on `RemoteScreenOpener.open(_:registeredAtMs:holding:waits:recordsFailures:fetchesMissing:surface:)`.

## [0.19.0] - 2026-12-11

### Breaking

- Swift: remote screens are part of the campaign SDK. `ScreensCore` is in `CampaignCore`, `ScreensWebKit` is `CampaignWebKit`, `ScreensTesting` is in `CampaignTesting` and `ScreensAppGrowStack` is in `CampaignAppGrowStack`. `ScreensSDK` is gone: bundle requests send `swift-app-campaign` in `AppGrowStack-Client`, and a screen's `min_host` is compared with `CampaignSDK.version` (`CampaignSDK.platform` is `ios`).
- Swift: `stack.campaignRuntime(campaigns:host:assignment:facts:storefront:)` replaces `stack.useRemoteScreens(campaigns:host:assignment:storefront:)`, and `stack.campaignPricing(assignment:storefront:)` gives the pricing alone.
- Swift: removed `AppGrowStackRemoteScreens`, `AppGrowStackScreenMapping` (now `CampaignScreenMapping` in `CampaignCore`), and from `AppGrowStackCore` `stack.register(placement:source:facts:tappedAt:factsMs:completion:)`, `stack.placementHandler`, `AppGrowStackPlacementBox`, `AppGrowStackPlacementHandler`, `AppGrowStackPlacementResult` (now `CampaignPlacementResult`), `AppGrowStackFact` (pass `RemoteScreenFact` through `runtime.facts`) and `AppGrowStackTap`.
- Swift: removed the launch argument `-AppGrowStackPreview`, `AppGrowStack.previewArgument` and `AppGrowStack.launchPreview(defaults:)`. Use a preview link.
- Kotlin: removed `AppGrowStack.preview(engine, raw)`. Use a preview link.

### Added

- Swift: `CampaignRuntime` (in `CampaignCore`) runs a `screen` campaign from the tap: `register(_:source:tappedAt:)`, `visible(_:source:)`, `hidden(_:)`, `refresh()`, `priceTier()` and `preview(_:)` (takes a `CampaignPreview`). The app gives facts by name with `runtime.facts.provide(_:_:)` (read at each decision) or `provide(_:cached:)` (read on `refresh()` and `facts.invalidate(_:)`, which also updates the held screens). The runtime measures the time spent reading the facts for `campaign_presented`. It shows screens through `CampaignScreenPresenting`, which `RemoteScreenHost` implements, and takes the person's pricing as `CampaignPricing`.
- Preview links on `sandbox` builds: `https://<your domain>/app/preview/<campaign>[=<screen>],experiment=<experiment>:<variant>` shows a campaign without its limits and puts the device in an experiment variant. Swift: `AppGrowStack.handlePreview(url:)`, `onPreview(_:)`, `previewLink` and `AppGrowStackPreviewLink` (`AppGrowStackCore`), `AppGrowStack.usePreview(_:)` (`ConfigAppGrowStack`). Kotlin: `AppGrowStack.handlePreview(url)`, `onPreview`, `previewLink` and `AppGrowStackPreviewLink` (`appgrowstack-core`), `AppGrowStack.usePreview(config)` (`config-appgrowstack`). `stack.campaignRuntime` (Swift) and `remoteScreens` (Kotlin) apply the campaigns.
- `ConfigPreview` and `RemoteConfigValues.preview` / `ConfigSession.preview` (Swift and Kotlin) force an experiment variant over rules, buckets, the schedule and the product-wide holdout. The variant is still exposed.
- Swift: `PreviewScreenOpening` and `PreviewAppGrowStack.opening(_:in:lang:)` / `opening(_:example:css:lang:)` open a catalog screen or a themed pattern with its example data through `RemoteScreenHost`, with the same setup as `RemoteScreenFixtureSetup`. `PreviewAppGrowStack` now depends on `CampaignWebKit`.
- Experiments with `"rotation": "weekly"` (Swift and Kotlin): everyone in the experiment's buckets sees the same variant, which changes each week from `starts_at` (`floor((now - starts_at) / 7 days)` modulo the number of variants, propensity 1). Swift: `ExperimentRotation` and `ExperimentAssignment.assign(…, rotation:now:…)`. Kotlin: `ExperimentRotation`, `RotationPeriod`, `ExperimentSpec.rotation` and `Experiment.assign(…, now)`. The config set's experiments read `rotation`.
- The iOS preview app (`apps/preview/ios`) pairs with a project by QR and opens its campaigns, screens and patterns with example data. It is shipped to TestFlight internal testing.

## [0.18.5] - 2026-12-10

### Added

- The common catalog is version 11. It adds three events the SDK sends when someone turns down a paywall: `paywall_declined` (closed without buying), `paywall_purchase_abandoned` (cancelled the purchase sheet) and `paywall_purchase_failed` (the purchase failed). They appear in the JSON and TypeScript catalogs only, not in the app's generated Swift.
- Swift: `PreviewCore` (the preview catalog, `PreviewScreenChoice`, `PreviewTheme`) and `PreviewAppGrowStack` (pairing by QR, the catalog, patterns and bundles, sandbox only, nothing measured) for the preview app.
- Swift: `RemoteScreenFixture`, `RemoteScreenFixtureSetup` and `RemoteScreenFixturePurchasing` in `ScreensCore` open a screen with example data.

## [0.18.4] - 2026-12-10

### Fixed

- iOS: when a tapped remote screen cannot be opened, each `screen_failed` with its reason (`no_products`, `bundle_missing`, `hash_mismatch`, `host_too_old`, or a page that did not load) is recorded before the app's own screen is shown, as on Android. Before, these were dropped and only `campaign_presented` with `render: fallback` was sent, so the reason could not be read. A screen held before the tap still records nothing until it is shown.

### Added

- Swift: `RemoteScreenOpener.open(_:registeredAtMs:holding:waits:recordsFailures:surface:)` takes `recordsFailures` (default `false`).

## [0.18.3] - 2026-12-10

### Fixed

- iOS and Android: when the system ends the web content process of a remote screen that is already shown (often while the app is in the background), the screen is taken down instead of staying blank. An inline card or banner collapses to no height, so no empty space is left where it was. A presented screen is dismissed and the app gets `skipped`, so it can show its own paywall. Before, the shown screen kept its frame with nothing drawn in it.

### Added

- Swift: `RemoteScreenRun.onGone` and `gone()`. `FakeRemoteScreenSurface.processEnded()` now calls `gone()`.
- Kotlin: `ScreenRun.onGone` and `gone()`. `FakeScreenSurface.isGone` and `processEnded()`.

## [0.18.2] - 2026-12-09

### Fixed

- iOS: a remote `paywall` screen opens full screen unless its `presentation` is `sheet`. It always opened as a page sheet before. `fullscreen` screens already followed `presentation`.

## [0.18.1] - 2026-12-07

### Fixed

- iOS: a held remote screen whose web content process was ended by the system (often while the app is in the background) is dropped and opened again, instead of being shown blank on the next tap. `RemoteScreenSurface.isGone` (default `false`) tells the host, as on Android.

## [0.18.0] - 2026-12-07

### Added

- iOS and Android: the web view of a remote screen is held per screen content, language and Offering (up to three) and is not thrown away after it is shown. Closing it pauses the page and sends `{push: "reset"}`; the next tap shows the same page again without loading. Another placement with the same screen uses the same page, and its `screen_shown` carries that placement, campaign, price tier and set version. New facts or prices go to the page as `{push: "update", context}` instead of a reload. The visible screens and then the most shown are kept; screens are dropped on low memory and when a new set changes their content.
- iOS and Android: the page's values are in `window.agsScreenContext` before its script runs, so the page draws prices on its first frame.
- iOS and Android: a tap opens the sheet at once. A page that is not `ready` within 300 ms after the sheet starts is closed and the app's own paywall is shown (`skipped`); the page stays held. `campaign_presented` has the new `fallback_reason` (`not_ready`, `failed` or `no_presenter`) when `render` is `fallback`.
- Swift: `AppGrowStackRemoteScreens.visible(_:source:facts:)`, `RemoteScreenHost.visible(_:source:facts:)`, `hold(_:)`, `visibleResolver`, `heldKeys`, `dropHeld()`, `dropStale(keeping:)`, the SwiftUI modifier `.remoteScreenVisible(_:source:facts:)`, `RemoteScreenHeld`, `RemoteScreenHeldKey`, `RemoteScreenHeldMiss`, `RemoteScreenFallbackReason`, `RemoteScreenHostInput.update` and `.reset`, `RemoteScreenHostPush`, `RemoteScreenRun.waitReady(untilMs:)`, `update(facts:products:)`, `reset()` and `RemoteScreenSurface.pause()`. `CampaignScreenPresented.FallbackReason`.
- Kotlin: `RemoteScreens.visible(placement, facts, source)`, `heldKeys`, `dropHeld()`, `dropStale(keeping)`, `awaitReady(presentation)` (called by `RemoteScreenHost`), `NOT_READY_WAIT_MILLIS`, the composable `RemoteScreenVisible(screens, placement, facts, source)`, `ScreenHeld`, `ScreenHeldKey`, `ScreenHeldMiss`, `ScreenFallbackReason`, `ScreenInput.Update` and `Reset`, `ScreenPush`, `ScreenStep.push`, `ScreenRun.waitReady(untilMs)`, `update(facts, products)`, `context()`, `isReady`, `isDone`, and `ScreenSurface.deliver(message)`, `pause()` and `isGone`. `ScreenPresented.fallbackReason` and `CampaignScreenPresented.FallbackReason`.
- Android: a held `ScreenWebView` keeps `RENDERER_PRIORITY_IMPORTANT` while it is not visible, and the SDK does not call `onPause` or `pauseTimers` on it, so the page keeps running off screen.

### Changed

- iOS and Android: the bridge no longer has the `context` method; a page that calls it gets `unknown_method`. Read `window.agsScreenContext` instead.
- iOS and Android: `ready_ms` in `screen_shown` and the ready time-out count from the last `reset` of the page.
- Kotlin: `ScreenPresentation` has `run` instead of `prepared`, and a tap with no `RemoteScreenHost` in the composition answers `skipped` at once. A screen whose products are still loading gets them as an `update` push.
- Android: a `ScreenWebView` needs the `DOCUMENT_START_SCRIPT` feature as well as `WEB_MESSAGE_LISTENER`; without it the screen falls back.

### Removed

- iOS and Android: `miss` no longer has `expired`; a held screen is not dropped by age.
- Swift: `prepare(_:source:facts:)`, `RemoteScreenHost.prepare(_:)`, `prepareResolver`, `preparedCount`, `dropPrepared()` and `dropPrepared(otherThan:)`, `.preparesRemoteScreen(_:source:facts:)`, `RemoteScreenPrepared`, `RemoteScreenPreparedKey` and `RemoteScreenPreparedMiss`.
- Kotlin: `RemoteScreens.prepare`, `preparedCount`, `dropPrepared()` and `dropPrepared(otherThan)`, `RemoteScreens.ready`, `ScreenPresentation.prepared`, the composable `PrepareRemoteScreen`, `ScreenPrepared`, `ScreenPreparedKey` and `ScreenPreparedMiss`.

## [0.17.0] - 2026-12-07

### Added

- iOS and Android: one `campaign_presented` for each `register` a `screen` campaign answers, with the screen, `render` (`prepared`, `opened` or `fallback`), `miss` (why no prepared screen was used: `none`, `key_mismatch`, `expired`, `evicted`, `stale_set`, `failed` or `not_prepared`) and the milliseconds from the tap to `register` (`register_ms`), the decision (`decide_ms`), the screen being ready (`ready_ms`), the sheet starting (`present_ms`) and the sheet being up (`presented_ms`), plus `facts_ms` from the app. The common catalog is version 9 and `screen_shown` has `prepared` in it.
- Swift: `stack.register(placement:source:facts:tappedAt:factsMs:completion:)` takes the `ContinuousClock.Instant` of the tap and the facts time; `AppGrowStackTap` carries them to the placement handler. `CampaignEngine.screenPresented(_:_:)` and `CampaignScreenPresented`. `RemoteScreenHost.present(_:registeredAtMs:presented:)` reports a `RemoteScreenPresented` once; `RemoteScreenRender`, `RemoteScreenPreparedMiss`, `RemoteScreenPrepared.Taken` and `RemoteScreenPrepared.failed(_:)`.
- Kotlin: `RemoteScreens.register(…, tappedAt: TimeMark?, factsMs: Long?, onResult)`, `RemoteScreens.ready`, `sheetStarted` and `sheetUp` (called by `RemoteScreenHost`), `ScreenDecider.presented`, `ScreenPresented`, `ScreenRender`, `ScreenPreparedMiss`, `ScreenPrepared.failed(placement)`, `CampaignEngine.screenPresented` and `CampaignScreenPresented`.

### Changed

- iOS: `paywall_shown` and `campaign_shown` are recorded when the sheet starts to come up instead of when it is up.
- Swift: `AppGrowStackPlacementHandler` gets an `AppGrowStackTap` before the completion, and `RemoteScreenPrepared.take` returns `Taken` (`item`, `miss`, `dropped`). Kotlin: `ScreenPrepared.Taken` has `miss`.

## [0.16.0] - 2026-12-07

### Added

- iOS and Android: a remote screen can be prepared before the tap. The campaign is peeked without recording `campaign_eligible` or counting anything (Swift: `CampaignEngine.peekScreen(placement:facts:)`; Kotlin: `CampaignEngine.peek(placement)` and `ScreenDecider.peek(placement)`), and the chosen screen is loaded off screen up to `ready` with its CSS animations paused. A later tap with the same screen, Offering, price tier, facts, source and set version shows it at once and starts the animations; anything else drops it and loads as before. One per placement and two in all are kept; they are dropped after three minutes, on a memory warning and on a new set. Swift: `AppGrowStackRemoteScreens.prepare(_:source:facts:)`, `RemoteScreenHost.prepare(_:)` and `prepare(_:source:facts:)`, `RemoteScreenHost.prepareResolver`, `dropPrepared()`, the SwiftUI modifier `.preparesRemoteScreen(_:source:facts:)`, `RemoteScreenPrepared` and `RemoteScreenPreparedKey`. Kotlin: `RemoteScreens.prepare(placement, facts, source)`, `RemoteScreens.surfaces` (set by `RemoteScreenHost`), `dropPrepared()`, the composable `PrepareRemoteScreen(screens, placement, facts, source)`, `ScreenPrepared` and `ScreenPreparedKey`.
- Nothing a prepared screen records is sent until it is shown: `screen_shown`, `screen_failed` and `screen_action` are kept and sent when it is shown, and dropped with it. `screen_shown` has the new `prepared` (boolean); for a prepared screen `ready_ms` counts from `register` to the prepared screen being taken, and the steps done before `register` are `0`. `screen_closed.seconds` and `paywall_closed.open_s` count from when it was shown. The page cannot play haptics, open URLs or run app actions while it is hidden.

### Changed

- iOS: the storefront country is read once per `refresh()` instead of on every placement.
- Kotlin: `ScreenTimings` has the new `prepared` property and `ScreenSurface` the new `resume()` (empty by default).

## [0.15.0] - 2026-12-07

### Changed

- iOS and Android: a remote `paywall` screen is no longer opened when no product of its offering could be loaded. The screen records `screen_failed` with the new reason `no_products` and the next screen in its `fallback` chain is tried, ending in the app's own paywall. Inline screens still open without asking for products. The common catalog is version 8.
- Swift: `RemoteScreenFailure` has the new case `noProducts`; Kotlin: `ScreenFailure` has `NO_PRODUCTS`. A `switch` over every case needs the new one.

## [0.14.1] - 2026-12-07

### Added

- iOS and Android: the campaign engine records `campaigns_loaded` (`set_version`, `result`, `age_seconds`) when it reads the campaign set. `result` is `fetched`, `not_modified`, `cached` or `none`. It is recorded on the first read of each launch and again only when the version or the result changes, so a run of `304` responses for the same version is recorded once. The common catalog is version 7.

## [0.14.0] - 2026-12-06

### Added

- A build environment axis decided in one place. Swift: the new leaf module `AppEnvironment` (`AppEnvironment.current`, `AppEnvironment.refresh()` checking `AppTransaction`, and the pure `AppEnvironment.resolve(…)`). Kotlin: `environment-core` (`AppEnvironment`, `AppEnvironment.resolve(debuggable, playTest, installer)`) and `environment-android` (`AppEnvironment.current(context, playTest)`). The value is `production` or `sandbox`, with one of ten reasons; only `app_store` and `play_store` are `production`.
- Every AppGrowStack request carries `AppGrowStack-Environment: <value>/<reason>`. The analytics envelope and the session device carry `environment` and `environment_reason`.
- Campaign preview on `sandbox` builds: a listed campaign is shown without its limits, audience, holdout, the product-wide holdout and priority, and `campaign=screen` swaps the screen for one in the set. Swift: `CampaignPreview`, `CampaignEngine.preview`, the launch argument `-AppGrowStackPreview <campaign>[=<screen>][,…]` read by `useRemoteScreens`, and `AppGrowStackRemoteScreens.preview(_:)`. Kotlin: `CampaignPreview`, `CampaignEngine.preview` and `AppGrowStack.preview(engine, raw)`.

### Changed

- The build channel comes from `AppEnvironment`. Apps no longer pass it. Swift: `BuildChannel` is removed; `AppGrowStackApp.current(environment:)`, `EnvelopeContext.current(environment:)`, `SupportContext.current(environment:)` and `SessionDeviceInfo.current(environment:)` default to `AppEnvironment.current`, and `AppGrowStackApp.Channel` and `SupportContext.Channel` are removed. Kotlin: `AnalyticsChannel`, `AppGrowStackApp.Channel` and `SupportContext.Channel` are removed; `EnvelopeContext`, `AppGrowStackApp`, `SupportContext.current` and `SessionDeviceInfo` take an `AppEnvironment`.
- `AppGrowStackEnvironment` is renamed `AppGrowStackServer`, and `AppGrowStack(environment:)` is now `AppGrowStack(server:)`, in Swift and Kotlin.

## [0.13.2] - 2026-12-06

### Added

- Kotlin: `notifications-firebase` gets the device's Firebase Cloud Messaging token for `NotificationRegistration`. `FirebasePush.token()` reads the token, `FirebasePush.install(context, registration, PushChannel(name), smallIcon, open)` makes the `push` channel and hands new tokens to `didReceiveToken`, and `FirebasePushService` shows a push that arrives while the app is open, with its `data` (`send_id`, `route`) as extras of the intent it opens.

### Changed

- Kotlin: `NotificationCodec.json(registration)` adds `"platform": "android"`, so the app's server can register the token with notify as an FCM token instead of an APNs token.

## [0.13.1] - 2026-12-06

### Fixed

- iOS and Android: an inline remote screen (`RemoteScreenSlot`) no longer scrolls inside its frame. The web view does not scroll or bounce, and the frame follows the height of the page as it changes (images, fonts, a new width), within the placement's height range.
- iOS: a presented remote screen waits until the screen it opens over has finished presenting or dismissing, so opening a paywall right after closing one no longer fails or leaves the host unable to present again. If the system refuses the presentation, `present` returns `skipped` and the app can show its own screen.
- iOS: closing a presented remote screen dismisses it from the screen that presented it, so a screen the app opened on top of it is closed too. The close button stops taking taps once the screen is closing, and a paywall or full screen opened as a sheet shows the grabber only when it can be swiped down.

## [0.13.0] - 2026-12-06

### Added

- The native close button of a remote screen follows the screen's `close` in the set (`start`: top left in left-to-right languages and top right in right-to-left ones such as Arabic and Hebrew; `end`: the other side). The side is read from the screen's language. Without `close` it stays at the top right, as before. Swift: `RemoteScreenSpec.close`, `RemoteScreenClose.corner(_:lang:)` and `RemoteScreenRun.closeCorner`; `CampaignScreen.close`. Kotlin: `ScreenBundleRef.close`, `ScreenClose.corner(close, lang)` and `RemoteScreens.closeCorner(plan)`; `CampaignScreenBundle.close`.
- The set's `placement_offerings` (placement → RevenueCat Offering) is read. A placement listed there sells that Offering instead of the person's price tier, and its paywall carries no `price_tier`. Swift: `CampaignSet.placementOfferings`; the Offering reaches `RemoteScreenPurchasing.products(offering:)` and `purchase(packageID:offering:)`. Kotlin: `CampaignSet.placementOfferings`; the Offering reaches `ScreenStore.products(offering)` and `purchase(product, offering)`.
- Products handed to a screen carry `price_per_day` and, for a pass that does not renew, `period: "pass"` with `pass_length` (`unit`, `count`). Swift: `RemoteScreenProduct.pricePerDay`, `.pass`, `passLength` (`RemoteScreenPassLength`); `RemoteScreenProduct.storeKit(_:packageID:passLength:)` fills the price per day and takes the length of a non-renewing product. Kotlin: `ScreenProduct.pricePerDay`, `ScreenProduct.PASS`, `passLength` (`ScreenPassLength`) and `ScreenProduct.pricePerDay(micros, currencyCode, days)`. A pass is recorded as `product: "pass"` in `paywall_*`.

### Changed

- Kotlin: `ScreenStore.purchase(product)` is now `purchase(product, offering)`, so the app buys from the Offering the screen showed.

### Fixed

- Swift: a second `purchase` from a remote screen while one is running no longer buys again; it gets the same answer and `paywall_purchase_result` is recorded once, as in Kotlin.

## [0.12.8] - 2026-12-06

### Changed

- `source` of the remote screens' `paywall_*` records is now what opened the paywall (the catalog's `PaywallSource`), not the placement. Swift: `stack.register(placement:source:facts:completion:)`, `RemoteScreenRequest(source:)` and `RemoteScreenPlan.source`; the placement handler gets `(placement, source, facts, completion)`. Kotlin: `RemoteScreens.register(placement, facts, source)`, `open(placement, facts, source)` and `ScreenPlan.source`. Without a source the placement is used, as before.
- `paywall_shown.nth` comes from the app's count. Swift: `RemoteScreenHost(paywallCount:)`, `RemoteScreenOpener(paywallCount:)` and `stack.remoteScreenHost(paywallCount:)`; `RemoteScreenPaywallRecorder.shown(at:nth:)`. Kotlin: `RemoteScreens(paywallCount = …)` and `remoteScreens(paywallCount = …)`; `ScreenSession(paywallNth = { … })`. Without it each launch counts from 1, and only paywalls that appear are counted.

### Fixed

- Swift: `paywall_shown` from a remote screen carries `nth`, as the common catalog and Kotlin do.
- Kotlin: `paywall_purchase_result` from a remote screen carries `sheet_s` (seconds from the tap to the result), as Swift does, and `paywall_closed.open_s` after a purchase counts up to the result, not the tap.
- Swift and Kotlin read one fixture of the expected paywall records (`swift/Tests/Parity` and `kotlin/testdata/parity`), and `scripts/tests` checks both copies are the same and follow the common catalog.

## [0.12.7] - 2026-12-06

### Added

- Kotlin: `notifications-core`, `notifications-android` and `notifications-appgrowstack`. `NotificationRegistration` registers the push token for the signed-in account through the app's `send` and unregisters it on `signOut()`, as on iOS. `AndroidNotificationPermission` asks for `POST_NOTIFICATIONS`. `AlarmLocalNotifications` schedules local notifications with `replace(list)` and arms them again after a reboot. `NotificationOpens` (`stack.notificationOpens(store)`) reports opened pushes to `POST /v1/notify/opened` and keeps the failed ones. `FileRegistrationStore` and `FilePendingOpenStore` keep their state in files.
- Kotlin: `review-core` and `review-android`. `ReviewRequests` with `PlayReviewPrompt` shows Google Play's in-app review one at a time; `WriteReviewLink` opens the Play page. `CampaignAction.requestReview { … }` is the `request_review` action of the `review_ask` template, which decides when to ask.
- Kotlin: `analytics-core` with `AnalyticsBatchSink`, the same envelope, endpoint rules, batching (100 events, 64 KB, 500 kept, 60 seconds apart) and keeping of failed batches as iOS. Events are kept in a file.
- Kotlin: `FileAppGrowStackStorage` keeps the first-seen date, device id, person and segments in a file, written atomically.

### Changed

- Swift: `AppConfig` in `ConfigCore` is now `RemoteConfigValues`, so it no longer clashes with an app's own `AppConfig` type. `RemoteConfigValues.current`, `stack.startConfig(…)` and `CampaignParams.config()` use the new name. There is no alias; replace `AppConfig` (and `ConfigCore.AppConfig`) with `RemoteConfigValues`.
- Kotlin: `AppConfig` in `config-core` is now `RemoteConfigValues`, and `LocalAppConfig` in `config-compose` is now `LocalRemoteConfigValues`, the same name as Swift. There is no alias.
- Kotlin: `RemoteScreens` returns `register` results and runs `onAction` on the main thread (`callbacks`, `Dispatchers.Main` by default), so the app can update the UI from them. `ScreenStep.previous` gives the phase before the step.

### Fixed

- Kotlin: a second `purchase` from a remote screen while one is running no longer buys again; it gets the same answer and `paywall_purchase_result` is recorded once. Bridge messages are handled one at a time, so events of one message no longer mix with another's.
- `scripts/strip-comments.py` reads a Kotlin raw string that ends with four or more quotes (`""""`).

## [0.12.6] - 2026-12-06

### Added

- A paywall or full screen can open as a sheet. A screen in the set with `"presentation": "sheet"` opens on iOS as a large page sheet (rounded top corners, a grabber, the screen behind showing at the top) and on Android as a fully expanded `ModalBottomSheet`, both with the native close button. Swiping down closes it as `dismiss.swipe` says. Without the field, or with `"full"`, it opens full screen as before. `RemoteScreenSpec.presentation` and `presentsAsSheet` (Swift), `ScreenBundleRef.presentation` (`ScreenPresentationStyle`) and `presentsAsSheet` (Kotlin), and `presentation` on `CampaignScreen` and `CampaignScreenBundle` carry it.

## [0.12.5] - 2026-12-05

### Added

- The owner link marks the device it is opened on. The link is `https://<your domain>/app/owner-claim/<token>`; the app receives it as a universal link (iOS) or App Link (Android) and passes it to `stack.claimOwner(url)`, which sends the token once in `AppGrowStack-Owner-Claim` and returns `true` when the server took it. `AppGrowStack.ownerClaimToken(in:)` (Swift) and `AppGrowStackOwnerClaim.token(url)` (Kotlin) tell an owner link from the app's own links. The owner no longer needs to be on the same network.
- iOS: MetricKit's hang (`MXHangDiagnostic`), CPU exception (`MXCPUExceptionDiagnostic`) and slow launch (`MXAppLaunchDiagnostic`) diagnostics go to the server with their call stack trees. `SessionCapture(sessions:store:diagnostics:)` takes a `SessionDiagnosticOutbox`, which keeps up to 20 on the device for 7 days and sends them at launch and when the app goes to the back through a `SessionDiagnosticSink` (`stack.sessionDiagnosticSink()`, `POST /v1/sessions/diagnostics`). A tree over 200 KB keeps the attributed thread only, then none (`SessionRules.trimStack(_:maxBytes:)`).
- iOS: a hang report is matched to its session. `AppSessions` keeps its last 20 hangs (`SessionStoredState.recentHangs`) and `AppSessions.diagnostic(_:id:appBinary:)` takes the one that started in the report's period with the nearest length (`SessionRules.matchHang(_:from:to:durationMs:)`), giving `session_id` and `hang_t`. `SessionsTesting` adds `RecordingDiagnosticSink`.

## [0.12.4] - 2026-12-05

### Fixed

- Android: remote screens load the fonts and videos inlined in the bundle. The page policy allows `data:` (and `blob:` for images and media) for `font-src`, `media-src` and `img-src`, the same as iOS and the bundle builder. Nothing outside the bundle can be loaded.

## [0.12.3] - 2026-12-05

### Fixed

- iOS: session replay reuses the glass areas of the last system snapshot for up to 10 seconds (was 3), while the glass stays in place. At the usual pace of a frame every 2 seconds, half the frames took the system snapshot; now about one in five does.

## [0.12.2] - 2026-12-05

### Fixed

- iOS: session replay shows Liquid Glass (the iOS 26 tab bar, glass buttons) as on screen. The layer drawing cannot copy glass, so its icons came out white and the bar vanished on light screens. A frame with glass on screen now takes the system snapshot, and the next frames reuse its glass areas over the layer drawing while the glass stays in place, for up to 3 seconds. Blur and other backdrop effects that are not glass are still left out.

## [0.12.1] - 2026-12-05

### Fixed

- An inline remote screen slot (Swift `RemoteScreenSlot`, Kotlin `RemoteScreenSlot`) loads its screen once. A load restarted while the first was still running, or after the screen was shown, no longer opens a second screen and records `screen_shown` twice.
- iOS: session replay takes a frame in about a fifth of the main thread time (release build on the simulator, p50 72 ms to 15 ms). It draws the layer tree once and leaves out layers outside the screen or scrolled out of view, shadows, and glass, blur and other backdrop effects. It keeps small copies of the images on a screen between frames. Screens with web, video or Metal content still use the system snapshot. `SessionReplayRenderer` and `SessionReplayRendererChoice` are gone, and a new screen is no longer drawn twice to compare.

## [0.12.0] - 2026-12-05

### Added

- Experiments in one core. Swift: `ExperimentCore`. Kotlin: `experiment-core`. It holds the hash, layer buckets (`hash32("<project>:<id>:<layer>:layer")`, 1000 buckets), the variant, propensity, the campaign holdout and the global holdout, with `Assignment` and `AssignmentSource`. Config, campaigns and session sampling use it.
- Config experiments live in the set's `experiments` (layer, `buckets`, `when`, `app_version`, 2 to 4 variants with the values they change, `price_test`). A rule wins over an experiment; the global holdout gets the first variant.
- Config types `text` (per language) and `color` (light and dark, `ConfigColor`): `AppConfig.text` and `AppConfig.color`. Keys may have up to four dotted parts (`paywall.cta`).
- `AppConfig.expose(key, surface)` records `experiment_exposed` (`experiment`, `variant`, `layer`, `key`, `set_version`, `propensity`, `policy_version`, `assignment_source`, `surface`) once per experiment per launch. Swift: `AppConfig.current` holds the config the app installed; `stack.startConfig(…)` makes and installs it.
- Swift: `ConfigSwiftUI` with `Text(param:default:)`, `Color(param:default:)` and `.exposesParam(_:)`. Kotlin: `config-compose` with `LocalAppConfig`, `ParamText(param, default)`, `paramText(key, default)` and `paramColor(key, default)`. They record the exposure when shown.
- A campaign's `show.values` and a `screen` campaign's `screen` may be `{ "param": "<key>" }`, read from the config (Swift: `CampaignEngine(params:)` and `CampaignParams.config()`; Kotlin: `config.campaignParams()`). The keys a campaign used record `experiment_exposed` with `surface: screen` when it is shown.
- The price experiment: the segments answer's `price_experiment` (Swift `stack.priceExperiment`, Kotlin `Membership.priceExperiment`). A paywall showing the person's price tier records `experiment_exposed` with `key: pricing.tier`, `surface: price` (Swift `stack.exposePriceTier()`, Kotlin `priceExposure(setVersion)` through `remoteScreens(config = …)`).
- A product passed to a remote screen carries `intro_offer`: the introductory price, `period`, `period_count`, `cycles`, `payment_mode` (`free_trial`, `pay_up_front`, `pay_as_you_go`) and `renewal_price`. `has_intro_offer` still says whether this person can use it. Swift: `RemoteScreenIntroOffer`, `RemoteScreenProduct.introOffer`, `RemoteScreenIntroOffer(storeKit:)` and `RemoteScreenProduct.storeKit(_:packageID:)`. Kotlin: `ScreenIntroOffer`, `ScreenProduct.introOffer` and `ScreenIntroOffer.fromPricingPhases` (`ScreenPricingPhase`).
- A yearly product passed to a remote screen can carry `commitment`: the monthly plan with a 12-month commitment of the same subscription (App Store, iOS 26.4 and later), with the `package_id` to buy, the monthly `price`, `period` (`month`), `installments` and `total_price`. Swift: `RemoteScreenCommitment` and `RemoteScreenProduct.commitment` (`with(commitment:)`). Kotlin: `ScreenCommitment` and `ScreenProduct.commitment`.
- Notices: a list people can read later, an unread badge on a bell, and an important notice shown once at launch. Swift: `NoticesCore` (`AppNotices`, `Notice`, `NoticeFeed`, `NoticeSource`, `NoticeStore`, `NoticeEvents`, `NoticeRoute`), `NoticesSwiftUI` (`NoticeBell`, `NoticeBadge`, `NoticeList`, `NoticeRow`, `NoticeDetail`, `ImportantNoticeCard`, `NoticeTheme`, `.importantNoticeCard(_:onLink:)`, `.noticeDetail(_:onLink:)`) and `NoticesAppGrowStack` (`stack.noticeSource()`). Kotlin: `notices-core`, `notices-compose` and `notices-appgrowstack` with the same names. Read state lives on the server (`GET /v1/notices`, `POST /v1/notices/read`).
- The person the server decided. `AppGrowStack.adopt(identity)` keeps `AppGrowStackIdentity` (`person_id`, `merged`) in the storage, and `person` returns it from then on in place of the install id, so the holdout side and the variant stay with the person after a reinstall or on a second device once the person signs in. A value that is not a person id is ignored. The sign-in session carries it as `AuthSession.person` (Kotlin `Session.person`), filled by app-auth 0.7.0's `onSessionIssued`.
- Remote screens keep one warm web view per kind of slot: one for presented screens (paywall, fullscreen, sheet, modal) and one for inline cards and banners, so a card no longer takes the web view the next paywall would use. `RemoteScreenSpares` (Swift) and `ScreenSpares` (Kotlin) hold the rule.
- The common catalog (version 6) has `notice_shown`, `notice_opened`, `notice_link_tapped` and `experiment_exposed` (`sent_by: sdk`).

### Changed

- Reading a config value records nothing. `config_exposed` is gone; call `expose` when the value is on screen.
- A config flag has only `type`, `default` and `rules`; the per-flag `experiment` is gone. `ConfigAssignment` and its source are `Assignment` and `AssignmentSource` in the experiment core. Swift: `stack.configContext` moved to `AppGrowStackCore`.
- Campaigns have no `variants` and the set has no `allocations`. A `screen` campaign has one `screen`. Campaign events, `screen_shown` and the screen bridge's `context` carry no `variant` or `assignment_source`. Kotlin: `ScreenDecider.shown` takes the `ScreenDecision.Show` and returns the events to record before `screen_shown`; `ScreenDecision.Show` has `params` in place of `variant`.
- `AppGrowStackStorage` has `personID` (Kotlin `personId`). A storage of the app's own must keep it.
- `LaunchSlot.whatsNew` is `LaunchSlot.notice`: an important notice's card takes the slot. The common catalog's `ScreenName` value `whats_new` is `notices`, and `ReviewMomentName` `after_whats_new` is `after_notice`.
- Swift: `RemoteScreenPurchasing.products(offering:)` and `purchase(packageID:offering:)` take `String?`. With no offering for the price tier, the app's default offering gives the plans.
- Cards and banners open without asking the store for prices; only presented screens wait for the offering. Inline slots load the page at the slot's width; presented screens load at the window size. Kotlin: `ScreenWebViews.take` takes the screen kind, the insets and the size in pixels.
- Android: the screen web view fills its parent from the start, so a full screen paywall no longer leaves its bottom half empty.
- iOS: the warm web views start their web content process when they are made. `RemoteScreenSlot` runs its task while it has no content, so a home card appears.
- Session replay paces its frames in one place, `SessionReplayPace` (Swift and Kotlin). While the app is in front it takes a frame every 2 seconds even when nothing happens (a `same` frame without an image when the screen did not change), and 0.3 seconds after a screen change, a tap or the end of a scroll. It slows down, up to 8 seconds, when taking frames costs more than 3% of the main thread or the upload passes 600 KB a minute. Kotlin: `SessionReplayShots` takes `Gaps` in place of an interval, and the config has `replayGaps` in place of `replayFrameIntervalMs`.
- Session replay keeps the recording mode and the `upload_token` from any batch answer for that session, not only the first one. Swift: `onUploadToken` is `onReplayAnswer(sessionID, mode, token)`. A recorded session uploads on a metered network up to 3 MB a day. A 404 drops the session's segments like a 403. The rules are `SessionRules.replayUploadStep` and `replayUploadAnswer` (Kotlin `SessionReplayUploadRules`).
- A campaign's holdout is a range in a layer. Campaigns and screen campaigns need `layer` (`^[a-z0-9_-]{1,40}$`) and `holdout` as `[from, to)` of the layer's 1000 buckets (width up to 500) or `null`. The side is the layer bucket `hash32("<project>:<assignment id>:<layer>:layer")`, counted with the experiment assignment id as config does, or the person id when there is none; `propensity` is the width ÷ 1000. The global holdout is `[0, 50)` in layer `global`. Config experiment layers take `-` too. Swift: pass the id with `CampaignEngine(assignmentID:)` (for example `{ AppConfig.current?.session.assignment.id }`); `ConfigSession.assignment` is public; `ExperimentHoldout.side` returns the bucket and side. Kotlin: `Experiment.holdoutSide` and `globalHoldoutSide` return `HoldoutSide` (`ExperimentSide`); the campaign reads the id from the context's `assignmentId`.

### Removed

- Swift: `CampaignEngine(assignment:)`, `CampaignAssignment`, `CampaignVariant`, `CampaignHash` and `ConfigVariant`. Kotlin: `CampaignVariant`, `CampaignAllocation`, `CampaignScreenVariant`, `campaign.Experiment`, `ConfigExperiment` and `SessionRules.hash32`. The holdout-only formulas: Swift `ExperimentHoldout.unit/key`, `GlobalHoldout.isHeldOut/unit/key/share` and the `:holdout` and `:global_holdout` hashes; Kotlin `Experiment.holdout`, `globalHoldout`, `holdoutKey`, `globalHoldoutKey`, `unit`, `GLOBAL_HOLDOUT` and `HoldoutPick`.
- `WhatsNewUI` (`WhatsNewCard`, `WhatsNewImageView`, `WhatsNewLabels`), `WhatsNewCardContent` and `WhatsNewImage` in `AppLaunchCore`, and `CampaignTemplate.WhatsNew`. Write what is new as an important notice of kind `feature`. The campaign type `whats_new` (Swift `CampaignType.whatsNew`, Kotlin `CampaignType.WHATS_NEW`) and the events `whats_new_shown` and `whats_new_closed` are gone.

## [0.11.0] - 2026-12-05

### Added

- Sign-in. Swift: `Authentication`, `AuthenticationSession`, `AuthenticationUI`, `AuthenticationApple`, `AuthenticationGoogle`, `AuthenticationFirebase` (from swift-authentication 12.1.2 and swift-authentication-firebase 2.1.1, same API). Kotlin: `auth-core` and `auth-android` (package `com.appgrowstack.auth`). `SessionManager.signInWith(session)` switches to a session received another way. A name that does not resolve is `AuthError.Offline`.
- `sdk_start` event with `sdk` and `ms`: how long `AppGrowStack` took to start. Sent once when the screens connector is made. `AppGrowStack.startMs` holds the value.
- `screen_shown` has `prepare_ms`, `webview_ms`, `page_ms`, `bridge_ms` and `warm`, the same in Swift and Kotlin. Each `_ms` counts from the `register` call; a step that did not happen is `null`.
- The common catalog (version 4) has `screen_shown`, `screen_action`, `screen_closed`, `screen_failed` and `sdk_start` (`sent_by: sdk`), so the app's receiver takes them and passes them to appgrowstack.
- A campaign of type `screen` may have one variant: it is shown to everyone outside the holdout, with no experiment.

### Changed

- Swift reads campaigns of type `screen` from the set's `screen_campaigns`, as Kotlin does. A campaign of type `screen` in `campaigns`, or another type in `screen_campaigns`, is rejected as `invalid`. Events no longer decide campaigns of type `screen`.
- `screen_action` carries `screen`, `action` and the track props side by side (the envelope does not nest). It had `name` and a nested `props`. A track prop named `screen` or `action` is refused with `bad_track`.
- `screen_shown.ready_ms` counts from the `register` call in both languages.
- Swift: the screen loading, the 1.5 second timeout and the fallback chain are in `RemoteScreenOpener` and `RemoteScreenRun` (ScreensCore). `RemoteScreenSession`, `RemoteScreenBundles.bundle(sha256:)` and `storedHash(of:)` are gone; use `stored(sha256:)`, which reads and hashes the bundle off the main actor. `RemoteScreenSelection.choose` takes `stored:` (`RemoteScreenStoredHash`).
- Kotlin: the loading loop is `RemoteScreens.load`, which returns a `ScreenRun`. `ScreenPlan.products` is a `Deferred`, so the page loads while the prices load; `context` waits for them. `ScreenPlan.startedAt` is `registeredAtMs`. `RemoteScreens.elapsed` is gone. `ScreenWebViews.take` takes the insets.
- Kotlin: `SessionMarks.Kind` and `SessionMarks.Placed` moved to sessions-core as `SessionViewMarkKind` and `SessionMarkBoard.Placed`, and `SessionMarks.masks` returns `SessionRect`.

## [0.10.0]

### Changed

- The SDK is one package per language with one version. Swift: `https://github.com/appgrowstack/swift-app-sdk` with every product. Kotlin: `com.github.appgrowstack.kotlin-app-sdk:<module>` with every module. The per-feature packages and their versions are gone; replace each of them with the product or module of the same name.
- The connectors no longer use SwiftPM traits. Add the connector product you use.
- Every `version` constant reports the SDK version.
