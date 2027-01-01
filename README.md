# Floating Browser for Android

**A floating Android browser for multitasking, ChatGPT workflows and local AI-assisted project coordination.**

[![Android 8+](https://img.shields.io/badge/Android-8%2B-3DDC84?logo=android&logoColor=white)](#get-started)
[![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white)](#build-from-source)
[![Build](https://github.com/TheOsmanYILDIRIM/floating-browser/actions/workflows/release.yml/badge.svg)](https://github.com/TheOsmanYILDIRIM/floating-browser/actions/workflows/release.yml)
[![Status](https://img.shields.io/badge/status-beta-f59e0b)](#beta-status)

[**Download verified ARM64 APK**](https://github.com/TheOsmanYILDIRIM/floating-browser/actions/runs/52792746064/artifacts/18258287041) · [All builds](https://github.com/TheOsmanYILDIRIM/floating-browser/actions/workflows/release.yml) · [Feedback](https://github.com/TheOsmanYILDIRIM/floating-browser/issues/6) · [Changes](CHANGELOG.md)

## What can it do?

Keep a browser above other Android apps, switch between live conversations, and continue multi-step AI tasks without repeatedly reopening chats.

| Floating workspace | Smart Loop | AI orchestration |
| --- | --- | --- |
| Move, resize and minimize browser windows. | Schedule the next useful AI check after a verified reply. | Coordinate a main ChatGPT project conversation and up to three agent conversations. |
| Native composer, quick replies and status indicators. | AI-managed runs use a two-hour initial time budget; extend by two hours with a tap. | Assign GitHub task references, receive completion or exceptional-status notices. |
| Local bookmarks, archives, downloads and session restoration. | Manual templates and prompt hooks for repetitive work. | Manually recover a stalled assignment without resending it. |

## Get started

1. Download the signed ARM64 APK from the verified build above (or the latest successful release workflow). GitHub may require sign-in.
2. Extract the APK, install it on an Android 8.0+ ARM64 device, and allow the requested display-over-other-apps permission. Keep Android System WebView updated.
3. Open a website or ChatGPT conversation in a floating window. Use the window menu to manage appearance, chat tools, Smart Loop and eligible project orchestration.

If a build artifact has expired, use the latest successful ARM64 release workflow instead. An APK update must use the same signing certificate.

## How the automation fits together

| Mode | Start | Stop / handover |
| --- | --- | --- |
| Ordinary browsing | Open a website or chat | Close or minimize the window |
| AI Smart Loop | Enable AI Smart Loop globally, then send an authorized task | Completion, explicit stop, user response, or time limit |
| 0-Orkestratör | Enable the coordinator in an existing ChatGPT project chat | Verify agent results in project task records; resolve exceptional states before the next stage |

Orchestration is an advanced beta feature. The current build references the maintainer's shared communication rules; that repository may require access. Other installations may need their own accessible rules and configuration. The browser does not independently verify GitHub task completion.

## Beta status

The latest verified build passed JavaScript tests, Android release unit tests, R8 compilation and persistent certificate verification. The new exceptional-state notifications still require physical-device validation. This is a beta, not a guarantee of uninterrupted background execution or compatibility with every ChatGPT interface change.

Real device screenshots are not yet published. No simulated screenshots are presented as actual UI.

## Türkçe

Floating Browser; Android'de diğer uygulamaların üzerinde çalışan, çoklu sohbetleri yönetebilen bir tarayıcıdır. Smart Loop ile mevcut AI görevinin devam kontrollerini zamanlayabilir, orkestratör ile üç ajana kadar görev dağıtabilirsin. [APK indir](https://github.com/TheOsmanYILDIRIM/floating-browser/actions/runs/52792746064/artifacts/18258287041) · [Geri bildirim](https://github.com/TheOsmanYILDIRIM/floating-browser/issues/6).

<details>
<summary><strong>Full user guide, implementation details and developer notes</strong></summary>

## Installation details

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

Include Android, WebView and app versions, exact reproduction steps and relevant error text. The manual group diagnostic export includes only the latest visible user message and assistant response per scoped tab (up to 32,000 characters each, with truncation indicated). It is saved locally to Downloads, not uploaded automatically. Review and redact private message content and credentials before sharing. Structural diagnostic snapshots without the explicit export flag remain transcript-free.

---

Android floating browser · overlay browser · mini browser · ChatGPT multitasking · WebView · offline web pages · Kotlin · Jetpack Compose

Not affiliated with OpenAI or Google.

The ChatGPT native composer opens on demand from the pencil icon in the existing icon-only toolbar, temporarily replacing the toolbar instead of reserving a second row. It collapses on confirmed send or close, retaining unsent drafts. Typing stays in Android Compose, not the WebView. Opening the IME or expanding a native draft clips the page instead of resizing its logical WebView viewport. ChatGPT stays anchored to the bottom of the page; other sites keep the top edge. Actual visible window resize, mode and zoom changes still update the page dimensions. A minimized page retains its last measured viewport and reading anchor across orientation changes until reopened, including when reopening does not emit a resize event. ChatGPT resize handling preserves the visible reading anchor (or bottom position if already at the bottom), never reloads the conversation and yields to new user gestures or navigation. On Send it inserts the text once into an empty web composer and clicks the verified send control. The existing web composer remains available for attachments or site-specific actions. Drafts stay in memory per window and are not sent to a changed conversation; uncertain sends retain the text. Manual delivery is acknowledged by a new matching user turn or the existing busy + cleared-composer acceptance signal. An uncertain manual transaction releases its own lock without retrying or clearing a web draft. Native manual sends accept up to 32,000 characters, while Smart Loop retains its original 4,000-character limit. Pause an active loop before manually sending.

The mini dock uses independent visual channels: the chat phase owns the halo and round lower-right badge (gray idle/unknown, blue generating, green reply ready, amber action, red error). The automation state owns a dark square upper-left badge with colored glyph: violet play, amber pause, turquoise check, gray stop. A violet edge arc shows a confirmed countdown without replacing the chat halo. The same distinction applies to secondary icons. A shared native drawing clock runs only during visible countdowns; it does not resize or poll the WebView.

AI-managed Smart Loop is separate from manual templates. Enable the persistent AI Smart Loop · Global switch once in either Smart Loop panel (off by default). While enabled, manual native and web messages in all supported chats automatically append a local capability instruction, without a per-chat switch or copied setup prompt. Disabling removes the automatic instruction from future sends, stops AI-managed runs and invalidates old grants, without stopping manual template runs. Re-enabling does not restart old runs. A newly observed completed reply with a valid Turkish request envelope can start one run; no separate local user-turn grant is required. Historical hydrated replies still do not start a run just because they are present. The AI chooses a bounded 10–3600 second delay, completion, stop (without claiming completion), or waiting for the user. Random window keys and wake sequences are application verification metadata, not commands the model should write. A later user message can start a new run after DONE or STOP; a paused approval/error remains guarded. The same user turn cannot launch twice. Only the existing verified send path is used, within the user-authorized duration. It never approves actual platform confirmations or grants permissions, and does not run after the app closes. AI-managed runs have no send-count cap; the default authorization is two hours. The user can add two hours in the same Smart Loop panel for ordinary or orchestrator chats, preserving count and task state; completion, explicit stop, navigation invalidation and actual approval pauses are not overridden. Choose wake intervals based on the expected next useful check, rather than a fixed example. Manual template limits remain unchanged.

Hold any saved Smart Loop template (or tap its three-dot menu) to edit, duplicate, copy JSON, copy the AI edit prompt, or delete. Editing and deletion work directly in the floating panel, without opening the main app; deletion requires confirmation and running tasks retain their original configuration.

The three-dot menu prioritizes icon-labelled Orchestrator, Smart Loop, Compact and Prompt. Orchestrator state is indicated by color. Less-used actions appear under an inline More actions disclosure; Write visibility is in window Settings. A bottom icon strip holds refresh, new tab, close window, exit app and Settings, right to left. Both icon strips fit on a single row without horizontal scrolling or wrapping. The menu reduces horizontal spacing and distributes the remaining width evenly across the actions; very narrow windows have narrower touch targets. The utility strip remains right-aligned with its original action order. The bounded vertical scroll area follows available height. The menu opens at the lower edge and has a persistent bottom-right close button outside the scroll area. Browser chrome uses a 40 dp icon-only row, with loop counts as badges and a compact agent strip retaining task status and recovery. WebView reopening still requires its separate confirmation. Recovery actions remain visible when needed; the menu does not resize the WebView or open a separate system popup.

After NEED_USER, the same run key and step remain valid. A confirmed native user send or a new stable web user-turn ID followed by a fresh matching assistant command can continue that task. If user-turn evidence is unavailable, Resume explicitly re-arms the same key and waits for a newer matching reply; no old command is replayed. Other pauses still require explicit resume and may require a new setup prompt. Platform approvals, errors, navigation and budgets remain guarded.

## Prompt hooks

The on-demand native composer has a ✦ Prompt & Hook library. Save reusable prompts, insert/prefix/replace draft text, or enable multiple persistent global hooks using Always use in all chats. Global hooks apply to existing and new conversations in both composers. Optional conversation-specific hooks remain available; selecting the same prompt globally and locally does not duplicate it. Templates use the mature Apache Commons Text 1.15.0 map-only substitution engine (Apache-2.0); supported variables are {input}, {selected_text}, {clipboard}, {app}, and {date}. Clipboard access requires an explicit insertion action and is prohibited in automatic hooks. Hooks apply to manual native sends and the normal ChatGPT web composer send-button/form path. The local, document-start adapter inserts prefix/suffix at editor boundaries, verifies text, and replays a user send intent at most once after the editor settles. Plain Enter can prepare the hook without forcing a send; ChatGPT retains its own newline behavior. Native/Smart Loop programmatic sends are not intercepted again. No private API, network interception, or per-keystroke mutation. Automatic wrappers allow at most one {input} placeholder; selections and clipboard remain explicit manual-template actions. Unsupported web editors may require disabling the hook or using native Write; live-site behavior is not guaranteed by fixture tests. Editing a template disables its active hooks until re-enabled. The library and scoped settings remain on-device. Inspiration: LeanType Avenox layer, Espanso and Open Prompt Manager; no keyboard motor or GPL source was copied.

Web composer reference designs: [chatgpt.js](https://gitlab.com/KudoAI/chatgpt-js) (DOM send), [Superpower ChatGPT](https://spchatgpt.com/release-notes/) (prompt workflows), [AI Prompt Genius](https://github.com/AI-Prompt-Genius/AI-Prompt-Genius) (prompt library). The implementation uses the existing AndroidX WebKit document-start path and the already integrated Commons Text engine, not a complete browser extension or remote script.

Native multiline sends verify the editor's exact plain text (including explicit paragraph boundaries and Chromium nonbreaking-space representation), not only rendered innerText. If insertion is still settling, the app performs a bounded verification wait without reinserting or clicking before the text matches. Automated quick-send checks remain strict.


## 0-Orkestratör

Enable **0-Orkestratör** in an existing ChatGPT project conversation's menu. The root and its A1–A3 child tabs receive only a short role instruction pointing to the shared [communication rules](https://github.com/TheOsmanYILDIRIM/agy-vault/blob/main/docs/FLOATING_BROWSER_ORCHESTRATOR.md). Smart Loop is independent and its switch is unchanged. All automatic chat messages use natural language; the per-WebView loop key, wake step and delivery proofs remain private to the app and are never inserted into chat text. Historical capability/wake tags no longer authorize a new loop.

The coordinator records actual tasks, dependencies, status and evidence in each project's own GitHub repository. The vault holds shared rules only. The browser does not maintain a second task graph, poll GitHub, relay ongoing conversation messages or ask for identity handshakes. One explicit stage dispatch references up to three distinct GitHub issues or Markdown task records in the same repository. Existing same-project tabs are reused when safe; otherwise a new child is opened within the existing capacity. The app sends one ordinary assignment message per slot. When every slot reports completion, it sends one ordinary completion notice to the root. Exceptional stops, blocked assignments, user/approval waits and validated Loop interruptions send separate natural status notices through the same verified outbox. Each ongoing exceptional state is reported once, not once per poll; a new observed reply updates that notice. Bounded head/tail excerpts and observed phase accompany unverified statuses as quoted data, including a settled generation stop with no readable reply. A cleared composer and newly observed generation after the local click count as delivery progress even if the exact user bubble is absent. Failure is not completion, and uncertain messages are not retried. The coordinator verifies the project records before distributing another stage.

Use the existing tabs for manual intervention. The browser does not replace drafts or attachments, retry uncertain messages, automatically delete conversations, bypass approval or change reasoning settings. A failed delivery can be copied from the menu after checking the chat. Turning off orchestration stops its pending operations without stopping Smart Loop or closing tabs. Restored sessions retain grouping but do not replay old automation. Existing legacy audit snapshots are backed up locally; no old team commands are resumed.

Four ordinary tabs and three children per eligible coordinator remain supported. Navigation is scoped to the verified ChatGPT project and exact conversation. Device validation of simultaneous WebViews, navigation, completion notices and the tab strip remains required.

</details>
