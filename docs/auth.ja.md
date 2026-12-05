# サインイン

アプリのサーバーがセッションを出す Android のアプリのサインイン（`auth-core`・`auth-android`）。

[English](auth.md)

## できること

- **ログインなしで始まる。** `SessionManager` はアプリのサーバーに匿名のセッションを作り、Google のサーバーを呼ばないので、中国本土からも使える。ログインを任意にするアプリは `createsAnonymous = false` を渡す
- **再取得はパッケージが受け持つ。** アクセストークンの残りが5分を切ったら再取得し、401 の後に1回だけ再取得する。同時に来た呼び出しは1回の再取得を共有する
- **Apple と Google で本人を確かめる。** `ProviderCredential` は ID トークンと、SHA-256 を相手に渡した nonce の元の値を持つ。Android の Sign in with Apple は Custom Tabs と PKCE で開き（`AppleWebSignInLauncher`）、`returnUrl` と同じ URL への戻りだけを読む
- **暗号化して保存する。** `KeystoreSessionStore` は Android Keystore の AES-256-GCM のキーでセッションを包む。キーの無い端末に移ってきた保存（機種変更・バックアップの戻し）は `installId` ごと捨てる
- **https だけ。** `AuthApiClient` は https のサーバーだけを受ける（http は loopback と `10.0.2.2` だけ）
- **Firebase Authentication から移す。** `FirebaseStoredUserLegacySource` は前の firebase-auth が端末に残したリフレッシュトークンを Firebase の SDK なしで読み、サーバーが同じ利用者の id のセッションに1回だけ交換する
- **2つのモジュール。** `auth-core` は純粋な Kotlin（coroutines・kotlinx.serialization・Ktor）で JVM のテストで動く。`auth-android` は Keystore・Custom Tabs・SharedPreferences の部分

## はじめに

```kotlin
val store = KeystoreSessionStore(context)
val sessions = SessionManager(
    api = AuthApiClient(baseUrl = "https://api.example.com"),
    store = store,
    installId = { store.installId() },
)

val token = sessions.accessToken(rejected = null)
```

## 入れる

JitPack と使うモジュールを足す。

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

dependencies {
    implementation("com.github.appgrowstack.kotlin-app-sdk:auth-core:<version>")
    implementation("com.github.appgrowstack.kotlin-app-sdk:auth-android:<version>")
}
```

保存したセッションをバックアップと機種変更の移し替えから外す。

```xml
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="sharedpref" path="app_auth_session.xml" />
        <exclude domain="sharedpref" path="app_auth_apple_web.xml" />
    </cloud-backup>
    <device-transfer>
        <exclude domain="sharedpref" path="app_auth_session.xml" />
        <exclude domain="sharedpref" path="app_auth_apple_web.xml" />
    </device-transfer>
</data-extraction-rules>
```
