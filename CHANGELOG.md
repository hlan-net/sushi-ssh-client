# Changelog

All notable changes to this project are documented in this file.

The format is based on Keep a Changelog and follows semantic versioning.

## [Unreleased]

### Added
- **New terminal (beta)**: *Settings → General → New terminal (beta)* opens sessions on a real terminal emulator (ConnectBot's termlib, libvterm underneath) instead of the line-buffer terminal, so full-screen programs such as vim, tmux and agent CLIs draw as they do elsewhere: cursor addressing, scroll regions, the alternate screen, and answers to the queries programs send the terminal. The screen is built around it (Figma `node-id=165-2`): one status bar with the host, the session's state and End / Connect / Reconnect; the terminal; and one key row with Esc, Tab, a sticky Ctrl that applies to the next key from the row or the keyboard, the four arrows, ^C, and a menu holding Paste, Phrases and Ctrl+D. A drag scrolls back through 10,000 lines and a pinch changes the text size. The app's own remarks (connecting, connected, connection lost) show in the status bar and go to the session log, not into the terminal's grid. Off by default; the choice applies to the next session opened, and the line-buffer terminal is unchanged.
- **A Play parameter can offer choices found on the target**: A parameter with a `choicesCommand` runs that command over the exec channel when the run dialog opens and offers its output lines in a dropdown, with the value last used on that host first; the field stays free text throughout, so a slow or failing command leaves something to type into. The command runs on the terminal session already open on the host, or directly for the local shell — the dialog does not open an SSH connection of its own. The text under the field says which state the picker is in and names the host: still looking, nothing found, could not list, or no session to ask through. Values of `secret` parameters are never remembered. No built-in Play uses it yet and the Play editor cannot set it: second of three steps towards the remote agent launcher.

### Fixed
- **A fast Enter could overtake the last typed characters**: every key press was written to the session on a thread of its own, so nothing kept two presses made close together in order, and a command could be run without its ending. Terminal input now goes through one queue and reaches the server in the order it was typed. Ctrl+C and Ctrl+D go through the same queue, and so do a host's startup command and a Play typed into the session, whether it starts with the terminal or from the Plays tab.
- **Text pasted from the keyboard lost its line breaks**: when a keyboard committed several lines at once — from its own clipboard strip, for instance — the line breaks were removed, so `ls` arrived without the Enter to run it and two lines ran together. Each line break is now sent as Enter, as other terminals do with pasted text; a pasted command that ends in a line break therefore runs. The app's own Paste button is unchanged.
- **A command that prints without end could exhaust the app's memory**: a command run over the exec channel or the local subprocess — by the Gemini conversation, a Play's checks, a parameter's `choicesCommand` — had all of its output collected into one string before anything looked at it, so `yes`, or a `cat` of a large log, grew that string until the timeout or the heap gave way. The backends now keep the first and the last 256 K characters of stdout (and, over SSH, of stderr), put a `[… N characters omitted …]` line where the middle was, and set `truncated` on the result. Output shown live while the command runs is unchanged: every chunk still reaches the listener.

### Security
- **Command history is filtered before it goes to cloud Gemini**: the recent commands added to each prompt used to carry their output as stored, so a `cat .env` asked for once travelled to Google with every later question on that host. The output of a command that reads a secret-bearing source (`env`, `printenv`, `export -p`, anything naming a `.env`, key, credential or token file, `~/.ssh`, `~/.aws`, `kubectl get secret`, `docker inspect` …) is now replaced by `[output withheld: may contain secrets]`, and in everything else — the command line included — recognisable secrets (AWS, GitHub, GitLab, Google, Slack and `sk-` keys, JWTs, `Authorization` headers, passwords in URLs and flags, `PASSWORD=…`-style assignments, PEM private keys) become `[redacted]`. The second step is best effort: a secret with no recognisable shape, printed by a command the first step does not know, still passes. The on-device Nano path is unfiltered, since its prompt never leaves the phone. What is stored and shown in the app's own history is unchanged, and so is the live output of a command the AI runs during a conversation.

## [0.11.0] - 2026-12-26

### Added
- **A wizard for the first Play**: *Make your first Play* on the Plays tab (Figma `node-id=160-2`) explains in four steps what a Play is, saves one called *Uptime* that runs `uptime`, and runs it in a terminal on the local shell. What it leaves behind is an ordinary Play: it can be edited and deleted.
- **Tutorial**: `docs/tutorials/pr-review-play.md` builds a Play that has the Antigravity CLI review the open pull requests of the repositories on a host.

### Changed
- **Interactive Plays open the local shell themselves**: with no terminal open on the local shell, an interactive Play without parameters now opens one and runs there instead of asking the user to connect first. SSH hosts still need an open terminal.

### Fixed
- **Initialize AI Persona** wrote `$(hostname)`, `$HW` and the other system details into `SUSHI.md` as literal text, so the AI never learned which system it was on. They are now filled in. It also replaced an edited `SUSHI.md` and `config.conf` without asking, and failed on hosts whose login shell is not bash. The Play now keeps both files; in a `SUSHI.md` written by an earlier version it fills in the literal placeholders and leaves the rest alone. *Reset to default* in the persona editor still replaces `SUSHI.md`, and now keeps `config.conf`.

## [0.10.1] - 2026-12-26

### Added
- **Plays can run in the terminal session**: A Play marked `interactive` is typed into the open terminal session with `sendCommand` instead of run on a separate exec channel with a 30 s timeout — for a program that runs for hours and needs a TTY. It has no timeout and no captured output, is never recorded in the command history, and needs a terminal session open on the chosen host; without one it says so and sends nothing. `sushi_plays.db` goes from version 2 to 3 with a new `interactive` column, defaulting to off for every existing Play. No built-in Play is interactive yet and the Play editor has no switch for it: this is the first of three steps towards the remote agent launcher (`docs/features/remote-agent-launcher.md`, Figma `node-id=102-2`).

### Fixed
- **Enter did not submit in full-screen programs**: Enter was sent as a line feed (`\n`), which a shell accepts but a program reading the terminal in raw mode sees as Ctrl+J. Antigravity CLI binds that to "insert a newline", so a typed prompt was never submitted. The on-screen Enter key, the soft and hardware keyboards, and the Enter that ends a phrase now send a carriage return (`\r`), as other terminals do. The Enter on a numeric keypad, which was ignored, does the same. Shells behave as before.

## [0.10.0] - 2026-12-25

### Added
- **Startup command per host**: The host editor has a *Startup command* field (Figma `node-id=105-2`). The command is typed into the shell after every successful connection to that host from the terminal, a reconnect included — `tmux attach || tmux new` puts each connection back in the same session. Empty means none. It is stored as the optional `startupCommand` field of the host, absent when unset, so hosts saved by earlier versions load unchanged. SSH hosts only; Plays, the connection test and the persona editor open their own connections and do not run it. A full-screen program started this way — `tmux` included — is sent correctly but does not render readably yet: the terminal still drops cursor addressing, which the terminal emulator of the rewrite plan (§3.3) is for. Commands with plain output work as they do when typed.
- **One-time codes and other server sign-in prompts can be answered**: A server asking for a one-time code (2FA, Duo, Vault OTP), several answers in one round, or an answer shown as typed was declined silently over `keyboard-interactive`, and the connection failed as if the password were wrong. Those rounds now open a "Server sign-in" dialog (Figma `node-id=131-2`) naming the host that asks — the target or the jump host — with the server's instruction and one field per prompt, in the server's order and labelled with its own text, hidden unless the server asks for echo. Answers are never stored and the saved password is never prefilled. The stored password still answers a lone `Password:` prompt without the dialog, and a second password prompt after it was rejected is still declined, so a wrong saved password keeps its "wrong credentials" banner. Cancel, Back, or 120 s without an answer declines the round and shows no error; answers the server rejects end in "Sign-in failed — the server did not accept the answers." The method is still offered only to hosts whose login allows a password, so a key-only host that adds a one-time code (`publickey,keyboard-interactive`) is not reached yet. Closes the remaining part of #191.

### Fixed
- **A reset transcript store could reopen its database**: `GeminiTranscriptDatabaseHelper` started its first session-list load in a coroutine nothing owned, so a helper that `resetInstance()` had already closed could still open the file later, beside the helper that replaced it. On a device this raced the instrumented tests' database reset (`table transcripts already exists`, then `no such table`) and crashed the test process. `resetInstance()` now waits for that load before closing. The session-list refresh after a write no longer throws either: a turn that was stored is not reported as failed because the list could not be re-read. (#233)
- **Voice input works with on-device Gemini Nano alone**: Tapping the microphone checked only for cloud credentials — an API key or a Google account — so a user with Nano, which is preferred by default, was told the key was missing and sent to Settings, though the request would have been answered on-device; typed requests had no such check. Voice input now starts whenever some backend can answer: Gemini enabled, and either cloud credentials or Nano preferred and available, the same test that decides which backend a request is routed to. With neither, the existing message and Settings redirect still appear. The decision moved from `MainActivity` into `ConversationViewModel.requestVoiceInput()`, with JVM tests. (#231)
- **Reboot Host didn't reboot**: The built-in *Reboot Host* Play's script was `logout`, so running it ended the Play's own SSH session and left the host running. It now runs `sudo -n reboot` (Figma `node-id=145-75`). Plays run over the exec channel, which has no terminal, so sudo cannot ask for a password; `-n` makes it refuse at once instead, and the host needs passwordless sudo for reboot, as the Play's description now says. Running it asks first — "Reboot *ekho*? Open sessions will drop." — because Plays do not pass `CommandSafety`, where `reboot` is BLOCKED; Cancel returns to the Play list. The session log says "Reboot sent to *ekho*." even when the reboot drops the Play's connection before an exit status arrives, or "Reboot needs passwordless sudo on *ekho*. Nothing was changed." when sudo refuses. An open terminal on that host reports the drop as "the host is rebooting" without the connection-lost toast — only when the reboot was sent, so a refused one leaves the next real drop reported as an error.
- **A corrupt saved-hosts file silently deleted every host**: `SshSettings.getHosts()` swallowed any JSON parse failure and returned an empty list with no trace; the next write — adding or editing a host, or the local-shell seed on every app start — then saved that empty state over the old one, and every host was gone. Every successful write now also stores the written list as a backup (`ssh_hosts_json_backup`), and an install from before this change gets one on its first good read. A parse failure flags the corruption once and freezes the backup until the user answers; the app-start seed leaves an unparseable blob alone. Hosts then shows a notice (Figma `node-id=145-2`) that only its buttons close, so a stray tap or Back cannot throw away the choice: *Restore* brings back the backup and keeps any host added in the meantime — the newer copy wins for a host in both, and the local shell is not duplicated — while *Dismiss* answers it for good. With no backup, the notice says so and offers only Dismiss.
- **A Play parameter containing a single quote broke — and could escape — its command**: `ShellUtils.shellQuote` escaped `'` as `'\"'\"'` instead of `'\''`, leaving the quoting unbalanced. A value such as `o'brien` rendered a command the shell rejected, and a crafted value could run text outside the quotes. Values now round-trip through a real shell in `ShellUtilsTest`.
- **The AI no longer auto-runs commands that only start read-only**: `CommandSafety` judged each segment by its first word, so `ls & rm -r x`, `echo $(…)`, `echo x > file`, `env <command>`, `find … -delete` and similar were SAFE and ran without a question. They are CONFIRM now; `2>/dev/null` and `2>&1` stay SAFE, and nothing became more permissive.
- **Sending feedback could wait forever**: the GitHub issue request had no connect or read timeout; it now gives up after 15 s like the sign-in requests.
- **A connection listener can unregister from inside its own callback**: `TerminalSessionHolder` no longer throws `ConcurrentModificationException` when it does.
- **The Gemini API key is no longer part of the request URL**: with an API key (not Google sign-in), the key was sent as `?key=…` on both the model list and the generate request, where a proxy log or a connection error message could record it. It now travels in the `x-goog-api-key` header.
- **The AI no longer auto-runs commands that never exit**: `tail -f`, `journalctl -f`, `docker logs -f`, `ping` without `-c` and `top` outside `-b -n` were SAFE, ran with nobody to interrupt them, and came back empty after the 30 s timeout. They are CONFIRM now; `tail -n`, `ping -c 4` and `top -bn1` stay SAFE.
- **Blocked commands stay blocked when spelled with quotes**: `re'boot'`, `"shut"down` and `power\off` were only CONFIRM; they are BLOCKED like the plain spellings.
- **An unreadable Gemini history database no longer crashes the app at start**: the first load of the session list ran in a scope with nothing to catch its failure.
- **The AI asks before running read-only tools with an option that writes or runs something**: `CommandSafety` still let a few through as SAFE. An option written together with its operand or inside a cluster (`sort -o/tmp/sorted`, `sort -uo/tmp/sorted`, `date -s2020-01-01`, `hostname -F/tmp/name`) is recognised like the separate form; arguments are read without their quotes and backslashes, as the shell passes them (`find . '-delete'`, `find . -del''ete`, `tail '-f'`), and one the shell expands first (`find . -name $pattern`, `{-delete,-print}`) asks; `sort --compress-program`, `sort --out` and their abbreviations, `ip -batch` and `ip netns exec` ask; `ifconfig` and `iwconfig` run unprompted only with the options that choose what is listed. All of these are CONFIRM now. `sort -t: -k2`, `date -dyesterday`, `hostname -s`, `ip -brief link` and `ifconfig -a` stay SAFE, and nothing became more permissive.
- **Closing the local shell while it is in use is safe**: input, resize and the reader thread could call into the native PTY session while `disconnect()` was freeing it, and the handle they shared was not visible across threads. Each connection is now a session with its own lock; the session is freed only once every call into it has returned, and a read or a write still waiting in the PTY is ended by the disconnect instead of holding it up. `connect()` and `disconnect()` are serialized, and the close callback is reported only when the shell ends on its own.
- **The active connection is published as one snapshot**: `TerminalSessionHolder` replaced the backend, the host configuration and the SSH client one after another, so a reader on another thread could see parts of two connections. They are now read and replaced together.

### Changed
- **Faster settings and Gemini history**: the encrypted preferences are opened once per process instead of on every read of a settings class, and the Gemini session list is one query instead of one per session.
- **Dependencies**: removed `com.jcraft:jzlib` 1.1.3, which nothing used. Updated: JSch 2.28.9; Compose BOM 2026.12.00 with the Kotlin Compose plugin 2.5.0; ML Kit GenAI Prompt 1.0.0, its first stable release; `androidx.core` 1.20.0; Google API Client 2.9.4 and HTTP Client 2.2.1; Android Gradle Plugin 9.5.3; Gradle 9.9.4.

## [0.9.0] - 2026-11-24

### Added
- **Servers that accept only keyboard-interactive login can be reached**: `SshClient` listed `keyboard-interactive`, but JSch skips the method before sending a request unless the session's `UserInfo` can answer it, so a server with `PasswordAuthentication no` behind PAM could not be reached at all. `KeyboardInteractiveUserInfo` now wraps each session's `UserInfo` and answers a single echo-off password prompt with that hop's saved password, once per session. Everything else — one-time codes, several prompts, echo-on prompts — is still declined and falls through to the next method; those need a dialog, proposed in Figma under #191. `PreferredAuthentications` lists `password` before `keyboard-interactive`, so servers that accept password log in exactly as before.

### Fixed
- **The Flash model choice in Settings no longer worked**: `GeminiClient` hard-coded `gemini-1.5-flash` for Flash and `gemini-2.5-pro` for Pro; the former stopped existing on ai.google.dev, so choosing Flash failed every request, and a fresh check while fixing this found `gemini-2.5-pro` is now access-restricted to accounts that used it before, not merely "a generation behind" as first thought. Settings now stores a capability — *fast* or *capable* — instead of a model id; `GeminiClient` resolves that to whichever id `GET /v1beta/models` currently offers (cached for a week, per API key or Google account, since which models a caller may use differs by credential), preferring the highest-versioned match and treating "preview" as a tie-breaker rather than a disqualifier, since a generation can ship preview-only for a long stretch. A network hiccup falls back to the last cache, and having neither falls back to a hard-coded id one last time — the same failure mode as before, just now the rare case instead of guaranteed. The cache's owner, id list and timestamp are stored as one record, so a write interrupted between keys can no longer pair one credential's list with another's owner.

### Changed
- **`TerminalView` renders a `TerminalBuffer` instead of owning the line buffer itself**: The escape-sequence filter, carriage-return overwrite, backspace erase and line/char trimming lived as private state on the `AppCompatTextView` subclass itself, so none of it could be unit-tested without an Android instrumentation runner. That logic — no Android dependency in any of it — is now `TerminalBuffer` (`net.hlan.sushi`), a plain Kotlin class; `TerminalView` holds one and renders its text, still doing the ANSI-to-`Spannable` colour pass itself since that needs `Context.getColor` and `ColorUtils`. `TerminalViewEscapeTest` and `TerminalViewLogLineTest` move from `androidTest` to `testDebugUnitTest` as `TerminalBufferEscapeTest` and `TerminalBufferLogLineTest`, with the same assertions; the few that checked the rendered (colour-code-stripped) text now check `TerminalBuffer.render()`, a pure-text stand-in that strips the same escape sequences without resolving any colour. No behaviour change. First step of `ROADMAP.md` v0.9.0's `TerminalBuffer` seam — `TerminalView` itself is unaffected further until the rewrite plan's terminal emulator, if and when that is taken up.
- **The AI conversation is a full screen, not a dialog**: The `AlertDialog` `MainActivity` built — one activity inflating a `RecyclerView` transcript, switches and a text field inside a fixed-height dialog — cannot go full screen, sit beside the terminal, or reopen from history, and the CONFIRM question popped a second, separate system dialog on top of it. `ConversationScreen` (`net.hlan.sushi.conversation`) replaces it: a Compose screen, mounted over `MainActivity` and shown/hidden rather than recreated, that renders `ConversationViewModel`'s state directly — including the CONFIRM question inline in the transcript, where the Figma proposal (`node-id=103-2`) puts it, instead of a second dialog. `DialogGeminiControlsBinding` and its layout are gone. Second and final step of `ROADMAP.md` v0.9.0's conversation screen.
- **The AI conversation survives rotation**: Its transcript, streaming output, pending confirmation and the raw / troubleshooting toggles lived in `MainActivity` fields, so turning the phone while the AI was mid-command discarded the transcript and the question it was about to ask. They now live in `ConversationViewModel` (`net.hlan.sushi.conversation`), which the activity only renders; a CONFIRM dialog that was open reappears after rotation with the same command. The pre-connection path (a command suggestion with nothing to run it on) goes through the same state, so the transcript no longer has two owners. The ViewModel has JVM unit tests for every intent — send, confirm, decline, raw mode, host switch — that previously could only be checked on a device. First step of `ROADMAP.md` v0.9.0's conversation screen; the Compose BOM and compiler plugin enter the build here, with no Compose code yet.
- **Disconnecting no longer claims Gemini is off**: The terminal page's status line fell back to "Gemini is off" whenever the SSH session ended, whatever the settings said. It now shows the Gemini availability text again, as before a connection.
- **Privacy policy covers GitHub feedback and what a Gemini request carries**: The policy said only that request text goes to Gemini. A request also carries command output, the target's `SUSHI.md`, the saved host list and recent commands, and in-app feedback is posted as a public GitHub issue; both are now stated.
- **Dependencies**: Compose BOM 2026.11.01 (Compose 1.13), which needs `compileSdk` 37.1 — `targetSdk` stays 36, so no runtime behaviour change; Bouncy Castle 1.87; JSch 2.28.8; Android Gradle Plugin 9.5.2; Gradle 9.9.2.

## [0.8.3] - 2026-09-20

### Fixed
- **Terminal was unreadable in light mode**: The terminal screen painted a fixed dark background while its buttons took their colour from the day/night palette, so in light mode every key label was `#0E1B16` on `#0F1514` — a contrast ratio of 1.04:1, against the 4.5:1 that normal text needs. The labels were drawn, just invisible; only Ctrl+C escaped, by overriding with `?attr/colorError`. The terminal now follows the system theme, light or dark, and the Gemini transcript bubbles with it. The ANSI colours came along: they were the raw `Color` constants, which suit a dark terminal but put pure yellow at 1.1:1 and white at 1.1:1 on a light background, so there are now two palettes. Every colour clears 4.5:1 against its background, apart from ANSI black in dark mode at 3.25:1 — a terminal's black is the dim colour and is meant to recede.
- **ANSI backgrounds painted text on its own colour**: `ESC[40m`–`ESC[47m` reused the foreground palette, whose entries are chosen to be read *on* the terminal background rather than behind text. In dark mode `ESC[47m` put `#E6F1ED` behind the `#E6F1ED` default text and in light mode `ESC[40m` did the same in reverse — both exactly 1.00:1, a blank rectangle where the output should have been. Backgrounds are now their own palette of surface tints per theme, each keeping the default terminal text at 4.5:1 while staying visibly apart from `sushi_terminal_panel` — the surface `TerminalView` is actually painted on, which is not the screen behind it. SGR also lets a program pair any foreground with any background, and the two palettes are tuned against the terminal background rather than against each other, so a foreground that still falls short of 4.5:1 is shifted toward white or black until it clears — iTerm2's "minimum contrast" in miniature, keeping the colour's hue for as long as it can.
- **Prompt escape codes printed as text**: The terminal filtered OSC sequences and CSI sequences and nothing else, so every other escape had its payload land in the buffer while the invisible `ESC` in front of it did not. `ESC =` and `ESC >` (keypad mode) and `ESC ( B` (select the ASCII charset) are exactly what a shell emits around its prompt, so a line that should have read `larry@edge:~ $` arrived as `=(B larry@edge:~ $`, and `ESC 7` / `ESC 8` left stray digits behind. The filter now understands the shape of an escape sequence rather than one case of it: the string sequences (OSC, DCS, SOS, PM, APC) run to their `BEL` or `ST`, a charset designator takes its one further byte, any other two-byte escape takes its final byte, and only CSI is passed through for the colour parser. Those leaked bytes also fed backspace, which walked over them as if they were typed characters. An `ESC` now also re-synchronises inside a string sequence, so a remote that cut an OSC short no longer swallows the next sequence and everything after it up to the 2048-byte guard.
- **Gemini responses were invisible**: The response bubble is solid `sushi_ink` in both themes but drew its text in `sushi_terminal_text`, which is `#E6F1ED` on `#E6F1ED` in dark mode — 1.00:1. Making the terminal theme-aware would have brought light mode down with it, at `#0E1B16` on `#0E1B16`. The bubble now uses `sushi_mist` as its on-colour, matching the prompt bubble beside it, and reads at about 16:1 in both themes.

## [0.8.2] - 2026-09-16

### Added
- **Command history from the terminal**: Up and Down arrow buttons send the ANSI cursor sequences to the shell, so `history` is reachable from the phone. Nothing in the app emitted them before and `TerminalView`'s input connection handled only Enter, Tab and Backspace, so the shell's history was unreachable however it was pressed — a hardware keyboard's arrows were dropped too, and those now work as well. Left and Right are deliberately not sent yet: the shell would handle them correctly, but `TerminalView` is a line buffer with no cursor of its own, so a mid-line edit would send the right command while drawing the wrong line. They come with cursor emulation.

### Fixed
- **Terminal status lines ran into each other and into the shell**: Connecting showed `[Terminal] Connecting...Connected to ekho (larry@192.168.1.11:22) · ssh.larry@ekho:~ $` on a single line, which reads as a host named `ssh.larry@ekho` that does not exist. It is three unrelated strings: the connect log, then "Connected to %1$s." whose argument ends in the host kind `ssh`, then the shell's own prompt. None of the status strings carried a newline and the terminal only breaks a line on a real one, so each continued whatever was on screen. Status lines now get a line each; remote output is untouched, since its line discipline is the remote's. The Plays session log had the same split — it read correctly only after a refresh — and is fixed with it.

## [0.8.1] - 2026-09-15

### Fixed
- **Jump server connection failed when the two hosts use different login methods**: The bastion session took its authentication methods from the *target* host's preference, so a key-auth target meant the jump host's password was never offered — `SshClient` skipped `setPassword`, JSch fell through to a `UserInfo` that declines to prompt, and the connection died as `Auth cancel for methods 'publickey,password'` behind a "check bastion host settings" banner. The jump host is a saved host in its own right, so it now authenticates on its own preference, carried through by `SshSettings.resolveJumpServer`. The shared private key is loaded whenever either hop wants it, which also fixes the mirror case: a password-auth target in front of a key-auth bastion. Hosts saved before this change have no stored jump preference and fall back to `auto`, which offers both methods, so no working setup changes behaviour. Each session now also sets `PreferredAuthentications` from its own plan: identities live on the shared JSch instance and its default list offers `publickey`, so a host set to Password would otherwise still authenticate with the key — and a server with a low `MaxAuthTries` could exhaust its attempts before password was reached.

### Changed
- **Bouncy Castle 1.85.2 → 1.86**: Routine dependency update. JSch uses the provider for the crypto Android's own JCE does not supply across the app's supported range (Ed25519 host keys from minSdk 26, ML-KEM); 1.86's fixes are in the OpenPGP and LMS APIs, which Sushi does not use.
- **CI: stop installing the withdrawn Android SDK Tools package**: `android-actions/setup-android@v4` installs `tools platform-tools` by default, and the obsolete `tools` package has been removed from Google's SDK repository, so every build, emulator and release job died on its first step with `Failed to find package 'tools'`. The package list is now pinned to `platform-tools`. No effect on the app.

## [0.8.0] - 2026-09-12

### Added
- **Command history**: Every command Sushi runs — from the AI conversation, Raw Terminal Mode, or a Play — is stored locally in SQLite (`CommandHistoryDatabaseHelper`) with its host, condensed output, exit status, and source. A new Command history screen on the Terminal tab searches the log, filters by host, and offers copy / delete / re-run; re-run hands the command back to the conversation so it still passes `CommandSafety` classification. History is capped at 500 entries per host (oldest pruned on insert) and blocked commands are never recorded. A Play that substitutes a parameter marked `secret` into its command — the managed "change user password" play, for instance — is not recorded at all: the rendered command holds the typed password in plaintext, and a redacted one would be worse than no entry, since re-running it would send the mask to the shell as if it were the password. The search field debounces, so a burst of keystrokes runs one query rather than one per character.
- **AI context from history**: The most recent commands for the connected host are injected into the model prompt alongside `SUSHI.md`, so the AI can answer "has disk usage changed since last time?" without re-running the check.
- **AI-powered troubleshooting**: The conversation now chains multi-step diagnosis automatically — command → output → interpretation → next command — until the AI reaches a conclusion. Each step is still classified by `CommandSafety`: a CONFIRM-tier step stops and asks the user before continuing, a BLOCKED step ends the run. Chains are capped at 5 commands per message and stop on a repeated command; a "Multi-step troubleshooting" switch in the Gemini dialog turns the behaviour off. Directive parsing lives in `ExecuteDirective`, shared by the initial reply and every interpretation, and accepts a command the model puts on the line below the `EXECUTE:` marker instead of dropping it silently into the text shown to the user.
- **Complete Finnish, German, Swedish and Spanish translations**: All 508 translatable strings now exist in every locale — 652 new translations, including everything added since v0.7.x (setup checklist, accent colors, persona editor, host-key trust and change dialogs, SFTP download, Gemini history, GitHub feedback) and this release's command history, troubleshooting and multi-host strings. `lintDebug` passes again as a result; symbol-only resources (the checklist markers, the `%1$s · %2$s` metadata format) are marked `translatable="false"` rather than copied into each locale.
- **Local databases excluded from backup**: The command-history and Gemini-transcript databases are now excluded from cloud backup and device-to-device transfer. Both store executed commands and their output verbatim, which can contain tokens or credentials printed on the target; previously only shared preferences were excluded.
- **Multi-system awareness**: The AI prompt now carries an Infrastructure section describing the user's other saved hosts (role, address, jump-host relations) with the connected one marked, so cross-system questions can be answered without connecting. The Gemini dialog shows which host it is talking to, and switching hosts mid-conversation marks the boundary in the transcript.

### Fixed
- **Crash on Android 12L and older when running any command**: `SshClient.execCommand` read stderr through `ByteArrayOutputStream.toString(Charset)`, which only exists from API 33; below that it throws `NoSuchMethodError` on every exec. The app's minSdk is 26.
- **Crash on Android 8.x when sending feedback with device info**: `GitHubIssueClient` called `PackageInfo.longVersionCode` (API 28+) directly; it now goes through `AppUtils.getAppVersionInfo`, which picks the right API for the running OS.
- **German "Frase" → "Phrase"**: The German locale used the Spanish word for the Phrases feature throughout the menu, list and dialogs.

## [0.7.12] - 2026-09-09

### Added
- **Remote persona editor**: Read and edit the target's `~/.config/sushi/SUSHI.md` from Settings → Gemini → Edit persona, with save validation, an overwrite confirmation, and a "Reset to default" that re-runs the init script. Content is written via a temp file and atomic move so a failed save can't truncate the existing persona (#174).
- **SFTP download (host → phone)**: New "Download file" action on the terminal tab pulls a remote file to the device and offers Open/Share through a `FileProvider` `content://` URI; adds `SshClient.sftpDownload` mirroring the existing upload path (#173, B-17).
- **Custom conversation log location**: Reads the `log_dir` key from `~/.config/sushi/config.conf` on the target and honours it (falling back to `~/.sushi_logs`), so conversation logs can be directed to a mount point, RAM disk, or network share (#172).

### Fixed
- **GitHub sign-in reliability**: The device-flow login no longer aborts on a single transient poll error (e.g. a momentary network drop while switching to the browser); the flow keeps polling until the code is approved or expires, cancellation is propagated, and genuine OAuth errors still end it immediately (#176, fixes #175).

## [0.7.11] - 2026-09-08

### Added
- **SSH Host Key Verification (TOFU)**: Added Trust-On-First-Use host key validation with fingerprint dialog, untrusted key warnings, and mismatch detection to protect against MITM attacks (#161).
- **Encrypted Private Key Passphrase Support**: Support for passphrase-protected private keys in both legacy PEM and OpenSSH bcrypt formats, with in-memory caching during active sessions (#161).
- **Host Keys Management**: Added `HostKeysActivity` allowing users to view and remove stored host keys.

### Changed
- **Credential Manager Migration**: Migrated Google Drive authentication from deprecated `GoogleSignIn` to modern Android `CredentialManager` and Google Identity `AuthorizationClient` (#167).
- Upgraded Android Gradle Plugin (AGP) to 9.4.0 (#169).
- Upgraded Gradle Wrapper to 9.7.1 (#159).
- Upgraded JSch (`com.github.mwiede:jsch`) to 2.28.7 (#157).
- Upgraded Google Identity (`com.google.android.libraries.identity.googleid:googleid`) to 1.2.0 (#168).
- Upgraded Google API Client (`com.google.api-client:google-api-client-android`) to 2.9.1 (#171).
- Upgraded AndroidX AppCompat to 1.8.0 (#155).

### Fixed
- Fixed CI test runner argument forwarding on AGP 9.4.0+ (#169).
- Handled headless emulator window focus in device QA tests gracefully via `assumeTrue` (#162, #169).
- Added device and SIM unlock helpers for Espresso instrumented test runs (#163).

### Changed
- Gari amber is now the default accent color for fresh installs (previously Coral), and is listed first in the Settings picker.

### Fixed
- Changing the accent color now applies immediately across the whole app. Previously only the Settings screen itself updated right away; other screens (e.g. the main Terminal/Plays view) kept the old color until the app was force-stopped and reopened, because the accent overlay is applied per-Activity in `onCreate()` and screens already in the back stack weren't recreated. Selecting a new accent now restarts the app's task so every screen picks it up immediately; any active SSH session is unaffected since it lives outside the Activity.
- Tapping "Talk to Gemini" before Gemini is set up silently opened Settings on the General tab with no explanation. It now shows a toast explaining what's missing (Gemini is off, or no API key/Google sign-in yet) and opens straight to the Gemini tab.
- The Phrases picker used a plain text list where phrases with long commands ran together with no visual separation, reading as one block of text rather than a list of choices. It's now a list of distinct cards (one phrase per card, command preview truncated to one line), matching the Manage Phrases screen's style.
- Settings > SSH's "Hosts and keys" section only had a Keys button despite the name. Added a Hosts button next to it.

## [0.7.9] - 2026-08-13

### Added
- Accent color picker in Settings > General: choose between Coral (the v0.7.8 default), Wasabi (green), Gari amber, and Terracotta for the primary action color, independent of the Light/Dark theme mode. Each option is tuned separately for light and dark mode and meets WCAG AA contrast against its button text.

### Fixed
- The Terminal/Plays tab indicator and the Gemini user chat bubble were hardcoded to the accent color resource instead of following the theme, so they didn't update when switching accent colors. Both now follow `?attr/colorPrimary` like the rest of the UI.

## [0.7.8] - 2026-08-13

### Changed
- Only the primary action per screen (Connect, Plays) now uses the accent button style. Secondary/navigation buttons and text links (Return to terminal, Switch host, Settings, Manage Plays, Copy log, Clear log, About, and the equivalent buttons throughout Settings) now use an ink-colored outline/text style instead of the accent color, so the UI shows which action matters most at a glance.
- Replaced the green accent color with a coral/salmon tone sampled from the app icon's fish color, so the primary action color matches the app's own branding.

## [0.7.6] - 2026-08-05

### Changed
- Feedback sign-in now uses GitHub's OAuth Device Flow instead of a manually pasted personal access token: tap "Sign in with GitHub" in Settings, enter the shown code at github.com/login/device from any browser. No token to copy-paste on a phone keyboard, and no client secret is embedded in the app.

### Fixed
- Fixed GitHub sign-in network errors escaping uncaught instead of failing gracefully, and added connect/read timeouts so a stalled connection can't hang the sign-in dialog indefinitely.
- Fixed the account status showing "Not signed in" when a token was present but the username lookup failed.
- Fixed the sign-in dialog's Cancel button not stopping the background device-flow polling.

## [0.7.5] - 2026-08-05

### Added
- In-app feedback: a new Feedback section in General settings stores a fine-grained GitHub token (Issues-only) in encrypted preferences and lets the user file feedback straight from the app as a `from-app`-labeled GitHub issue, optionally attaching app version and device info.

### Changed
- Upgraded com.github.mwiede:jsch from 2.28.4 to 2.28.6.
- Upgraded androidx.constraintlayout:constraintlayout from 2.2.1 to 2.2.2.
- Upgraded Android Gradle Plugin (com.android.application) from 9.3.0 to 9.3.1.
- Upgraded com.google.mlkit:genai-prompt from 1.0.0-beta3 to 1.0.0-beta4.

### CI
- `from-app` issues are auto-assigned to the Copilot coding agent.
- Green non-major dependabot PRs are merged automatically by a daily sweep.

## [0.7.4] - 2026-07-26

### Fixed
- Fixed SSH sessions dropping when Sushi is backgrounded: a foreground service (`SshConnectionService`) now keeps the process alive while a terminal session is connected, with a persistent "Session active" notification offering a one-tap disconnect.
- Fixed `TerminalView` leaking raw OSC escape-sequence payloads (e.g. window-title text like `0;some title`) into the rendered terminal output; OSC sequences are now stripped like the existing CSI ones.
- Fixed bare `\r` (progress bars, spinners, in-place redraws) being silently dropped instead of overwriting the current line, including when the `\r` and the following character arrive in separate read chunks.
- Fixed backspace echo (`\b \b`) not erasing typed-then-deleted characters in the terminal, and made the erase skip over trailing ANSI escape sequences so it never corrupts an open color/CSI sequence.

### Changed
- Upgraded com.github.mwiede:jsch from 2.28.3 to 2.28.4.
- Upgraded org.bouncycastle:bcprov-jdk18on from 1.84 to 1.85.
- Upgraded Android Gradle Plugin (com.android.application) from 9.2.1 to 9.3.0.
- Upgraded com.google.http-client:google-http-client-android from 2.1.1 to 2.2.0.
- Upgraded com.google.mlkit:genai-prompt from 1.0.0-beta2 to 1.0.0-beta3.

## [0.7.3] - 2026-07-08

### Fixed
- Fixed corrupt `pathData` in `ic_content_paste` drawable that caused `TerminalActivity` to crash at layout inflation on Android 17 (API 37) with `IllegalArgumentException` from `PathParser`.
- Fixed ProGuard keep rules for instrumented tests so `minifiedDebug` test APKs build and run correctly.

### Changed
- Added API 37 emulator job to the CI workflow; added `LayoutInflationTest` to catch drawable inflation regressions on the target SDK.

## [0.7.2] - 2026-07-05

### Added
- Added Raw Terminal Mode toggle to the Gemini dialog — input goes straight to the shell, bypassing the AI layer, while still going through `CommandSafety` classification and the conversation transcript.
- Added incremental output streaming for AI- and raw-mode command execution: `TerminalBackend.execCommand` now takes an `onChunk` callback so long-running command output appears in the Gemini dialog as it's produced instead of only after the command finishes.

## [0.7.1] - 2026-06-22

### Fixed
- Fixed SshClient exception classification for "auth cancel" JSchException patterns.

### Changed
- Removed 'RPi5' runner label requirement from the device-tests GitHub Actions workflow.
- Updated Android compileSdk to 37 to support newer dependency libraries.
- Upgraded com.github.mwiede:jsch from 2.28.2 to 2.28.3.
- Upgraded androidx.core:core-ktx from 1.18.0 to 1.19.0.
- Upgraded com.google.android.gms:play-services-auth from 21.5.1 to 21.6.0.

## [0.7.0] - 2026-06-01

### Added
- Added terminal copy-paste support with dedicated Paste button and context menu integration.
- Added intelligent selection preservation in terminal view when buffer updates or trims.

### Changed
- Hardened device QA pipeline to run instrumented tests against minified builds to catch obfuscation bugs earlier.
- Added ADB systemd service helper for Debian-based CI environments.
- Updated Material Components to 1.14.0, Android Gradle Plugin to 9.2.1, Gradle wrapper to 9.5.1, and Coroutines to 1.11.0.

## [0.6.1] - 2026-05-05

### Fixed
- Fixed a startup crash in minified/release builds caused by enum obfuscation when loading persisted host config (`NoSuchFieldException: SSH`).
- Preserved `HostKind` enum constant names used by Moshi deserialization.

### Changed
- Replaced deprecated `actions/upload-release-asset@v1` step with `gh release upload` in the release workflow.
- Updated Google Play upload action input from deprecated `track` to `tracks`.
- Added machine-specific Android SDK setup guidance in documentation.

## [0.5.0] - 2026-03-28

### Added
- **Conversational AI with target system**: Talk directly to your connected Raspberry Pi/Linux system using Gemini.
  - System persona configured via `~/.config/sushi/SUSHI.md` on target (auto-generated on first use).
  - Star Trek computer-style responses where the system responds in first person.
  - Three-tier command safety model: SAFE (auto-execute), CONFIRM (ask user first), BLOCKED (never allow).
  - Support for both text and voice input in conversation dialog.
  - Conversation logs saved to `~/.sushi_logs/` on target system with timestamps.
  - Works with both Gemini Cloud (Flash/Pro) and on-device Gemini Nano.
- Added `PersonaClient` for reading and managing SUSHI.md persona configuration from target.
- Added `CommandSafety` classifier with comprehensive regex patterns for safe/confirm/blocked commands.
- Added `ConversationManager` to orchestrate AI conversation flow, command execution, and safety checks.
- Added `SshConnectionHolder` singleton to share SSH connection state between Terminal and Main activities.
- Added `ConversationTurn` data class for conversation history tracking.
- Added "Initialize AI Persona" managed Play to install persona framework on target systems.
- Added conversational response methods to `GeminiClient` and `GeminiNanoClient`.
- Added conversation UI elements in Gemini dialog: text input field, send button, IME action support.
- Added 9 new conversation-related strings with full localization (de, fi, sv, es).

### Changed
- Enhanced Gemini dialog to support dual input modes: voice (existing) and text (new).
- Updated `TerminalActivity` to track connection state via `SshConnectionHolder`.
- Updated `MainActivity` with ~260 lines of conversation integration logic.
- Conversation only becomes available after SSH connection is established (connection-first architecture).

## [0.4.3] - 2026-03-27

### Fixed
- Fixed terminal mode duplicate virtual keyboard input where short commands could be sent twice (for example `cd` becoming `cdCD`).

### Changed
- Updated terminal IME flags to reduce transformed/replayed text commits from virtual keyboards.

## [0.4.2] - 2026-03-06

### Fixed
- Fixed connection dropping when the soft keyboard opened/closed by moving PTY resize off the UI thread.
- Improved SSH session stability with `xterm` PTY type and more frequent keepalive.
- Improved disconnect detection by triggering connection-closed handling directly from shell reader callbacks.

### Added
- Added `connectionStaysAliveAfterTerminalUiConnect` instrumented test for keyboard open/close stability.

## [0.4.1] - 2026-03-05

### Fixed
- Fixed crash from coroutine binary incompatibility by pinning `kotlinx-coroutines` to `1.9.0` for ML Kit compatibility.

### Changed
- Migrated to AGP `9.0.1` and Gradle `9.1.0`.
- Improved Espresso device QA stability by disabling autofill overlays and adding focus retry handling.

## [0.4.0] - 2026-03-04

### Added
- Added Gemini Nano on-device inference via ML Kit GenAI Prompt API (no API key or network required for inference on supported devices).
- Added user-initiated Gemini Nano model download and status display in Settings.
- Added Nano preference toggle: when enabled and Nano is available, inference is routed on-device; otherwise falls back to cloud.
- Added cloud model selector (Flash / Pro) in Gemini settings, defaulting to `gemini-2.5-pro`.
- Added Android Share target: Sushi now appears in the system Share sheet for text and files, uploading via SFTP to a selected host.
- Added Gemini conversation transcript: the Gemini dialog now shows a scrollable chat history of all prompts and responses in the session.
- Added shared phrase picker helper to eliminate code duplication across activities.
- Added Material Design icons across all screens and dark mode color scheme.

### Changed
- Bumped `minSdk` from 24 to 26 (required by ML Kit Prompt API; drops Android 7 support).
- Updated translations for all new strings in de, fi, sv, es locales.
- Bumped app version to `0.4.0` (`versionCode` 13).

## [0.3.0] - 2026-03-03

### Added
- Added terminal font size setting (Small/Medium/Large/XL) in Settings > General.
- Added Drive log upload on terminal disconnect (automatic when always-save is enabled).
- Added copy-command button to Gemini dialog.
- Added Gemini interaction logging to the console log (prompt and generated command recorded for each voice request).
- Added settings button and return-to-terminal button on main screen.

### Fixed
- Fixed SSH session being destroyed on screen rotation (orientation changes no longer disconnect).
- Fixed Drive uploads landing in Drive root — all logs now go to a `sushi-logs/` folder (created automatically).
- Fixed Drive upload errors showing only a generic message — actual error detail is now shown.
- Fixed console log (plays/Gemini activity) never being uploaded to Drive — it is now uploaded after each play run.
- Added ProGuard keep rule for `ListAdapter.getCurrentList()` stripped in minified builds.

### Changed
- Redesigned main screen and Settings into tabbed carousel layouts.
- Unified Google Sign-In: Drive auth now requests both Drive and Gemini scopes; Gemini supports OAuth2 bearer token with API key fallback.
- Migrated Gemini API calls to coroutines with HTTP timeouts (15s connect / 30s read).
- Added translations for new strings in all 5 locales (en, fi, sv, de, es).
- Bumped development version target to `0.3.0-dev` (`versionCode` 11).

## [0.2.1] - 2026-03-01

### Fixed
- Fixed startup crash on some devices (including Pixel) caused by legacy host configs with missing `authPreference`.
- Hardened terminal text rendering fallback to avoid startup failures from malformed cached output.
- Improved terminal output line-ending behavior to avoid extra/missing newlines in interactive command output.

### Changed
- Bumped app version to `0.2.1` (`versionCode` 10).

## [0.2.0] - 2026-03-01

### Added
- Added a collapsible session tools section in the main screen to keep secondary actions hidden by default.
- Added a Gemini control modal so voice interaction and Gemini output no longer occupy permanent space on the main screen.
- Added tabbed sections in Settings (General, Gemini, Drive) to reduce vertical clutter.
- Added a dedicated Terminal mode screen for direct shell interaction with live input, Enter/Tab/Backspace, and Ctrl+C/Ctrl+D controls.
- Added a Plays system with managed predefined plays and per-run host selection.
- Added host-level SSH authentication preference (auto/password-only/key-only).
- Added jump-server support with host-list selection and dependent host cleanup.
- Added settings quick actions, connection testing, and copyable diagnostics.
- Added local SSH test wizard defaults with optional jump-server credentials.

### Changed
- Simplified the main UI by replacing inline Gemini details with a compact status and modal entrypoint.
- Switched main flow to terminal-first session startup.
- Improved terminal rendering/input behavior and reconnect handling.
- Bumped app version to `0.2.0` (`versionCode` 8).

## [0.1.3] - 2026-02-27

### Added
- Added phrase validation for required fields and duplicate-name prevention in phrase create/edit flows.
- Added phrase import upsert behavior by phrase name to avoid duplicate entries during JSON imports.
- Added managed key phrases created from key generation:
  - `Install SSH Key`
  - `Remove Sushi SSH Keys`
- Added timestamped SSH public key comments in generated keys:
  - `Sushi - SSH client key yyyy-MM-dd HH:mm`
- Added device QA coverage for managed key phrase creation and selection.
- Added SSH integration coverage for multi-command execution and response verification.

### Changed
- Updated phrase delete confirmation to include the selected phrase name and destructive-action warning.
- Bumped app version to `0.1.3` (`versionCode` 7).

## [0.1.2] - 2026-02-26

### Changed
- Maintenance and integration updates for local SSH testing and QA automation.
