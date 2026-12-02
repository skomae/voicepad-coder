# Coder UX / onboarding spec

Audience: developers using their own device. Defaults favour density, precise strings
and direct access over guidance. This is the implementation brief for the
onboarding/insight pass; the trust rules live in `product-trust.md` and win on conflict.

## First run (one screen, not a wizard)

A single capabilities screen, no carousel and no illustrations:

- Capability lines, one per row, each stated precisely and toggled independently:
  `screen control (AccessibilityService, canPerformGestures, canRetrieveWindowContent)`,
  `screen capture (takeScreenshot)`, `install packages (Shizuku, uid 2000)`,
  `GitHub (repo scope)`, `provider spend (deepseek, deepseek-flash)`.
- Defaults: GitHub off until a token is pasted; provider off until a key is pasted;
  capture and control off until the user enables them (never auto-requested at launch).
- Provider row: paste key, pick model (deepseek-flash default), a "test" button that
  calls the model and reports `ok` or the verbatim error (401/429/etc).
- Workspace row: default `/sdcard/Documents/VoicePadCoder`, or pick via SAF.
- A "skip" that leaves defaults; every row is reachable later in Settings.

## Status and under-the-hood insight

- The status strip is the single source of truth: phase, the current tool call with its
  arguments, elapsed, tokens. Derived from the event stream, never a spinner.
- Tap the strip -> the feed (L1); a feed row -> the raw event (L2); build/install rows
  -> the artifact (L3: APK versionCode + signer, commit SHA, CI run URL).
- A persistent "engine" line: provider+model, session id (`vpc-<slug>`), and which build
  path is active (local Mac vs GitHub Actions). `doctor` output (node / pi / tmux /
  git versions) behind one tap.
- `tmux attach -t vpc-<slug>` is a first-class button; it toasts the command (no
  clipboard writes).

## Empty states (technical, one line each)

- No project: "Create an idea, attach a repo, or observe the current app" + three terse
  buttons.
- No token: "GitHub token missing" + the scopes it needs (repo + workflow read/write,
  or the fine-grained equivalents).
- No Termux: "Termux not installed (needed for the on-device agent)".
- No Shizuku: "Shizuku not running — screenshots and installs unavailable" + how to
  start it.
- No structurer model: "drop a GGUF in files/llm, or words are sent as-is".

## Help

A `?` button in the coder top bar toggles explain mode: the UI dims slightly, and
tapping any element (a mode pill, the status strip, a steering row, the deploy banner,
a project card action, a settings row) opens a card over it explaining what it does,
its effect, and its current state in one or two precise sentences. A "done" exits
explain mode. The same copy is also reachable as a flat index from the `?` long-press
or the settings sheet, so it can be browsed without entering explain mode.

Explanations state what the thing does, not how great it is: "Idea mode: turn a spoken
description into a project the agent builds. 'Create & vibe' starts a session." Each
explanation also names the underlying mechanism where that helps a technical user
("runs in tmux session vpc-<slug>; attach to watch").

## Form factors (foldable + split-screen)

Three shapes must work, none of them by accident:

- **Narrow portrait** (folded cover screen, ~380–420dp wide): single column, sections
  stacked, modes as a segmented control that stays tappable, project cards full-width.
- **Wide landscape** (Retroid, 1920×1080): the current two-pane layout (composer left,
  projects/detail right).
- **Large portrait** (unfolded inner screen, 800dp+ wide): two-pane again, but portrait
  proportions.

Rules:

- Drive layout from `WindowSizeClass` (Compact / Medium / Expanded), not from pixel or
  orientation checks. Compact → single column; Medium/Expanded → two-pane.
- No hardcoded sizes: `fillMaxWidth`, `weight`, `max(dp)`; never assume the screen is
  landscape.
- State must survive fold/unfold and enter/exit split view (the controller state is the
  source of truth; a configuration change only re-lays-out, never reloads).
- Respect `WindowInsets` everywhere (status/nav bars, display cutout) and don't paint
  over another app in split or floating windows.
- The HUD overlay anchors to the current safe area and repositions on rotation; its
  strip is full-width of *our* window's usable area, not the physical screen.

## Prompt against a repo: the deck

Opening it is the action — there is no "start" beyond the tap:

- The tap binds the repo to a project, opens the sheet and starts the mic in the
  same frame. The warm-up runs underneath it: `reading owner/name…`,
  `staging N files…`, `copying into Termux…`, `starting pi…`, then
  `ready · vpc-<slug>`, or the verbatim failure. No spinner, no modal.
- Each finished utterance becomes a take, newest first, while the mic keeps
  running. Talking on does not require sending the previous one; nothing is
  delivered until a button is pressed.
- A take carries the agent it was spoken for and three verbs: `send`, `cue`,
  `interrupt`. What they do is decided by one function (`PromptDeck.route`) from
  (action, live session, target agent), and the same decision draws the hint
  line, so the copy cannot drift from the behaviour:
  - pi (RPC session): send = steer the running turn, cue = after this turn,
    interrupt = abort the turn and run this.
  - claude / hermes (one process per prompt): send and cue queue until the run
    ends; interrupt kills the run and starts this instead.
  - codex and a custom command are supported but not offered in the chips.
  - Nothing running: all three just run it.
- Switching chips re-targets every take nobody has acted on yet; a take already
  sent keeps the agent it went to.
- The typed field is the fallback and becomes a take like a spoken one.

## Copy rules

- Every status is a sentence about the system, not the user. Errors are verbatim, never
  paraphrased, and each failure is followed by a "next: …" line stating what will happen
  now (retry, fall back, ask).
- Ids, paths, versions, tool args and errors in mono. Numbers are real (tokens, seconds,
  versionCode, firstInstallTime) or absent.
