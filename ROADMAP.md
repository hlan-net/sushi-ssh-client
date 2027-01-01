# Roadmap

## Mission

Make managing remote Linux systems from Android as natural as a conversation.
Sushi is an SSH client where the primary interface is talking *to* the connected system — the AI persona lives on the target, the phone is just the window.

---

## Current state — v0.11.0

The conversational foundation is complete:

- SSH client with terminal, Plays (with a first-Play wizard), jump-server support, key/password auth
- Target-side AI persona (`~/.config/sushi/SUSHI.md`) auto-generated on first use
- Three-tier command safety: SAFE (auto-execute) / CONFIRM (ask first) / BLOCKED (never)
- Dual text + voice input in the conversation
- Full-screen Compose conversation screen backed by `ConversationViewModel`, surviving rotation
- Gemini Cloud (fast/capable, model resolved at call time) and on-device Nano support
- Server sign-in dialog for one-time codes and other keyboard-interactive prompts; startup command per host
- Conversation logs saved to `~/.sushi_logs/` on target
- Figma UX gate and AI-assisted proposal workflow for the dev process

---

## v0.6.0 — Terminal foundation + conversation depth

Solidify the terminal layer first — the conversational features all sit on top of it.

### Terminal foundation ✅ (all merged — 2026-05-04)

| PR | Branch | Scope | User-visible? |
|----|--------|-------|--------------|
| 1 | ~~`refactor/terminal-backend`~~ | Extract `TerminalBackend` interface from `SshClient`; `ConversationManager` + `PlayRunner` decoupled from `SshClient`; `LocalShellBackend` works with AI and Plays | No |
| 2 | ~~`feature/local-shell`~~ | `LocalShellBackend`, `HostKind` discriminator, synthetic "Local shell" host, `HostEditActivity` field toggle | Yes |
| 3 | ~~`feature/host-selection-ux`~~ | One-tap connect from host list; active host in terminal title bar; drop silent first-host auto-select; remove duplicate "Manage Hosts" in Settings | Yes |

### Conversation depth

| Feature | Branch | Scope | Status |
|---------|--------|-------|--------|
| Play UX | ~~`feature/play-parameter-ux`~~ | Play parameter defaults, descriptions, examples; live preview in run dialog; required-vs-optional distinction | ✅ |
| Transcript persistence | ~~`feature/gemini-transcript-persistence`~~ | Gemini transcript persistence — SQLite-backed session history with command/output entries per turn | ✅ |
| History UI | ~~`feature/gemini-history-ui`~~ | Gemini history browser — session list + turn detail view, delete session, command/output display | ✅ |
| Connection errors | ~~`feature/connection-error-classification`~~ | Connection error classification — typed `ConnectFailure` enum, actionable error banner, smart retry gating | ✅ |
| [Setup checklist](docs/features/first-run-onboarding.md) | ~~`feature/first-run-setup-checklist`~~ | First-run setup checklist — persistent card guides new users through SSH host + key + optional Gemini/Drive | ✅ |
| [Raw terminal mode](docs/features/raw-terminal-mode.md) | ~~`claude/roadmap-priorities-ds0cbs`~~ | Raw Terminal Mode toggle in the Gemini dialog — input goes straight to the shell, bypassing Gemini; still classified/logged via `CommandSafety` and the transcript | ✅ |
| Output streaming | ~~`claude/roadmap-priorities-ds0cbs`~~ | Command output streaming — `TerminalBackend.execCommand` takes an `onChunk` callback so long-running command output appears incrementally in the Gemini dialog instead of only after completion | ✅ |

---

## v0.7.0 — Persona, file operations, and terminal depth

Close the loop on persona editing and add the file operations that conversational users naturally ask for.

