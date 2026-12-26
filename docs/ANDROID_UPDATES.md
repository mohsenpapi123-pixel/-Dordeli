# ORBIT Android updates: one-time signing setup

ORBIT installs updates over the existing app. Android requires every APK update to use the exact same application ID and signing certificate. Keep the release keystore safe and never regenerate it after publishing the first release.

## Create the signing key on Windows

Run this once in PowerShell in a private folder:

```powershell
keytool -genkeypair -v -keystore orbit-release.jks -alias orbit -keyalg RSA -keysize 2048 -validity 10000
```

Choose and save the keystore password and key password. Do not lose the JKS file or its passwords: without them, future in-place updates cannot be signed.

## Add GitHub repository Actions secrets

Open the repository Settings → Secrets and variables → Actions → New repository secret. Add these four secrets:

- `ORBIT_KEYSTORE_BASE64`: create its value in PowerShell with:
  ```powershell
  [Convert]::ToBase64String([IO.File]::ReadAllBytes(".\orbit-release.jks")) | Set-Clipboard
  ```
  Paste the clipboard value as the secret.
- `ORBIT_KEYSTORE_PASSWORD`: the keystore password.
- `ORBIT_KEY_ALIAS`: `orbit`
- `ORBIT_KEY_PASSWORD`: the key password.

Never commit the JKS file or passwords to the repository.

## Publish the first installable release

After all four secrets exist, open Actions → ORBIT Android Release → Run workflow and enter version `1.0.0`. Download `app-release.apk` from the created GitHub Release and install that APK as the first installation. Do not use the debug APK for the first installation if you want future signed releases to update it in place.

## Publish later updates

Increase the version and run the same workflow (for example `1.0.1`, then `1.0.2`). The signed APK is attached to a GitHub Release. In the app, open Settings → بروزرسانی ORBIT → check/download/install. Android asks the user to confirm installation; app data and settings remain in place.

Version code is calculated from semantic version numbers as major × 10000 + minor × 100 + patch. Always increase the version for each release.
