# Floating Browser for Android

[![Android 8+](https://img.shields.io/badge/Android-8%2B-3DDC84?logo=android&logoColor=white)](https://github.com/TheOsmanYILDIRIM/floating-browser)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org/)
[![Build](https://github.com/TheOsmanYILDIRIM/floating-browser/actions/workflows/release.yml/badge.svg)](https://github.com/TheOsmanYILDIRIM/floating-browser/actions/workflows/release.yml)

**A compact floating web browser for Android, built for multitasking, AI chats and one-handed workflows.**

Keep websites and ChatGPT conversations available above other apps, switch between live windows, or minimize everything into a compact status dock. Independently built with Kotlin, Jetpack Compose and Android System WebView.

## Download

[**Latest APK builds**](https://github.com/TheOsmanYILDIRIM/floating-browser/actions/workflows/release.yml) · [Report a bug](https://github.com/TheOsmanYILDIRIM/floating-browser/issues)

Open the latest successful **ARM64 release** workflow and download the `floating-browser-arm64-signed` artifact (GitHub sign-in may be required). Extract and install the APK. Requires Android 8.0+ and overlay permission. Keep Android System WebView up to date. Updates use the same signing certificate.

## Features

| Feature | What it does |
| --- | --- |
| Floating windows | Move, resize, expand and minimize up to four live WebView sessions. |
| Mini dock | Site icons, color-coded ChatGPT status and arc-shaped secondary tabs. |
| AI chat tools | Native message composer, quick replies, manual transcript scan, raw/compact TXT export and context transfer. |
| Downloads | Stream binary and browser-generated Blob files with progress, diagnostics and media previews. |
| Offline library | Favorites, local history, MHTML snapshots and Downloads export. |
| Workspace | Save all sessions and exit; restore URLs and window settings later. |
| Appearance | Page zoom, window size, opacity, native dark WebView theme, Turkish and English UI selected from device language. |

## Workspace and Smart Loop

The home screen and new-tab chooser share shortcuts and ordinary local browser history. The unreliable native ChatGPT account-history list, search shortcuts and capture bridge were removed. ChatGPT's own history, current conversation export and context transfer are unaffected.

**Smart Loop** runs bounded, explicitly started message loops in an existing ChatGPT conversation. It waits for a confirmed completed reply, checks a RE2-compatible regex, and sends only through the existing verified composer path. The main app has a compact template library with clipboard import, edit, duplicate, JSON export and the copyable AI prompt. Start tasks directly in the floating window or new-tab Tasks panel. Version 2 templates may include `ask` to request specific launch-time overrides (v1 templates still import); overrides never modify the stored template. Tasks stop on app exit; they are not silently restarted after a crash. An uncertain send, action/error state or navigation pauses the task. Timing is best effort while the live WebView is running; no guarantee of background execution or exact alarm timing.

## Privacy and limitations

Web pages run in Android System WebView. Chat tools read loaded page content and may scroll to load older messages. Compact mode only replaces exact repeated paragraphs. No private ChatGPT API, cloud transcript storage or public share link is required. A scan cannot guarantee complete server-side history. Restoring sessions does not preserve live JavaScript or unsent drafts. Authentication, CORS, WebView features and Android restrictions can affect downloads, media permissions and login.

Overlay permission is required for floating windows. Camera, microphone and notification permissions are used for relevant features. Offline archives remain private unless explicitly exported.

## Build from source

JDK 17 · Android SDK 35 · Gradle 8.9.

```sh
gradle :app:testReleaseUnitTest :app:assembleDebug
node --test tests/*.test.cjs
```

CI runs JavaScript and Android release tests, R8 and persistent certificate verification. See [Development history](CHANGELOG.md) for signing setup and earlier changes.

**Testing policy:** Do not run or reintroduce Android emulator/instrumentation CI for this project. For additional browser-script checks use `node --check` and `node --test tests/*.test.cjs` without an emulator. Keep the existing release JVM unit tests, APK build, R8 and signing verification intact. Real-device behavior remains unverified until tested on a physical device.

## Feedback

Include Android, WebView and app versions, exact reproduction steps and relevant error text. Remove private chat content and credentials from logs.

---

Android floating browser · overlay browser · mini browser · ChatGPT multitasking · WebView · offline web pages · Kotlin · Jetpack Compose

Not affiliated with OpenAI or Google.

The ChatGPT native composer opens on demand from the small Write button in the existing toolbar, temporarily replacing the toolbar instead of reserving a second row. It collapses on confirmed send or close, retaining unsent drafts. Typing stays in Android Compose, not the WebView. Opening the IME or expanding a native draft clips the page instead of resizing its logical WebView viewport. ChatGPT stays anchored to the bottom of the page; other sites keep the top edge. Actual window resize, mode and zoom changes still update the page dimensions. On Send it inserts the text once into an empty web composer and clicks the verified send control. The existing web composer remains available for attachments or site-specific actions. Drafts stay in memory per window and are not sent to a changed conversation; uncertain sends retain the text. Manual delivery is acknowledged by a new matching user turn or the existing busy + cleared-composer acceptance signal. An uncertain manual transaction releases its own lock without retrying or clearing a web draft. Native manual sends accept up to 32,000 characters, while Smart Loop retains its original 4,000-character limit. Manual template runs may block manual sending; a waiting independent timer does not prevent normal typing.

The mini dock uses independent visual channels: the chat phase owns the halo and round lower-right badge (gray idle/unknown, blue generating, green reply ready, amber action, red error). The automation state owns a dark square upper-left badge with colored glyph: violet play, amber pause, turquoise check, gray stop. A violet edge arc shows a confirmed countdown without replacing the chat halo. The same distinction applies to secondary icons. A shared native drawing clock runs only during visible countdowns; it does not resize or poll the WebView.

Independent Smart Loop starts a single timer from a fresh completed assistant reply whose final line requests a delay, for example `20 saniye sonra tekrar kontrol edelim.` No per-chat permission phrase, key, or automatic prompt suffix is required. The timer sends one clearly identified app-originated message to the same verified conversation. A new delay starts another timer; otherwise the chain ends. The user can stop a timer. Delays are limited to 10–3600 seconds, with at most 30 confirmed follow-ups and two hours per chain. A real platform approval, safety notice, changed route or uncertain delivery prevents further automatic sending. Timing is best effort while the live WebView runs.

Hold any saved Smart Loop template (or tap its three-dot menu) to edit, duplicate, copy JSON, copy the AI edit prompt, or delete. Editing and deletion work directly in the floating panel, without opening the main app; deletion requires confirmation and running tasks retain their original configuration.

The hamburger menu now draws inside the existing floating window, with a compact main page and separate chat, page and workspace sections. It uses a bounded scroll area, a persistent close control, and does not resize the WebView or open a separate system popup.

## Prompt hooks

The on-demand native composer has a ✦ Prompt & Hook library. Save reusable prompts, insert/prefix/replace draft text, or enable multiple persistent global hooks using Always use in all chats. Global hooks apply to existing and new conversations in both composers. Optional conversation-specific hooks remain available; selecting the same prompt globally and locally does not duplicate it. Templates use the mature Apache Commons Text 1.15.0 map-only substitution engine (Apache-2.0); supported variables are {input}, {selected_text}, {clipboard}, {app}, and {date}. Clipboard access requires an explicit insertion action and is prohibited in automatic hooks. Hooks apply to manual native sends and the normal ChatGPT web composer send-button/form path. The local, document-start adapter inserts prefix/suffix at editor boundaries, verifies text, and replays a user send intent at most once after the editor settles. Plain Enter can prepare the hook without forcing a send; ChatGPT retains its own newline behavior. Native/Smart Loop programmatic sends are not intercepted again. No private API, network interception, or per-keystroke mutation. Automatic wrappers allow at most one {input} placeholder; selections and clipboard remain explicit manual-template actions. Unsupported web editors may require disabling the hook or using native Write; live-site behavior is not guaranteed by fixture tests. Editing a template disables its active hooks until re-enabled. The library and scoped settings remain on-device. Inspiration: LeanType Avenox layer, Espanso and Open Prompt Manager; no keyboard motor or GPL source was copied.

Web composer reference designs: [chatgpt.js](https://gitlab.com/KudoAI/chatgpt-js) (DOM send), [Superpower ChatGPT](https://spchatgpt.com/release-notes/) (prompt workflows), [AI Prompt Genius](https://github.com/AI-Prompt-Genius/AI-Prompt-Genius) (prompt library). The implementation uses the existing AndroidX WebKit document-start path and the already integrated Commons Text engine, not a complete browser extension or remote script.

Native multiline sends verify the editor's exact plain text (including explicit paragraph boundaries and Chromium nonbreaking-space representation), not only rendered innerText. If insertion is still settling, the app performs a bounded verification wait without reinserting or clicking before the text matches. Automated quick-send checks remain strict.


## Project workspace

Project tracking uses the GitHub task and result records described in [the project guide](Vault/FloatingBrowser/Rehber.md). The user approves agent-tab creation and the selected dispatch mode. The app tracks the root conversation, task reference, round, member status and confirmed dispatch/review receipts. Up to three child tabs belong to each eligible coordinator; existing session URLs and grouping remain intact. Uncertain deliveries are not retried automatically. The previous automation engines and their command bridges are no longer part of the application. Historical local records are not erased or executed.

Chat tools → Diagnostics saves a structural JSON snapshot for the selected tab or group in Downloads. It includes phase, revision, timer state, fault codes and send stages without chat content, draft text, raw URLs or credentials. Actual Android WebView behavior and visual layout require physical-device verification.
