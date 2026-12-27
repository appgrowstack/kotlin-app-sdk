# Sign-in

Sign-in for Android apps whose own server issues the session (`auth-core`, `auth-android`).

[Japanese](auth.ja.md)

## Features

- **Starts without a sign-in.** `SessionManager` starts an anonymous session on the app's server and never calls Google's servers, so it works from mainland China too. Apps that keep sign-in optional pass `createsAnonymous = false`
- **Refresh handled for you.** The access token is refreshed when less than 5 minutes are left, and once after a 401. Calls that arrive together share one refresh
- **Apple and Google as proof.** `ProviderCredential` carries the identity token and the raw nonce whose SHA-256 went to the provider. Sign in with Apple on Android runs in Custom Tabs with PKCE (`AppleWebSignInLauncher`), and only a return to the exact `returnUrl` is read
- **An account that already exists.** `signInExisting` signs in to the account that the credential belongs to, and returns `null` without a change when there is none. It sends the current session, so your server can join the anonymous person to the account. `findExisting` lets you ask the person first. It does not send the session, because the person can still cancel
- **Sealed storage.** `KeystoreSessionStore` seals the session with an AES-256-GCM key in the Android Keystore. A saved session that arrives on a device without the key (a device transfer, a restored backup) is dropped with its `installId`
- **https only.** `AuthApiClient` accepts https servers only (http only for loopback and `10.0.2.2`)
- **Moving off Firebase Authentication.** `FirebaseStoredUserLegacySource` reads the refresh token an earlier firebase-auth left on the device, without the Firebase SDK, and the server exchanges it once for a session with the same user id
- **Two modules.** `auth-core` is plain Kotlin (coroutines, kotlinx.serialization, Ktor) and runs in JVM tests; `auth-android` adds the Keystore, Custom Tabs and SharedPreferences parts

## Quick Start

```kotlin
val store = KeystoreSessionStore(context)
val sessions = SessionManager(
    api = AuthApiClient(baseUrl = "https://api.example.com"),
    store = store,
    installId = { store.installId() },
)

val token = sessions.accessToken(rejected = null)
```

## Installation

Add JitPack and the modules you use:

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

Keep the saved session out of backups and device transfers:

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