- **[Remote SUSHI.md editor](docs/features/persona-editor.md)** ✅ — read and write `~/.config/sushi/SUSHI.md` from within the app (Settings → Gemini → Edit persona), with save validation, an overwrite confirmation, and a "Reset to default" that re-runs the init script; no separate SSH terminal needed
- **[SFTP file operations](docs/features/file-operations.md)** ✅ — `SshClient.sftpDownload` plus a "Download file" action on the terminal tab pull a remote file to the phone and offer Open/Share; completes the download half that upload-via-Share was missing *(B-17)*. Conversational file intents remain a future enhancement.
- **Custom log location** ✅ — reads `log_dir` from `~/.config/sushi/config.conf` and honours it (falling back to `~/.sushi_logs`), so conversation logs can be directed to a mount point, RAM disk, or network share
- **Connection keep-alive in background** *(T-8)* ✅ — session survives app backgrounding via foreground service (`SshConnectionService`) and JSch `serverAliveInterval` keep-alive probes

---

## v0.8.0 — Intelligence and multi-system

Expand what the AI layer can do and scale to more than one host.

- **[AI-powered troubleshooting](docs/features/ai-troubleshooting.md)** ✅ — the conversation chains diagnosis automatically (command → output → interpretation → next command) until the AI concludes. Every step still goes through `CommandSafety`: CONFIRM pauses for the user and resumes on approval, BLOCKED ends the run. Capped at 5 commands per message, stops on a repeated command, and switchable off in the Gemini dialog
- **[Command history](docs/features/command-history.md)** ✅ — `CommandHistoryDatabaseHelper` stores every executed command (AI, raw mode, Play) with host, condensed output, exit status and source; browsable and searchable from the Terminal tab with copy / delete / re-run, capped at 500 entries per host. Recent entries for the connected host are injected into the AI prompt so it can compare against previous results. Two things are deliberately *not* recorded: Terminal-tab PTY keystrokes, since line-buffering raw input would capture typed passwords, and any Play that substituted a `secret` parameter value into its command, since the rendered command holds that value in plaintext
- **[Multiple host persona awareness](docs/features/multi-system.md)** ✅ — Option B: an Infrastructure section built from the saved hosts (addresses, jump-host relations, which one is connected) is injected alongside each host's own `SUSHI.md`, so cross-system questions can be answered without connecting. The Gemini dialog names the active host, and switching hosts mid-conversation rebuilds the persona context and marks the boundary in the transcript

---

## v0.9.0 — One terminal model, conversation as a screen

The first two steps of the [rewrite plan](docs/process/plans/rewrite-plan.md), chosen because the current structure blocks them outright: the two `TerminalView` instances share a parser that lives inside a `TextView`, and the AI conversation is an `AlertDialog` inside `MainActivity` that lifecycle events tear down. Everything else in the plan stays a reference, not a commitment.

- [x] **`TerminalBuffer`** — extract the escape state machine, CR overwrite, backspace and line trimming out of `TerminalView` into a pure Kotlin class; `TerminalView` becomes a renderer over it. Both layouts keep using `TerminalView`. `TerminalViewEscapeTest` and `TerminalViewLogLineTest` move to JVM, as `TerminalBufferEscapeTest` and `TerminalBufferLogLineTest`, with their assertions unchanged — `TerminalBuffer.render()` stands in for the three that checked `view.text.toString()`, stripping the same escape sequences without resolving colour. No UX change. *(plan §3.3 seam — the interface a real VT emulator later drops in behind)*
- [x] **`ConversationViewModel`** — owns the transcript, streaming output, CONFIRM state and the raw / auto-troubleshoot toggles as `StateFlow`; `ConversationManager` moves behind it. Adds the Compose BOM, since the next step uses it. The dialog keeps working beside it.
- [x] **`ConversationScreen`** — the first Compose screen, replacing the `AlertDialog`; `DialogGeminiControlsBinding` and the dialog code deleted in the same PR. `AiConversationTest` turned out to test `CommandSafety`/data classes/`TerminalSessionHolder`, not the dialog's UI — its `CommandSafety` coverage was already redundant with `CommandSafetyTest`, so it was retired; the rest moved to a JVM `TerminalSessionHolderTest` (no Android dependency, wrongly instrumented). `ConversationScreenTest` is the actual new Compose UI test, covering the screen itself. *(plan §5.8 · [Figma proposal](https://www.figma.com/design/heP71zbxhc6Mtgpghp0dDw/Sushi?node-id=103-2))*

One PR each, in this order. Each leaves the app releasable.

---

## v0.9.x — Fixes and small features

