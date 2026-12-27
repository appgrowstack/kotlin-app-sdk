# サインイン

アプリのサーバーがセッションを出すAndroidのアプリのサインイン（`auth-core`・`auth-android`）。

[English](auth.md)

## できること

- **ログインなしで始まる。** `SessionManager` はアプリのサーバーに匿名のセッションを作り、Googleのサーバーを呼ばないので、中国本土からも使える。ログインを任意にするアプリは `createsAnonymous = false` を渡す
- **再取得はパッケージが受け持つ。** アクセストークンの残りが5分を切ったら再取得し、401の後に1回だけ再取得する。同時に来た呼び出しは1回の再取得を共有する
- **AppleとGoogleで本人を確認する。** `ProviderCredential` はIDトークンと、SHA-256を相手に渡したnonceの元の値を持つ。AndroidのSign in with AppleはCustom TabsとPKCEで開き（`AppleWebSignInLauncher`）、`returnUrl` と同じURLへの戻りだけを読む
- **持っているアカウントに入る。** `signInExisting` は、その資格情報のアカウントに入る。無ければ何も変えずに `null` を返す。今のセッションを付けて送るので、サーバーは匿名の人をそのアカウントにまとめられる。`findExisting` は、入る前に人に聞く時に使う。取り消せるので、今のセッションは付けない
- **暗号化して保存する。** `KeystoreSessionStore` はAndroid KeystoreのAES-256-GCMのキーでセッションを包む。キーの無い端末に移ってきた保存（機種変更・バックアップの戻し）は `installId` ごと捨てる
- **httpsだけ。** `AuthApiClient` はhttpsのサーバーだけを受ける（httpはloopbackと `10.0.2.2` だけ）
- **Firebase Authenticationから移す。** `FirebaseStoredUserLegacySource` は前のfirebase-authが端末に残したリフレッシュトークンをFirebaseのSDKなしで読み、サーバーが同じ利用者のidのセッションに1回だけ交換する
- **2つのモジュール。** `auth-core` は純粋なKotlin（coroutines・kotlinx.serialization・Ktor）でJVMのテストで動く。`auth-android` はKeystore・Custom Tabs・SharedPreferencesの部分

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

JitPackと使うモジュールを足す。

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
