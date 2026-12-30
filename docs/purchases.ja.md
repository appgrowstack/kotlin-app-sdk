# 購入

購入・復元と「この人はPremiumか」の答えを1か所で持つ。アプリはストアの結果の読み替えも、自分のPremiumのフラグも持たない。

[English](purchases.md)

## できること

- **購入の約束は1つ。** `StorePurchasing`は`offering(id)`・`purchase(pkg, option)`・`restore()`・`currentTransactions()`・`transactionUpdates()`・`storeEntitlement()`を持つ。`purchases-play`（`PlayBillingPurchasing`・既定）はGoogle Play Billingを直に使い、`purchases-revenuecat`（`RevenueCatPurchasing`）はRevenueCatで買う。アプリはどちらか1つを選ぶ
- **売る物は組から読む。** `PurchaseCatalog`はマニフェストの`paywall`の部分。名前の付いたOfferingごとに、packageの`id`・`plan`・App Storeの商品・Playの商品と基本プランを持つ。RevenueCatのOfferingとpackageも同じ名前を使う
- **Playのオファー。** 購読は`PurchaseOption.PlayOffer(tag)`のタグのオファーで買う。無ければ基本プランに付いたタグの無いオファーのうち一番安い物、それも無ければ基本プランで買う。購入にはinstall_idを`obfuscatedAccountId`として付け、すぐに承認する。購入の途中の2回目の購入は、画面を出さずに`Cancelled`を返す
- **RevenueCatは指定のOfferingだけを読む。** 無ければ`ProductNotFound`にし、今のOfferingに落とさない
- **Premiumの答えは1つ。** `EntitlementResolver`は`Entitlement`（`isPremium`・`state`・`productId`・`plan`・`expiresAt`・`willRenew`・`source`（`STORE`・`GRANT`・`OVERRIDE`・`LOCAL`）・`grant`・`checkedAt`）を返す。サーバーの答えを正とし、15分のあいだ手元に保存する。サーバーに届かない時は保存した答えをその期限まで使い、ストアだけの答えがPremiumならPremiumにする（`LOCAL`）。ストアがPremiumと答えた時と、期限の残っている保存した答え（サーバーかアプリの権利）がPremiumの時は、それを最初の答えにし、サーバーの答えで直す。保存した答えが返金なら、先にサーバーに聞く。Premiumでなかった人が買った時は、購入を送る前にPremiumにし、`start(scope)`の後の`purchase`はその時に返る。`refresh()`は送り終わるまで待つ。購入の前から通信が続いていた時は、`purchase`はその通信を待つ。Google Playを読めない時は、前に読めた答えを使い続ける。アプリを起動し直しても同じ。終えるのは、読めて購入が無かった時、終わったか返金されたとサーバーが後から答えた時、人が替わった時
- **自分のサーバーを使う。** `EntitlementServer`に要るのは`read()`と`send()`だけ。`send()`は`EntitlementSending`を返す。中身は、答え・届かなかった購入（`unsent`）・サーバーが後でと答えた購入と理由（`postponed`）・断られた購入（`rejected`）。アプリにサインインがあるなら`person`も渡す（サインインしていなければ`null`）。`send()`には、その購入をした人が渡る。`asked`には、人がアプリの中で買った物と復元した物が渡る。別の人から移すのはこれだけにする。`refreshing`には残りの購入が渡る。まだ人の決まっていない物だけをその人の物にし、ほかは移さずに答える。サーバーが人を統合するなら`mergedPeople(from)`も渡し、渡されたIDのうち今の人に統合された物を返す。`read()`の答えに端末の購入が入らない時は、`readsPurchases`で`false`を返す。ほかの所でも権利を読むなら`latest`と`changes`を渡すと、読み直さずにその答えを使う
- **購入はサーバーに送る。** 購入と復元をサーバーに送り、その答えで保存した答えを書き換える。Playの購入は`POST /v1/entitlements/google/purchases`に20件ずつ送る。送れなかった購入は溜め、次の起動・前面に戻った時・読み直しで再送する。サーバーは1件ごとに答える。断られた物は理由と一緒に`onRejected`に渡し、復元するまで送らない。ただし、アプリかSDKのバージョンが変わった時は、買った人の購入として1回だけ再送する。理由が`purchase_gone`か`test_store`の物は再送しない。サインインした人が替わっても同じ。1つの購入を伝えるのは1回だけ。支払いの途中などで、サーバーが後でと答えた物は残し、アプリを開くたびに1回送る。1つのリクエストが失敗しても残りは送り、失敗した分だけを残す。通信できない時は全部を残す
- **復元はサーバーに聞く。** 一覧から外した商品も含めて、Googleアカウントの購入を全部送る。答えがPremiumなら`Restored`、送れない物が残った時と、サーバーがGoogle Playに届かなかった時は`Failed(Network)`を返す。サーバーがほかの理由で後でと答えた購入があっても、失敗にはしない
- **期間のある買い切りは終わる。** マニフェストの`paywall`で、パスごとに`pass_length`（`{ "unit": "day", "count": 30 }`）を書く。購入の時刻からその長さが過ぎると終わる。前のパスが終わる前に買ったパスは、前のパスの終わりから始まる。長さを書いていないパスはPremiumにしない。`PlayBillingPurchasing`は、終わったパスをもう一度買う前に消費する。そのパスを見たサーバーの答えも、Premiumでないと言う時だけ消費する。有効なパスは、期限まで買い足せない
- **使い切りの商品。** 席のように何度でも買う商品は、マニフェストで`plan`を`consumable`にする。買ってもPremiumにならず、ペイウォールにも出ない。自分の画面で`offering(id)`を読み、`EntitlementResolver`の`purchase(pkg)`で売る。`PlayBillingPurchasing`が消費するのは、サーバーが購入を受け取った後だけ。送れなかった購入は端末に残し、次の起動・前面に戻った時・同じ商品をもう一度買う前に送る。Google Playはそれまで同じ商品を売らないので、サーバーに届かない間の`purchase`は`AlreadyOwned`を返す。同じ端末を使った別の人の購入が残っている時も同じで、その購入は買った人の分としてだけ送り、復元でも移さない。この時は、前の購入を処理中だと画面で伝える。`forget()`を呼んだ後は、残っている購入をその時の人の分として送る。サーバーが断った購入は消費せずに残し、アプリの次のバージョンでもう一度送る。ストアが取り消した購入（`purchase_gone`）と、サーバーが受け取らないテストの購入（`test_store`）は消費する。アプリのサーバーは、RPC `purchases`で購入を1件ずつ数える。買った`StoreTransaction`の`originalId`が、そこの`original_transaction_id`になる。`purchase`は、送り終わるか送れなかった後に返る。`RevenueCatPurchasing`では、RevenueCatが自分で消費する
- **年額の月払い。** 分割払いの基本プランには`commitment`が入る。1回の値段・回数・合計を持つ。分割払いの無い`12mo_commitment`は売らない
- **パスはデバッグのビルドで確認する。** 長さの無いパスが一覧にあると、`Purchasing.playBilling`はアプリを止める。`Purchasing.revenueCat`は、Androidのパスが1つでもあれば止める。RevenueCatはパスの終わりを返さないから。止まった時の文に商品の名前が出る。リリースのビルドは止めない
- **購読は1つだけ。** 購読を買う前に、`PlayBillingPurchasing`は今のGoogleアカウントの購読を読む。一時停止中の物と、支払いの失敗で止まっている物も読む。その中に一覧の商品か`retiredSubscriptions`の商品があれば、置き換える形で買う。読めなければ買わない。長いプランへの変更はすぐに払い、残りの日数を新しい期間に足す（`CHARGE_FULL_PRICE`）。同じ長さか短いプランへの変更は、次の更新から払う（`WITHOUT_PRORATION`）。止まっている購読からの変更と、前払いのプランはすぐに払う。期限の前に同じプランを買い直した時は置き換えにせず、Google Playは次の更新まで請求しない。Playは持っている基本プランを返さないので、SDKが購入の時に端末に保存する。分からない時は、新しいプランの代金をすぐに払う形にしない
- **置き換えない物。** Playは今のGoogleアカウントの購読だけを返すので、別のアカウントの購読は続く。一覧にも`retiredSubscriptions`にも無い商品の購読も続く。購読の商品を売るのをやめたら、`Purchasing.playBilling(context, activity, retiredSubscriptions = setOf("old_product"))`のように渡す。買い切りとパスを買っても、購読は終わらない。1つの商品の中で分割払いから分割払いの無いプランに変える事は、Playが断る。分割払いは別の商品にする
- **支払いの失敗を伝える。** アプリが前面に来た時に、Google Playの案内を出す。支払いの失敗と、同意の要る値上げを伝える物で、出るのは1日に1回まで。アプリのコードは要らない。支払いが直ると、購入をサーバーに再送する。購入の途中には出さず、購入の結果も変えない
- **開いたままで期限が来た時。** `start(scope)`の後は、答えの期限と猶予の終わりにストアとサーバーを読み直す。新しい答えが届くまでPremiumのままにする。購読の更新がまだ届いていなければ、期限の30秒後にもう一度読んでから決める。それまでは`foreground()`・`refresh()`・取引の後もPremiumのままにする。そこで終わり、まだ更新がありうる時は、15分後に1回だけ読み直す。返金・人の替わり・起動した時の最初の答えは待たない。期限が過ぎたままの答えが続く間は、15分に1回だけ読む。`start(scope)`の`Job`を取り消すと、予約も消える
- **猶予。** Google Playは自分の猶予が終わるまで購入を残す。サーバーの答えの期限（`grace_until`）も使う。`grace`は、新しい答えを読めない時に、購読を`grace_until`（無ければ`expiresAt`）の後もその長さだけPremiumにする（`GRACE`）。渡さなければ3日。更新の日に圏外の人も、Premiumのままになる。終わったという答えはすぐに信じる。Google Playは端末に返金を知らせないので、圏外で猶予の間に返金された時は、次にサーバーが答えた時に終わる。更新しない購読とパスに猶予は無い
- **アプリだけが知る権利。** `app`は、家族から来る権利のように、アプリのサーバーの権利を足す。サーバーとストアのどちらもPremiumでない時だけ読み、15分のあいだ保存する。`Unavailable`の時は前の答えをその期限まで使う。結果は`source`が`GRANT`、`grant.kind`が`APP`になる
- **人が替わった時。** 購入はGoogleアカウントの物なので、ストアへのログインは無く、購入と復元の前の確認も無い。スタックの人が替わると（`stack.adopt(...)`か`stack.forgetPerson()`）、サーバーに聞く前に、前の人のPremiumを終える。端末のストアがPremiumと答える時は続ける。その上で、前の人の保存した答えを消し、このGoogleアカウントの購入をもう一度送り、新しい人の権利を読む。リクエストには、スタックの人を`AppGrowStack-Person`として付ける（`adopt`したID。`forgetPerson()`の後は`none`）。人の決まった購入が別の人に移るのは、その人がアプリの中で復元するか買った時だけ。起動・前面に戻った時・サインインでは移らない。だから、1つのGoogleアカウントを2人で使っていても、購入の人は入れ替わらない。サインインした別の人も、この端末ではPremiumになる。送った購入でサーバーが答えるため。アプリのサーバーとその人のほかの端末では、復元するまでPremiumにならない。サインインの無いアプリを入れ直した時も同じ。サインアウト中の復元は、後からサインインした人の復元にはしない。`start(scope)`を呼んであれば自動で行う。次の画面で答えを待つ時は`foreground()`を呼ぶ。アプリのセッションを先に切り替える。`EntitlementResolver`を自分で作る時は`personChanged()`を呼ぶ。人がサインインしている間に送れなかった購入は、同じ人が戻るまで待ち、ほかの人の購入としては送らない。ほかの人に移すのは、その人に統合されたとサーバーが答えた時だけ。`adopt(...)`に渡すidentityの`mergedFrom`が、統合された人のID。ほかにも待っている人がいれば、起動した時とidentityを受けた後に`POST /v1/people/me/merges`で聞く。サーバーが統合を答えられるのは、統合から30日まで
- **起動した時。** サインインのあるアプリは、起動した時に誰もサインインしていなければ`stack.forgetPerson()`を呼ぶ。リクエストに人か`none`が付いていると、サーバーを読むだけでは端末の購入が答えに入らない事がある。そこで、答えが15分より古くなったら、読むだけでなく購入をもう一度送る。この送信には`AppGrowStack-Purchase-Refresh: 1`を付ける。サーバーは送った購入で答え、購入を今の人から動かさない。まだ人の決まっていない購入は、今の人の物になる。インストールとサインインの後の最初の送信・購読の更新・後から届いた購入も含めて、どの送信にも付ける。付けないのは、人がアプリの中で買った物と復元した物だけ。それが送れなかった時は、アプリを起動し直した後もヘッダーの無いリクエストで再送する
- **サインインしていない間の購入。** 端末に残し、次にサインインした人の購入として送る。送るのは、今のGoogleアカウントの物と言える時だけ。Google Playが今返す購入は送る。返さなくなった購読は送らない。サーバーの答えで期限が分かっていれば、期限の後に端末からも消す。パスは期限が過ぎてから消費し、その後はGoogle Playが返さない。だから、期限の過ぎたパスは返らなくても送る。期限の前のパス・買い切り・サーバーが有効と答えた購読をGoogle Playが返さない時は、アカウントが替わったと見る。その時は、返らない期限の前のパスをすぐに端末から消す。期限の過ぎたパスは端末に残し、次の人にも、サインアウト中にも送らない。返らなくなった購入のどれかをGoogle Playがまた返したら、送る。端末に残したほかの購入をGoogle Playが返している間は、同じアカウントと見て、期限の過ぎたパスも送る。その代わり、期限の前に返金されたパスは、買った人の購入の記録に入らない事がある。購読の返金やプランの変更の後に、期限の過ぎたパスを送らないままになる事もある。期限の過ぎたパスだけではPremiumにならないが、その上に買い足したパスの期限が早くなる事がある。期限の分からない購読では、アカウントが替わったと決めない
- **ストアなしで試す。** `purchases-testing`に`FakePurchasing`・`FakeEntitlementServer`・`FakeAppEntitlement`・`StorePurchasingConformance`がある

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

