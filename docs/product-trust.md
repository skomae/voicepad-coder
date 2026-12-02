# VoicePad Coder — control, visibility, trust

A phone that an agent can drive, build on, and install to is only useful if the user
never has to wonder what it is doing. This is the rulebook for that: who holds
control, what the user can always see, and what the agent is not allowed to do
without being asked.

**Audience: developers driving their own device.** Defaults favour density and direct
access over guidance: precise strings, real command names, raw logs one tap away, no
explainer copy, no repeated confirmation of things the user obviously intends (building
and installing their own app is the point of the product, not a risk to be managed).
The gates that remain exist for actions a developer cannot undo from the terminal
afterwards.

## 1. Control has exactly one owner

Three states, mutually exclusive, always shown in the overlay's top line:

- **You** — voice/typing drives the coder. The agent may be running but is not acting.
- **Agent** — the agent is driving the phone (gestures) or the workspace (files/builds).
- **Paused** — the agent's turn was aborted and held; the queue and direction survive.

Handoff rules:

- Touching the screen in a way the agent did not inject moves control to **You** and
  pauses the agent (one line in the overlay: "you have control — agent paused").
  Resuming is explicit.
- Any control change is a ledger entry, never silent.
- There is no fourth "both" state. Steering is how the user interrupts without
  taking control: it is a message to the agent, not actions on the phone.

## 2. Where the work happens, and what that costs the user

| Path | Runs on | Visible how | Needs |
|---|---|---|---|
| Agent turn | phone, Termux, `pi --mode rpc` in tmux | event feed + `tmux attach` | model key |
| Local build | Mac (`scripts/coder-local-build.sh`) | streamed gradle lines | Mac reachable |
| Cloud build | GitHub Actions | job link + step log | GitHub token |
| Install | phone, Shizuku `pm install` | one-line result + versionCode | Shizuku running |
| Screen control | phone, accessibility service | overlay cursor + action line | service enabled |

Public and private repos are treated identically: attach, build, sign and install all
work the same. The signing key lives only on the phone and is never sent to CI for any
repo, so there is no "private-only" distinction to enforce — that constraint was only
ever about shipping the signing token into a CI secret, which this design does not do.

Each path states its own prerequisite in the UI *before* it is used, not as an error
afterwards. A missing prerequisite degrades to the next path where one exists
(local build instead of CI; PackageInstaller instead of Shizuku), and says so.

## 3. Four layers of visibility, each one click deeper

- **L0 — one line, tool-shaped.** Always in the overlay: the tool call in progress with
  its arguments, not a paraphrase — `tap 540,900 · Search`, `bash: ./gradlew
  assembleDebug task 2/6`, `pm install -r dev.vibed.notesdemo 990013`. Derived from the
  event stream, never a spinner or a guess.
- **L1 — the feed.** Expandable list of tool calls with arguments and outcomes,
  newest first, failures in red with the exact message. This is the default detail
  level for the coder screen.
- **L2 — the transcript.** Raw JSONL and the live tmux session (`tmux attach -t
  vpc-<slug>`). Anyone who wants to audit can; nothing is summarised away.
- **L3 — the artifacts.** The diff, the APK with its versionCode and signer, the
  commit SHA, the CI run URL. Claims in L0/L1 must be checkable here.

Rule: a claim that cannot be shown at L3 does not go in L0. "Build succeeded" is
shown with the APK's versionCode and signer; "installed" with firstInstallTime
unchanged; "pushed" with the commit SHA.

## 4. Trust primitives

**Consent, once per capability, stated precisely.** Not a tutorial: a capability line —
`screen control (AccessibilityService, canPerformGestures, canRetrieveWindowContent)`,
`screen capture (takeScreenshot)`, `install packages (Shizuku, uid 2000)`,
`GitHub (repo scope)`, `provider spend (deepseek, deepseek-flash)`. Granted once,
never re-prompted, revocable in Settings, and the effective set is always visible in
one header row. The agent reports a missing capability as a state, it does not retry
through a dialog.

**Confirm before consequence.** The agent may not take irreversible or
outward-facing actions on its own: deleting files outside the project, uninstalling an
app, pushing to a repo's default branch, sending a message/mail, spending money,
tapping a control whose label suggests purchase/delete/send. It calls
`vpc confirm "<what and why>"`, which raises an approve/deny on the overlay with the
consequence spelled out. Timeouts deny.

**The activity ledger.** One screen, chronological, human-readable: every screenshot
taken and where it went, every gesture injected, every install, every network call to
a model provider with token counts, every file written outside the workspace. Each
row expands to the raw event. This is the answer to "what did it do to my phone".

**Preview before send.** Before a prompt with images leaves the phone, the user can
see exactly what is being sent (thumbnails, the text) and can cut any image. A
per-provider switch can forbid images entirely; the agent then works from the
accessibility tree instead of pixels.

**Reversibility.** The workspace is a git repo and every agent turn starts from a
commit, so "revert to before this turn" is always available and cheap. APKs are kept by
versionCode; the last known-good one is marked. The only genuinely irreversible things
are the confirmed-consequence actions above, which is why they are gated.

**Cost surface.** Tokens in/out and elapsed time per turn, build minutes per run,
shown in the feed, never hidden in a settings page. No hard budget by default — a
warning line appears at 20 min or 2M tokens, and a hard stop exists only if
`budget = "…"` is set in `coder.toml`.

**Density over decoration.** Mono for ids, paths, versions, tool args and errors;
12sp minimum for log lines; rows carry the values, not prose. Anything shown can be
selected and explicitly copied (never written to the clipboard implicitly).

**Uncertainty is stated.** When the agent cannot read the screen (FLAG_SECURE, blocked
gesture, unknown app) it says "I can't see this screen" and asks, rather than guessing
coordinates. When a tool fails, the exact error is surfaced, not paraphrased.

## 5. Autonomy dial (per project)

- **Suggest** — plans and diffs only; nothing runs, nothing installs.
- **Gated** — free to edit, build and install its own app; asks before pushing to a
  default branch, uninstalling, spending past the cap, touching another app's data, or
  sending a message.
- **Autonomous** (default) — free within the workspace, its own app id and its own repo
  branches. The confirmed-consequence list in §4 still applies; nothing else nags.

The dial lives in `coder.toml` at the workspace root next to `direction.md`, so it can
be read and changed without the UI (`autonomy = "gated"`). Settings in the app are a
view over that file, not a separate store.

## 6. Cases and what the user sees

| Situation | User sees | Agent does |
|---|---|---|
| Phone locked / screen off | "phone locked — wake it to continue" | stops, does not fake progress |
| Session died mid-turn | "agent stopped: session gone" + Restart | restart with the direction, keep the brief |
| Build failed | exact gradle error, "send to agent" button | one retry per error class, then asks |
| Install failed | verbatim reason + remediation | signature mismatch → offer uninstall; downgrade → bump versionCode |
| PackageInstaller stalls | "installer never applied — using Shizuku" | falls through to `pm install` |
| 401 / 429 / timeout | distinct messages, retry-after shown | backoff, never a silent loop |
| FLAG_SECURE or blocked tap | "can't see/act here" | asks, or stops |
| Two projects live | both listed, one highlighted as focused | one session per project, RAM warning |
| Long run | progress heartbeat + elapsed | auto-pause at budget |
| User touches the screen | "you have control" | pauses |

## 7. What this app will not do

- No silent installs, no silent repo pushes, no clipboard writes.
- No telemetry leaving the phone beyond the model provider the user chose.
- No hidden retries on irreversible actions.
- No "trust me" status messages: if it cannot be evidenced, it is not shown as done.
