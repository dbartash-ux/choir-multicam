# keystore/

`choir-debug.keystore` is a **fixed debug signing key** committed on purpose.

Why: Android only lets an APK replace an installed app when both are signed with
the same key. CI's default debug keystore is generated fresh on every run, so
every build had a different signature and each install needed an uninstall
first. With this key, every `debug-latest` APK installs over the previous one.

```
alias        androiddebugkey
storepass    android
keypass      android
SHA-1        D7:56:58:6E:36:9B:66:4D:7A:01:78:09:66:CF:65:0C:0D:61:9F:E0
SHA-256      92:A1:87:08:D5:CF:94:BA:F5:7E:F1:B8:3A:F9:0F:B9:50:4F:23:50:63:95:61:B2:99:F3:21:30:AF:3E:E2:E9
```

**Debug only.** The private key is public (it is in this repo), so this key
must never sign a release build, and anything that trusts it for authentication
is not secure. When Phase 6 (Google Drive) returns, the OAuth Android client is
bound to package name + signing SHA-1: register this SHA-1 for development, and
put a real release keystore in GitHub Actions secrets for release builds.

Used by `app/build.gradle.kts` → `signingConfigs.fixedDebug` → `buildTypes.debug`.
