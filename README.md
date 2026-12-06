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

## Window automation
Both global settings are enabled by default and can be changed independently from the workspace settings or window menu. Outside taps minimize a floating window without intercepting the underlying app's tap. A newly confirmed ChatGPT READY phase restores the prior window mode without stealing keyboard focus; repeated READY events do not reopen a manually minimized window. The mini position and WebView are preserved. File chooser and open toolbar menus are protected from the relevant automatic transitions. Actual overlay/IME behavior needs device verification.

## Stability
Mini dragging uses absolute screen touch coordinates and coalesced frame updates, without changing WebView layout parameters during movement. IME positioning uses manual resize with debounced insets and visible-frame measurements; saved window coordinates remain unchanged. Keyboard-area outside events are ignored while IME is open to avoid accidental collapse. ChatGPT status uses updated composer/streaming selectors and a native polling fallback, independent of bridge message delivery. Real-device behavior and live ChatGPT UI variants still require verification.
