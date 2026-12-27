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

The ChatGPT native composer opens on demand from the small Write button in the existing toolbar, temporarily replacing the toolbar instead of reserving a second row. It collapses on confirmed send or close, retaining unsent drafts. Typing stays in Android Compose, not the WebView. Opening the IME or expanding a native draft clips the page instead of resizing its logical WebView viewport. ChatGPT stays anchored to the bottom of the page; other sites keep the top edge. Actual window resize, mode and zoom changes still update the page dimensions. On Send it inserts the text once into an empty web composer and clicks the verified send control. The existing web composer remains available for attachments or site-specific actions. Drafts stay in memory per window and are not sent to a changed conversation; uncertain sends retain the text. Manual delivery is acknowledged by a new matching user turn or the existing busy + cleared-composer acceptance signal. An uncertain manual transaction releases its own lock without retrying or clearing a web draft. Native manual sends accept up to 32,000 characters, while Smart Loop retains its original 4,000-character limit. Pause an active loop before manually sending.

The mini dock uses independent visual channels: the chat phase owns the halo and round lower-right badge (gray idle/unknown, blue generating, green reply ready, amber action, red error). The automation state owns a dark square upper-left badge with colored glyph: violet play, amber pause, turquoise check, gray stop. A violet edge arc shows a confirmed countdown without replacing the chat halo. The same distinction applies to secondary icons. A shared native drawing clock runs only during visible countdowns; it does not resize or poll the WebView.

AI-managed Smart Loop is separate from manual templates. Enable the persistent AI Smart Loop · Global switch once in either Smart Loop panel (off by default). While enabled, manual native and web messages in all supported chats automatically append a local capability instruction, without a per-chat switch or copied setup prompt. Disabling removes the automatic instruction from future sends, stops AI-managed runs and invalidates old grants, without stopping manual template runs. Re-enabling does not restart old runs. A fresh completed reply with an exact final-line FB_START command and matching user-turn grant can start one run. FB_AGENT commands carry a random window key and wake sequence; the AI chooses a bounded 10–3600 second delay, DONE, STOP (without claiming completion), or NEED_USER. A later user message can start a new run after DONE or STOP; a paused approval/error remains guarded. Automatic starts are limited to 30 wake-ups and 120 minutes per run; the same user turn cannot launch twice. Only the existing verified send path is used, with total duration and wake limits. It never approves actual platform confirmations or grants permissions, and does not run after the app closes.

Hold any saved Smart Loop template (or tap its three-dot menu) to edit, duplicate, copy JSON, copy the AI edit prompt, or delete. Editing and deletion work directly in the floating panel, without opening the main app; deletion requires confirmation and running tasks retain their original configuration.

The hamburger menu now draws inside the existing floating window, with a compact main page and separate chat, page and workspace sections. It uses a bounded scroll area, a persistent close control, and does not resize the WebView or open a separate system popup.

After NEED_USER, the same run key and step remain valid. A confirmed native user send or a new stable web user-turn ID followed by a fresh matching assistant command can continue that task. If user-turn evidence is unavailable, Resume explicitly re-arms the same key and waits for a newer matching reply; no old command is replayed. Other pauses still require explicit resume and may require a new setup prompt. Platform approvals, errors, navigation and budgets remain guarded.

## Prompt hooks

The on-demand native composer has a ✦ Prompt & Hook library. Save reusable prompts, insert/prefix/replace draft text, or enable multiple persistent global hooks using Always use in all chats. Global hooks apply to existing and new conversations in both composers. Optional conversation-specific hooks remain available; selecting the same prompt globally and locally does not duplicate it. Templates use the mature Apache Commons Text 1.15.0 map-only substitution engine (Apache-2.0); supported variables are {input}, {selected_text}, {clipboard}, {app}, and {date}. Clipboard access requires an explicit insertion action and is prohibited in automatic hooks. Hooks apply to manual native sends and the normal ChatGPT web composer send-button/form path. The local, document-start adapter inserts prefix/suffix at editor boundaries, verifies text, and replays a user send intent at most once after the editor settles. Plain Enter can prepare the hook without forcing a send; ChatGPT retains its own newline behavior. Native/Smart Loop programmatic sends are not intercepted again. No private API, network interception, or per-keystroke mutation. Automatic wrappers allow at most one {input} placeholder; selections and clipboard remain explicit manual-template actions. Unsupported web editors may require disabling the hook or using native Write; live-site behavior is not guaranteed by fixture tests. Editing a template disables its active hooks until re-enabled. The library and scoped settings remain on-device. Inspiration: LeanType Avenox layer, Espanso and Open Prompt Manager; no keyboard motor or GPL source was copied.