The items ticked here by 2026-12-25 shipped in v0.10.0 — a minor release, since the startup command and the sign-in dialog are features. The open ones carry over under the same heading.

Taken as a set on 2026-09-21, after checking that none contradicts another or the v0.9.0 work. Each is its own PR. Dependencies and ordering are stated where they exist; everything else can go in any order. The four that touch a layout — startup command field, status line, search bar, reconnect banner — share one [Figma proposal card](https://www.figma.com/design/heP71zbxhc6Mtgpghp0dDw/Sushi?node-id=105-2).

### Fixes

- [x] **Reboot Host does not reboot.** `ManagedPlays.kt` shipped a built-in Play named *Reboot Host* whose script was `logout`. It now runs `sudo -n reboot` — the exec channel has no terminal, so passwordless sudo is required, by the maintainer's decision rather than a password prompt. Plays do **not** pass `CommandSafety` (where `reboot` is BLOCKED, and that contract does not change), so the Play has its own confirmation, and the terminal treats the disconnect that follows a sent reboot as expected rather than as an error ([Figma card](https://www.figma.com/design/heP71zbxhc6Mtgpghp0dDw/Sushi?node-id=145-75)). *Interacts with auto-reconnect below: a reboot is a retryable disconnect, so reconnect's backoff should bring the session back once the host is up.*
- [x] **A corrupt hosts blob deletes every host, silently.** `SshSettings.getHosts()` returned `emptyList()` on any parse exception, and the next `saveHost` overwrote the blob. Now the failure is logged and flagged once, every successful write keeps the written JSON under `ssh_hosts_json_backup` (frozen while a corruption is unanswered), the local-shell seed leaves an unparseable blob alone, and `HostsActivity` shows a non-cancelable notice with Restore (merging hosts added since) and Dismiss ([Figma card](https://www.figma.com/design/heP71zbxhc6Mtgpghp0dDw/Sushi?node-id=145-2)). *Prerequisite for the rewrite plan's Moshi → kotlinx.serialization switch; the new key is added to the plan's §4.1 data contract.*
- [x] **Command history reaches cloud Gemini unredacted.** `ConversationContextBuilder` injects recent commands and their condensed output into the prompt. A `cat .env` in history sends its contents to Google with the next question. Regexes for known token shapes cannot make arbitrary output safe — `DATABASE_URL=…` or an AWS secret key has no reliable prefix — so the rule is **fail-closed on the source, best-effort on the rest**: (1) output of a command that reads a secret-bearing source is never sent to a cloud model — `env`, `printenv`, `export -p`, `set`, `cat`/`less`/`head`/`tail`/`grep`/`sed` on a path matching `*.env*`, `*.pem`, `*.key`, `id_*`, `*secret*`, `*credential*`, `*token*`, `/etc/shadow`, `~/.ssh/*`, `~/.aws/*`, `~/.config/gcloud/*`, plus `kubectl get secret*`, `aws configure list`, `docker inspect`; the prompt carries `[output withheld: may contain secrets]` in its place and the UI shows why; (2) everything else passes a `SecretRedactor` for known shapes (`AKIA…`, `ghp_…`, `sk-…`, `Bearer …`, `password=…`, PEM blocks) before it leaves the device; (3) the settings page says plainly that (2) is best effort. The on-device Nano path is unfiltered — keeping data on the device is what it is for. Unit-tested against a fixture of secret-bearing commands and outputs. *Does not change what is stored; storage is already excluded from backup.* Shipped as `SecretRedactor` behind `ConversationContextBuilder.recentCommandsSection`: the withheld set is wider than the list above (any word of the command that names a secret-bearing source matches, not only an argument of a reader), the command line is redacted as well as its output, and the prompt tells the model what the markers mean.
- [ ] **Say in the app that history is filtered.** The two user-facing parts of the item above are still open, because they change a screen and so start from a Figma proposal: the conversation shows when a command's output was withheld from the prompt and why, and the Gemini settings page says plainly that redaction of known shapes is best effort.
- [ ] **No automatic reconnect.** Losing the connection shows a Reconnect button and nothing else, and on mobile networks connections are lost constantly. Reconnect automatically with exponential backoff (1 s, 2 s, 4 s … capped at 30 s, give up after 5 minutes) **only when `ConnectFailure.isRetryable`** — `HOST_KEY_UNTRUSTED` is deliberately not retryable and must not be, because auto-reconnecting would re-show the trust dialog the user just cancelled (`SshClient.kt:83–86`). After a successful reconnect, run the host's startup command again (below). Cancel on manual disconnect.
- [x] **Delete `ExampleUnitTest` and `ExampleInstrumentedTest`.** Android Studio placeholders. `run-device-qa-suite.sh`'s `TEST_CLASSES` no longer runs the deleted instrumented one; `CLAUDE.md`/`AGENTS.md`'s example `--tests` command points at `TerminalSessionHolderTest` instead.
- [x] **The Flash model no longer exists.** `GeminiClient.MODEL_FLASH` is `gemini-1.5-flash`; ai.google.dev lists no `gemini-1.5-*` model any more, so choosing Flash in Settings fails. `MODEL_PRO` (`gemini-2.5-pro`, the default) still works but is a generation behind `gemini-3.1-pro`. Fix in two steps in one PR: move both constants to the 3.1 ids, then stop hard-coding ids — fetch `GET /v1beta/models` once (cached, refreshed weekly), store the user's choice as a capability (*fast* / *capable*) and resolve it to an id at call time. Unit test: a fake model list with the ids renamed still resolves. Done as the id-resolution step directly, without a hardcoded-3.1 intermediate: a fresh check against ai.google.dev while implementing this found the model lineup had already moved again since this was written — `gemini-3.1-pro` doesn't exist either, only `gemini-3.1-pro-preview`, and 2.5 is now access-restricted rather than merely "a generation behind" — which is exactly the case for not hard-coding. `GeminiModelCapability` (Settings preference) → `GeminiModelResolver.resolve` (picks the highest-version match for "flash"/"pro", preview included, stable breaking a tie) → `GeminiModelCatalog` (fetches and weekly-caches `GET /v1beta/models`, keyed to whichever credential — API key or OAuth token — is available). *(`docs/process/DEPENDENCY_LIFECYCLE.md` §1, principle 1)*
- [ ] **Dependency update, one PR.** `androidx.credentials` 1.3.0 → 1.6.0 (and find out why the auto-merge did not carry it), `googleid` 1.2.1, AGP 9.4.1, NDK r27 → the newest LTS line with CMake 3.22.1 → 4.1.x, and **remove `com.jcraft:jzlib`** — the JSch jar ships its own `juz` compression and the app never enables compression; set `compression.s2c`/`c2s` to `none` explicitly so the choice is visible. Verify: `./scripts/check-versions.sh` shows no `->` rows except the deliberately deferred ones (§2 of the lifecycle doc); `JschRuntimeTest` and `LocalSshIntegrationTest` green. *(`docs/process/DEPENDENCY_LIFECYCLE.md` §1)*

### Small features

- [x] **Startup command per host.** A new optional `startupCommand` field on the host (JSON field `startupCommand`, default `null`, so existing blobs parse unchanged — added to the rewrite plan's §4.1). Sent with `sendCommand` once the shell is up, on **every** connection including auto-reconnect, which is what the main use case needs: `tmux attach || tmux new`. The editor says this next to the field, so a non-idempotent command is a conscious choice. *Pairs with B-18: an agent in tmux is one connect away.*
- [ ] **Pin default host (B-8) + Quick Settings tile + App Shortcuts.** B-8 moves here from the backlog because the other two need it. The tile and the long-press shortcuts (three most recent hosts) both fire an intent with a host id that `MainActivity` connects to without showing the host list; in the rewrite's single-activity shape that intent maps to a route. *Order: B-8 first, then the two entry points in one PR.*
- [ ] **Terminal search and share.** Over `TerminalBuffer`, search is a scan of the line buffer and "share the last N lines" is `ACTION_SEND` with plain text. *After v0.9.0's `TerminalBuffer` PR; not before, because doing it over the current `TextView` would be O(n²) and then thrown away.*
- [ ] **One-line status on connect.** The *Initialize AI Persona* Play also writes `~/.config/sushi/status.sh` (disk, load, pending updates, last login — one line). On connect Sushi runs it over the exec channel, before the startup command, and shows the line in the terminal's status row. Absent script = feature off, so hosts initialised before this change behave as today. No AI, no cloud. *This is an additive change to the target-side files; the rewrite plan's rule 6 is amended to allow additive changes while freezing the meaning of existing ones.*

### Process

- [ ] **`dependabot-auto-merge.yml` must not merge a branch carrying non-Dependabot commits.** `dependabot/gradle/…play-services-auth-22.0.0` had a hand-made roadmap commit on it, which means the two processes have already crossed once. Guard: skip any PR whose commits have an author other than `dependabot[bot]`.
- [ ] **Refresh `docs/improvements/`** — its P0/P1 summary (2026-07) still lists host-key verification, passphrase keys, keep-alive and `keyboard-interactive` as open; the first three have shipped and are marked in the README, and the per-document findings should be marked the same way so an agent does not re-fix them. `keyboard-interactive` has since shipped too — password prompts in v0.9.0 and one-time codes / multi-prompt challenges with #191 — and is marked in the README and in `03-connection-reliability.md`; only the key-only-host-plus-one-time-code case remains.

---

## v0.12.0 — A real terminal, beside the old one

- [x] **New terminal (beta), behind a setting.** ConnectBot's termlib (`org.connectbot:termlib`, Apache-2.0, libvterm underneath) drawn by its own Compose `Terminal`, mounted in `TerminalActivity` when *Settings → General → New terminal (beta)* is on. `TerminalActivity` talks to either terminal through `TerminalDisplay` (`net.hlan.sushi.terminal`); the emulator's screen has its own status bar and one key row ([Figma card](https://www.figma.com/design/heP71zbxhc6Mtgpghp0dDw/Sushi?node-id=165-2)), with `EmulatorTerminalViewModel` as its state holder. `TerminalView` and the line-buffer path are untouched and stay the default. `EmulatorTerminalTest` runs the emulator end to end on the local shell's PTY in the minified build.
- [ ] **Decide the default.** After the beta has been used on a phone: make the new terminal the default, and then remove the line-buffer terminal's screen, or keep both. Known gaps to close first: the Gemini conversation and Plays read the session through `TerminalBuffer`'s mirror of the output, which does not resolve cursor movement; text selection, links and the bell are whatever termlib does out of the box and have not been fitted to the app.

---

## Backlog — SSH client completeness

Solid SSH client features that are not core to the conversational goal but round out the product.

| Story | Priority | Notes |
|-------|----------|-------|
| Port forwarding — local to remote (B-7) | P1 | |
| Port forwarding — local through remote to third host (B-10) | P1 | |
| Reusable SSH identity across hosts (A-6) | P1 | |
| ~~Share sheet → SFTP upload (B-15)~~ | — | ✅ Shipped in v0.4.0 |
| SCP phone → host (B-16) | P1 | |
| Phrase quick-access slots in terminal (B-3) | P2 | |
| Phrase search / filter (B-1) | P2 | |
| Play finish notification (B-4) | P2 | |
| On-device log browser (B-5) | P2 | |
| [SOCKS proxy (B-11)](docs/features/tunneled-web-browsing.md) | P2 | Non-VPN foundation for tunneled web browsing |
| Sensor capture to remote file (B-12, B-13, B-14) | P1–P2 | |
| ~~Pin default host (B-8)~~ | — | Moved to v0.9.x, as the prerequisite of the Quick Settings tile and App Shortcuts |
| [Remote agent launcher (B-18)](docs/features/remote-agent-launcher.md) | P1 | Start `claude rc` (or another agent CLI) on the target in a discovered project directory, in `tmux` where available, with the pairing link surfaced as an *Open in Claude* action. Two general Play improvements underneath — interactive Plays and target-discovered parameter choices. Independent of the rewrite plan. [Figma proposal](https://www.figma.com/design/heP71zbxhc6Mtgpghp0dDw/Sushi?node-id=102-2). |
| [Assistant tools (B-19)](docs/features/assistant-tools.md) | P1 | Offer the saved hosts and command execution to an assistant app (Gemini through Android AppFunctions first) as a small set of tools, with `CommandSafety` approval in Sushi and `SecretRedactor` on the output, so that Sushi's own UI can concentrate on the terminal. Step 1, the transport-independent tool layer `RemoteTools`, is merged; the AppFunctions adapter and its settings start from a Figma proposal. |

---

## QA improvements

- **Containerized device-runner hardening** — keep `Device Tests` self-hosted Docker runner setup reproducible (`adb` available in container, explicit host ADB bridge env, clearer preflight failures when no device is visible).
- **UI test reliability on Android 15+** — reduce `NoActivityResumedException` flakes by standardizing wake/unlock/stay-awake prep and documenting that secure lockscreen must be disabled for Espresso device runs.
- **Dependabot auto-merge guard** — see v0.9.x → Process; the auto-merge workflow must refuse branches with non-Dependabot commits.
- **Minified androidTest dependency alignment** — keep `minifiedDebugAndroidTestRuntimeClasspath` versions aligned with app classpath (notably Guava Android flavor) to avoid AGP consistent-resolution breakage.

## Technical Debt

- **`lint-baseline.xml` suppresses 182 findings** (plus 48 live warnings) that no list tracked until 2026-09-21. It is a debt ledger by another name. Pay it down per module: each module the rewrite plan creates starts with no baseline, and `:app`'s baseline shrinks as screens leave it; delete the file at the plan's Phase 6. Until then, a PR may not add to it.

Paid off:

- ~~**View IDs contradicted the documented convention**~~ ✅ Resolved (unreleased) — all 293 declared IDs are now `lower_snake_case`, so the rule `CLAUDE.md` has always stated finally describes the code. 357 XML references and 84 `R.id.*` references moved across 46 files; the 21 files calling `binding.*` needed no edit at all, because view binding derives the same camelCase property from a snake_case ID.
- ~~**Migrate from GoogleSignIn to Credential Manager & Identity Authorization**~~ ✅ Shipped in v0.7.11 (#167) — `play-services-auth` 22.0.0 plus `androidx.credentials` and `com.google.android.libraries.identity.googleid`; `DriveAuthManager` uses `CredentialManager` and Identity `AuthorizationClient`. `GoogleSignIn` no longer appears anywhere in the source.

---

## Far future / ideas

Interesting directions that depend on the conversational core being solid first. No commitment on timing.

- **[Voice I/O enhancements](docs/features/voice-io.md)** — wake word, text-to-speech responses, voice-only mode; includes the Android Auto feasibility assessment (native Auto app not possible — voice-only mode is the in-car path)
- **[Desktop mode / external display support](docs/features/desktop-mode.md)** — hardware keyboard in the terminal, window-resize resilience, adaptive wide layouts for Android 16+ desktop windowing
- **[Home Assistant integration](docs/features/home-assistant.md)** — control smart home devices through the Sushi conversation layer
- **[Persona templates](docs/features/persona-templates.md)** — pre-made `SUSHI.md` starters for web server, dev environment, RetroPie, etc.
- **[Visual system dashboard](docs/features/system-dashboard.md)** — live CPU, memory, temperature, and service status graphs
- **[Proactive monitoring](docs/features/proactive-monitoring.md)** — target-side alerts surfaced on connect ("disk at 95%")
- **[Conversation branching](docs/features/conversation-branching.md)** — fork a conversation to simulate what-if scenarios without executing
- **[LLM-generated skills](docs/features/llm-generated-skills.md)** — ask the system to learn a new capability; generates and saves a script to the target
- **[Tunneled web browsing](docs/features/tunneled-web-browsing.md)** — reach web pages (including a server's internal-only pages) through the SSH connection via dynamic (SOCKS) forwarding; the full "open my pre-selected external browser through the tunnel, revert when done" experience needs an Android `VpnService` (tun2socks), deferred over the extra Play Store review that VPN apps carrying other apps' traffic require. Non-VPN alternatives — SOCKS-only exposure (B-11) or an in-app WebView — remain available for a lighter version

---

*Last updated: 2026-12-26*
