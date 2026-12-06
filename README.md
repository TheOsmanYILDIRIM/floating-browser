# Floating Browser
Independent Kotlin / Compose Material 3 browser for Android 8+ (target 35).
No Lynket or Floating Apps source is copied. System WebView, independent floating sessions,
live mini status, separate window geometry, explicit file selection, and scoped downloads.
Release uses R8 and arm64-v8a ABI filtering. Pure Kotlin/WebView has no native ABI payload.
Google login and real-device IME/background behavior require device verification.

## Build
GitHub Actions builds release and runs unit tests. When the repository secrets
SIGNING_KEY_B64 and SIGNING_PASSWORD are configured, it signs with the same private
keystore on every run and verifies the signature. Otherwise the artifact is explicitly unsigned.
Run scripts/setup-signing.sh in an authenticated local shell with keytool and gh once.
Keep the generated key and password private and backed up. Never regenerate for updates.