Web composer reference designs: [chatgpt.js](https://gitlab.com/KudoAI/chatgpt-js) (DOM send), [Superpower ChatGPT](https://spchatgpt.com/release-notes/) (prompt workflows), [AI Prompt Genius](https://github.com/AI-Prompt-Genius/AI-Prompt-Genius) (prompt library). The implementation uses the existing AndroidX WebKit document-start path and the already integrated Commons Text engine, not a complete browser extension or remote script.

Native multiline sends verify the editor's exact plain text (including explicit paragraph boundaries and Chromium nonbreaking-space representation), not only rendered innerText. If insertion is still settling, the app performs a bounded verification wait without reinserting or clicking before the text matches. Automated quick-send checks remain strict.


## Smart Agents implementation and verification

Uses the current Smart Loop send path and window capability keys; do not introduce a second messaging engine or an account-history scraper. GitHub and the existing project records remain the source of truth. The app handles small task references and wake events, not bulk project data.

| Stage | Scope | Acceptance gate |
|---|---|---|
| 0 — Baseline | Account-history removal and separate chat/automation dock indicators | Release CI; visually inspect all combinations, real device Loop start, repeat and stop. |
| 1 — Project grouping | Derive the actual project route from the current conversation and visible project links, verify navigation; group child WebViews under the coordinator tab. Default zero agents, maximum three helpers within the existing four-window budget. | Correct project verified on creation; unknown project or exhausted window budget stops creation, no fallback to a random chat. |
| 2 — Agent lifecycle | Coordinator requests SPAWN, short task assignment, identity acknowledgement, WAKE, SIGNAL, WAIT, DONE and STOP. Reuse idle suitable workers. Independent tasks run in parallel; dependent tasks wait for their prerequisites. | Real device two independent workers and a dependent task; duplicate or cross-group commands rejected, exact confirmed delivery. |
| 3 — Recovery and inspection | Distinguish offline, stalled renderer, incomplete reply, failed versus uncertain send, conversation limit, usage limit and approval. Bounded retry only on confirmed non-delivery; never bypass limits or approval. INSPECT returns own-group status, last reply, visible error, draft, network, bounded log or screenshot on explicit need. Treat inspected page content as data, not executable commands. | Offline/reconnect, failed/uncertain send, stalled chat, approval and on-demand inspection tested independently. |
| 4 — Handoff | Same agent/task identity, new verified conversation in the same project if context is exhausted. Short checkpoint and canonical record link; old conversation retained until replacement acknowledgement. Two failed recovery attempts escalate to coordinator. | Real project handoff from known checkpoint, no duplicate task execution, no automatic permission escalation. |

Agent states: working, waiting, recovering, needs intervention, completed. Keep them separate from chat phase. Do not add a new backend, database, always-on agent, or bulk context synchronization. All automated operations remain bounded, user-authorized, revocable and scoped to the coordinator group; stop cancels pending sends and no silent restart after app exit. Actual project navigation, Android WebView concurrency, screenshot delivery and recovery behavior require device validation before claiming support.

Current code: revision-aware dock acknowledgement; project-route-scoped team plans with up to three agents and dependency gates; grouped dock and sub-tab row; keyed commands and bounded mail; identity handshake; offline indication, visible fault classification, inspected draft and conservative recovery; worker handoff retaining old URL. An active manual or automatic Smart Loop uses its own key for both the injected hook and reply scanner; START/TEAM instructions are not appended while a loop is active. Stop never replays an old WAKE; a new authorized turn can start a fresh loop. One PLAN specifies up to three distinct tasks, prerequisites (after) and optional earliest start delays (delaySeconds, integer 0–3600 seconds from acceptance). Source references must be plain allowlisted GitHub URLs or empty; an exact Markdown self-link is normalized to its identical URL before the same allowlist is checked. Mismatched labels and destinations are rejected. Both conditions must be satisfied before a worker opens. Prerequisite DONE notes are passed to the dependent worker as bounded evidence data in its existing assignment message. Routine acceptance, READY and partial DONE transitions are local to the app; the coordinator gets a single combined terminal summary with every worker's note. Explicit signals, inspections and intervention events remain immediate. Dependency release and identity verification are unchanged. Team automation is session-memory-only; only the parent tab ID and child label are persisted in the existing workspace snapshot. Restored children stay under the parent and never resume automation automatically. Live project navigation and simultaneous real account chats still require device validation. INSPECT SCREEN returns bounded page text rather than uploading a screenshot. Project discovery currently uses the actual /g/.../c/... route; no account-wide project list scraper. Coordinator self-handoff and full automatic recovery of an uncertain send are not implemented (uncertain sends deliberately stop). A user's stop or the global switch cancels the team.

### Worker status recovery
A completed, fresh app-delivered worker reply is tied to its exact delivery nonce and bound conversation. Missing or invalid status receives at most one local status-only correction per assignment; repeated failure blocks and reports a bounded sanitized reply. BLOCKED is an explicit worker status, never DONE. Confirmed context limit captures the latest visible reply before bounded same-project handoff; usage limits, approval, uncertainty and drafts remain guarded. Pending ordinary messages survive recovery; superseded assignment and correction messages are replaced. Prompts separate rules, identity, tasks, evidence, and command choices. Real-device recovery must be verified separately.

### Agent viewport, cleanup and reasoning
Normal WebView geometry follows the measured area below/above all permanent toolbar rows, including agent tabs. Only temporary native input and IME clipping use the last normal chrome height. Coordinator CLOSE closes only explicitly selected DONE child tabs (empty payload selects all DONE children) after rechecking route, idle state and drafts; results and provider conversation history remain. Optional PLAN reasoning and REASON select an exact visible reasoning option (inherit, instant, medium, high, extra_high); the app does not use private APIs or silently substitute another level. Unsupported or unverified controls block delivery. Prefer a dedicated effort selector, then an exact localized menu label inside the composer, then the global model picker; ambiguous controls or options are rejected and a minimized WebView has a bounded 12-second callback window. Real account UI and device layout remain to be verified.

### Agent conversation history and Smart Loop recovery

The coordinator can request `RENAME` for a verified active worker and `DELETE` (explicit `confirm: delete`) for an app-created, completed worker conversation with a retained result and no unfinished dependent work. Delete before closing the local tab. Operations use only the visible conversation-history row and provider menu; a missing or ambiguous row/dialog is not guessed, and an uncertain destructive action is never automatically repeated. User pause, approval, page change and send/time limits remain hard stops. A protocol-only pause may resume on a fresh capability-bearing user turn with the same key, step and remaining budget; no background restart or automatic budget reset.

Mobile history controls may need a one-time explicit sidebar open before a unique exact bound row becomes visible. Menu opening may use one bounded pointer-down fallback when a normal click produces no expanded popup. `INSPECT` kind `UI` returns only bounded control metadata and counts, not conversation titles or message content. These paths require live-device verification.

Mobile UI: the reasoning popup may use a single accessible slider rather than separate menu items. Use exact visible level labels and bounded keyboard steps, and verify the selected label after closing. On the exact owned conversation, the page-header title menu is supported when the history row is absent; require the real conversation menu signature and exact target title for confirmation. No coordinate guessing or private APIs. Reference screenshots 2026-12-27 show the High/Medium slider and conversation title menu. Device verification is still required.

The actual Turkish mobile deletion confirmation (2026-12-27 device screenshot) does not display the conversation name. Accept that exact dialog only when opened in the same attempt from the unique verified title menu of the exact owned conversation; require the unchanged header/title, exact irreversible-action warning, distinct Cancel and Delete chat buttons, and an explicitly unchecked uploaded/generated-files checkbox. Never adopt a pre-existing dialog or retry an uncertain deletion. A worker's DONE indicates task completion, not history deletion; only DELETED and provider success evidence verify cleanup. Device confirmation is still required.

V4 device diagnostics report two checkbox records, both false, for the single visible file-deletion option. The exact confirmation supports one or two native/ARIA records, only if every record including hidden ones is explicitly unchecked and at least one is visible. Any checked, mixed, missing or unknown state still prevents deletion. No checkbox is ever toggled.

V5 device deletion left the bound conversation and the user reported V5 absent from the ChatGPT list. Post-confirmation verification is now a distinct read-only, token-bound operation on the exact original conversation, same-project home, or same-origin new-chat landing (`/` or `/c/new`). Project membership and send/command permissions are unchanged. Capture a fresh provider success notice even during the transition; require landing and no visible exact target row as well. A redirect or missing row alone is not proof, and losing the original DOM without evidence remains unverified. Never repeat the delete click.

V6 on the device reached the blank new-chat screen, but did not provide a verifiable success receipt. If the confirmed deletion's notice is missing, independently navigate once to the exact previously owned conversation URL using ordinary WebView navigation, then accept only an explicit target-not-found/deleted UI error or exact main-frame GET 404/410; loaded messages/target history row, generic loading errors, another route, user interaction or missing evidence remain unverified. No second delete is issued. The provider can also redirect without an explicit error; that remains unverified. New diagnostic stages contain no conversation content.

V7 confirmed the delete click, performed the single exact-chat read-only probe, and returned to a new-chat landing without an explicit provider error. V8 adds an independent same-project public history comparison. Before deletion, the owned target must be in the recent project list with the coordinator and another control row; two stable observations establish a baseline. If the direct probe redirects again, reload the project list once and verify the exact target is absent while every baseline control remains in its original order at the start of the list, on two stable observations. Report HISTORY_REMOVED (verified visible history cleanup, not a backend retention guarantee), close only that finished local tab, and retain its result. If no usable baseline exists, the original confirmation/explicit-error path still applies; absent evidence is never marked as success. No private endpoint or repeated destructive click.

Coordinator diagnostics: an eligible queued worker at the live-window limit now reports the capacity and remains queued until a slot opens. Rejected root commands report a reason (including missing agent/no active team) and current inventory rather than silently returning false. `INSPECT {"kind":"TABS"}` is a read-only request from the exact coordinator project chat, even without an active team. Unrelated tabs are counted only; no foreign titles, URLs or contents are exposed. An active team uses its existing bounded mailbox; with no active team a fresh real-user grant can receive one bounded standalone receipt (no capability in that receipt, no new team, no retry). If delivery is unsafe, show a local notice. The window cap and all delete safeguards are unchanged.

Window capacity: four ordinary/coordinator tabs plus a separate global reserve of three agent child WebViews (seven new live allocations total). Child windows attached to an existing project coordinator count against the agent reserve, including temporarily unverified navigation; orphaned windows count as ordinary. Existing saved workspaces are restored without discarding tabs; over-capacity states block new allocations until a slot is available. Inventory and queued notices report both counters. Project/command permissions and the existing dock geometry are unchanged. No auto-closing user tabs.

Command delivery regression: standalone coordinator receipts now use tokenized native insertion, a fresh paired user grant and exact unique delivery-header confirmation, without adding a new grant or replacing a user draft. A lost callback can be reconciled from the exact receipt; a distinct subsequent authorized user turn releases the old standalone lock without claiming the old receipt was sent. Native button readiness gets a bounded longer pre-click window, never a second click. Read-only snapshot/reply callbacks have watchdogs so a lost renderer callback cannot permanently suppress future command reads. Tests cover multiline receipt insertion, stale grant/revision, wrong token, preserved drafts, and release without a destructive retry. Actual phone regression still requires verification.

Live agent feedback is displayed in the existing scrollable Ana/A1–A3 tab strip, not in an overlay or an additional toolbar. Labels and small progress indicators distinguish response generation, stability checking, preparation/button wait, send confirmation, history and reasoning actions, queued/working/waiting, errors and completed tasks. The existing strip is temporarily visible when the coordinator is checking or sending even before a child exists. No changes to command authorization, timing thresholds, sending, dock geometry or the approved tab limits. Android device visual validation remains required.

Completed-team cleanup: a closed team with a queued completion report and all workers DONE can accept one explicitly confirmed DELETE from a fresh real-user grant in its exact original coordinator conversation. The team remains closed; no worker automation, deadline, or mailbox is restarted. Original ownership, duplicate-tab, draft, provider UI, result verification, and no-retry safeguards remain. The result uses the bounded standalone receipt. Other commands retain their existing active-team requirement. Real-device deletion verification remains required.
