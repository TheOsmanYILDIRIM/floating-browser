# Floating Browser
Independent Kotlin / Compose Material 3 browser for Android 8+ (target 35).
No Lynket or Floating Apps source is copied. System WebView, independent floating sessions,
live mini status, separate window geometry, explicit file selection, and scoped downloads.
Release uses R8 and arm64-v8a ABI filtering. Pure Kotlin/WebView has no native ABI payload.
Google login and real-device IME/background behavior require device verification.

## Build and signing
GitHub Actions tests and builds the unsigned release, then signs it in an isolated job.
The job authenticates to an encrypted Supabase Vault entry with a short-lived GitHub OIDC
token restricted to this repository's numeric ID, main branch, and release workflow.
No GitHub repository secrets or key material in the source tree.
The signing job fails closed on a missing/unavailable key or certificate mismatch.
The bootstrap is restricted to the initial signing workflow commit; later runs reuse
the same key. Do not delete the vault record or rotate the APK signing certificate.
The final installable artifact is floating-browser-arm64-signed.
