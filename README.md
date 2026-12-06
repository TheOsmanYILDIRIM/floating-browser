# Floating Browser
Independent Kotlin / Compose Material 3 browser for Android 8+ (target 35).
No Lynket or Floating Apps source is copied. System WebView, independent floating sessions,
live mini status, separate window geometry, explicit file selection, and scoped downloads.
Release uses R8 and arm64-v8a ABI filtering. Pure Kotlin/WebView has no native ABI payload.
Google login and real-device IME/background behavior require device verification.

## Build and signing
GitHub Actions tests and builds the R8 release, then signs it in a separate job.
Configure SIGNING_KEY_B64 (PKCS12 keystore, alias floating-browser), SIGNING_PASSWORD,
and SIGNING_CERT_SHA256 (lowercase SHA-256 of the DER certificate) once using GitHub CLI.
The signing job fails closed on missing secrets or certificate mismatch.
Keep the original keystore and password backed up privately; never regenerate for updates.
The final installable artifact is floating-browser-arm64-signed.
No external signing service is used.