猶予とアプリの権利を使う時。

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

自分で作った`StorePurchasing`も、SDKの実装と同じ決まりで確認できる。画面を出した事・請求した事・承認した事・置き換えた事を`script.record`に書く。守れていない決まりの名前が返る。

```kotlin
val conformance = StorePurchasingConformance(PurchaseStore.PLAY_STORE) { script -> MyPurchasing(script) }
assertEquals(emptyList(), conformance.violations())
```

## API

| 型 | すること |
|---|---|
| `StorePurchasing` | ストアの約束。`purchase`は`PurchaseOutcome`（`Purchased(transaction)`・`Cancelled`・`Pending`・`Failed(failure)`）を返す。`storeEntitlement()`と`currentTransactions()`は、ストアを読めなかった時に`PurchaseFailure`を投げる。`null`と空の一覧は「購入が無い」の意味。`finish(transaction)`は、サーバーが使い切りの商品の購入を受け取った後に呼ばれる。そこで消費する |
| `Purchasing` | `PurchasingContext`（install_id・時計・売る物）から実装を作る。`Purchasing.playBilling(context, activity, retiredSubscriptions)`・`Purchasing.revenueCat(context, apiKey, activity)`・`Purchasing.fake(fake)` |
| `PurchaseOffering`・`PurchasePackage`・`PurchaseIntroOffer`・`PurchaseCommitment` | ストアが売る物。packageは`id`・`productId`・`plan`・`price`・`priceAmountMicros`・`currencyCode`・`period`・`introOffer`・`introEligible`・`commitment`・`basePlan`・`displayName`（ストアの名前）・`prepaid`（更新しないGoogle Playのプラン）を持つ。無料の期間の後に割引の期間があるオファーでは、割引が`introOffer.next`に入る |
| `PurchaseFailure` | `StoreUnavailable`・`ProductNotFound`・`NotAllowed`・`Network`・`Verification`・`AlreadyOwned`・`Store(code)` |
| `RestoreOutcome` | `Restored(transactions)`・`NothingToRestore`・`Failed(failure)` |
| `StoreTransaction`・`StoreEntitlement` | ストアの購入（Playでは`originalId`と`signed`が購入のトークン）と、ストアだけで決めたPremiumの答え |
| `PurchaseCatalog` | 組のOffering。`of(json)`・`plan(productId, basePlan)`（商品に複数のプランがあり、基本プランが分からない時は`null`）・`passLength(productId)`・`end(productId, basePlan, purchasedAt, expiresAt)` |
| `EntitlementResolver` | `current`・`updates`・`ready(timeout)`・`start(scope)`・`foreground()`・`refresh(force)`・`record(transactions)`・`purchase(pkg, option)`・`restore()`・`personChanged()`・`forget()`。`forget()`は保存した答えと送れなかった購入を消し、`current`と`updates`を最初の答えが出る前に戻す。通信の途中でもすぐに戻す。次の答えは`foreground()`で読む |
| `EntitlementRules` | 1つの答えの決め方。ほかのOSと同じ判定の表を通る |
| `EntitlementOverriding` | 何よりも先に使うテスト用の上書き（`PREMIUM`・`FREE`・`EXPIRED`）を渡す |
| `EntitlementStore`、`EntitlementRecord` | 1つの`record`を1回でまとめて保存する。中身は、サーバーの答え・ストアの前の答え・アプリの権利・送れなかった購入・前に送った物・誰の購入か（`ownership`）。`FileEntitlementStore`・`MemoryEntitlementStore` |
| `AppGrowStackEntitlementServer`・`stack.purchases(...)`（`purchases-appgrowstack`） | スタックのinstall_idと時計で、`stack.me`の権利（`GET /v1/people/me`）を読み、購入を送る |
| `AppEntitlementReading`・`AppEntitlement` | アプリのサーバーが知る権利。`Granted(reason, until)`・`None`・`Unavailable` |
| `StorePurchasingConformance`・`StoreScript`（`purchases-testing`） | どの`StorePurchasing`も守る決まり |
| `Entitlement.facts()` | キャンペーンの条件に使う`entitlement.active`・`entitlement.state`・`entitlement.plan`・`entitlement.source` |
