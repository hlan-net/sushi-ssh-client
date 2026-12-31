# Assistant tools

*Backlog B-19 · P1 · proposed 2026-12-28*

## Problem

Sushi's own Gemini conversation competes with the assistant apps a phone already has, and
loses: they have the better models, voice, memory and the user's attention. What those apps
lack is what Sushi has — the saved hosts, the keys, an open SSH session, and a rule for which
commands may run.

## Concept

Sushi offers that to an assistant app as a small set of tools, and its own UI concentrates on
the terminal. The assistant does the talking; Sushi keeps the connections, decides what runs,
and logs it.

The tools do not depend on how the assistant reaches them. The first transport is Android
AppFunctions ("Android MCP" in Google's Connected Apps Platform), the one route where the
assistant calls the app on the phone itself. Remote MCP is not that route: Claude, Gemini and
ChatGPT all call a custom MCP server from their own cloud, so a server inside the app would
need a public address and a phone that stays awake. An HTTP MCP adapter over the same tools
stays possible.

## Tools

| Tool | What it does | Approval | Step |
| --- | --- | --- | --- |
| `list_hosts` | Names of the hosts the user opened to assistants and whether each is connected. No address, user name or credential. | none | 1 |
| `run_command` | Runs a command on a named host over the exec channel and returns exit status and output. Does not touch the interactive terminal. | by `CommandSafety` | 1 |
| `get_command_result` | Result of a command that was still waiting for approval, or still running, when `run_command` returned. | none | 1 |
| `read_terminal` | Last lines of the open terminal, e.g. where an agent in `tmux` stands. | none | 2 |
| `send_to_terminal` | Types text into the open terminal. | always | 2 |

## Rules

- Off by default, and enabled per host. A host that is not enabled does not exist for the
  assistant.
- `CommandSafety` decides: SAFE runs, CONFIRM waits for the user **in Sushi**, BLOCKED never
  runs. The assistant's own confirmation is not relied on — command output is text the
  assistant reads, and could talk it into approving the next command.
- Output leaves the device, so it passes `SecretRedactor` (withheld whole for a command that
  reads a secret source, recognisable secrets redacted otherwise) and an 8,000-character cap, omission marker included,
  that keeps the start and the end.
- Every command that reached the shell is in the command history with its raw result.
- A call waits 60 seconds. After that it returns *pending* with a request id and the command
  carries on; the result is collected once with `get_command_result`.
- A finished result nobody collects is forgotten after 10 minutes, and at most 16 commands
  wait at once. A command cut off without an exit status is reported as *incomplete*, not
  completed.

## Steps

1. **Tool layer** — `net.hlan.sushi.tools.RemoteTools` with JVM tests. No transport, no UI,
   nothing in the app calls it yet. ✅
2. **AppFunctions adapter and settings** — the per-host switch, the approval notification and
   the command-history label for assistant commands change screens and start from a Figma
   proposal. The adapter is `@AppFunction` functions over `RemoteTools`; step 1 runs on a host
   Sushi is already connected to, and opening a connection in the background is decided here.
3. **Try it with Gemini** — internal-testing release, an Android MCP connected app submitted
   for preview testing. Needs the developer account in Google's Connected Apps preview.
4. **Decide** — production release and Google's review, the step-2 tools, an HTTP MCP adapter,
   and what becomes of Sushi's own conversation.

## Open questions

- Whether Android MCP testing works in Finland; availability follows the Play app's countries
  and languages, and no source confirms or rules it out.
- Whether Google's review accepts a tool that runs arbitrary commands.
- How long an AppFunctions call may run in the background, and whether it may open a network
  connection while Sushi is not visible.
- A connected app needs a Terms of Service URL; the site has a privacy policy only.
