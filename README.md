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

## Window workspace and appearance
The floating toolbar's workspace button opens a local session manager and appearance settings without launching the main Activity. Switch or close windows, or open a new ChatGPT window. Global settings control top/bottom toolbar, mini size (52–120 dp), and mini opacity (35–100%). Mini labels use the current page/conversation title. ChatGPT completion accepts the idle composer or stable new assistant-response evidence when the composer is absent; READY stays latched through transient unknown states. Native status snapshots are ordered to avoid stale bridge events overriding READY. Actual ChatGPT variants remain subject to device verification.

## Compact grouped workspace
Only one expanded page is shown at a time. On minimize, a shared draggable dock displays the most recently used session as the main tile with the other sessions as individually tappable colored indicators above it. Existing legacy sessions are retained; new sessions are capped at four. Other WebViews remain attached in noninteractive transparent windows, without pausing timers or reloading. Native status polling slows to five seconds for idle/ready mini sessions and remains responsive for active generation. Automatic expansion does not interrupt another expanded session. Toolbar is a single 46 dp row; address editing and less frequently used controls are accessible on demand. Actual battery and UI performance require device measurement.

## Camera and microphone
WebRTC/getUserMedia requests for the current HTTPS origin are approved individually through a real visible Activity, followed by Android runtime permission checks. Only AUDIO_CAPTURE and VIDEO_CAPTURE are accepted; unrelated or background requests are denied. The service promotes its explicit camera/microphone foreground type only after approval, releases its requested type bookkeeping on document navigation/close, and displays the authorized device types in its ongoing notification. Pending requests are canceled on navigation, window close, timeout, or WebView cancellation. Overlays are temporarily hidden during permission prompts. Android's app permission settings are available from both workspace settings screens. This implements web camera/microphone permissions, not a native speech-recognition engine or a camera file-picker capture intent; live WebRTC compatibility remains subject to device verification.

### Audio capture startup
The manifest includes Chromium's normal MODIFY_AUDIO_SETTINGS permission. Explicit foreground-service promotion still occurs from the visible approval Activity; the WebView grant is deferred until the overlay is restored and focused, with cancellation/rollback on timeout or navigation. Approved capture types can be reused only for the same document and active service authorization. ChatGPT getUserMedia rejection diagnostics expose only allowlisted exception names, not audio, constraints, or transcripts. Actual capture is not verified by CI.

## Selection and external navigation
The overlay root implements both ActionMode entry points and renders Chromium's actual selection/editing menu callbacks in a compact fixed-edge toolbar. Long-pressing ordinary links offers browser launch and copy URL. User-initiated cross-host HTTP(S) navigation opens the installed default browser (or a browser-only chooser), excluding this app; the live page minimizes rather than navigating away. Same-site navigation, recognized sign-in hosts, automatic redirects and blob/data download handling are preserved. Popup navigation checks its opener and releases temporary sessions when routed externally. Device verification remains necessary for Chromium selection handles and browser intent behavior.

## Stable file and photo uploads
The chooser retains its temporary SAF read grants while copying user-selected content on a background worker into a private, non-exported FileProvider cache. It preserves names and extensions, accepts single/multiple files and comma-separated MIME filters, and rejects arbitrary file paths and ungranted URIs. Limits: 20 files, 512 MiB total per selection. The original WebView is not minimized or reloaded; overlays temporarily hide during the picker and the callback is delivered after restoring the same window. A per-document ticket prevents stale selections crossing sessions; staged files are removed on document navigation/close and abandoned cache folders expire. Actual ChatGPT upload and remote file-provider behavior require device verification.

## Library and full-page zoom
Main workspace and the floating manager contain searchable favorites, local visited-page history (300 unique recent pages) and private offline MHTML snapshots. The three-dot menu toggles the current favorite and saves a page snapshot; offline viewing uses a separate network-blocked, script-disabled WebView. Authentication and token-bearing URLs are excluded. Archives are limited to 40, 100 MiB each and 300 MiB combined; snapshots are not interactive copies of live sites. Zoom uses a native viewport container, 50–200%, with visible percentage and tap-to-reset at 100%; textZoom stays at 100. The WebView is measured at inverse-scale dimensions and rendered at the requested scale so the entire physical viewport stays filled, including fixed-position composer controls. The toolbar and window size are unchanged; no CSS zoom is injected. Pinch zoom remains a separate WebView gesture. Removed duplicate address, new-window, manager entries; window size/opacity moved to manager settings. Device rendering and archive completeness still require verification.

## Completed-answer popup and quick replies
A single native Compose overlay renders the newest confirmed answer as selectable text (up to 32,000 characters), without creating another WebView. Completion settings select popup, expand, or indicator; quick replies are editable and persisted. Multiple public transcript DOM variants are supported. Reply extraction occurs only after a fresh READY revision; a reply is tied to the live WebView URL/document. The user can explicitly send a preset or custom text through the existing composer. Nonempty drafts, unknown send controls and changed conversations are rejected; click is never retried after dispatch, and the result must be confirmed by a new user turn or active generation with a cleared composer. If uncertain, the user checks the original conversation. No internal ChatGPT APIs, extra credentials, or automatic messages are used. Native preview is text-only; rich widgets, images and interactive code remain in the original conversation. Live account compatibility, IME and actual send behavior require device testing.
