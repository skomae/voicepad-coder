# VoicePad Coder — overnight build runbook

Fork of VoicePad: `applicationId com.voicepad.coder`. The agent (pi) runs on-device
inside Termux in a tmux session, drives the phone over a loopback API, and can build
locally (Mac) or on GitHub Actions. The phone does not sign: its key is handed to each
project repo as Actions secrets, the Build app workflow signs and releases the APK, and
the phone installs it as built, so builds update in place.

## What landed (commits, oldest → newest)

- `6282083` — steerable pi RPC session in tmux; Shizuku screenshots + `pm install`;
  voice intents; three-mode UI (Idea/Repo/Observe); deepseek-flash default.
- `53ec366` — prompt library from pinned notes (tags, drag order); per-project
  `direction.md` fed to pi via `--append-system-prompt`; vibe without a GitHub token;
  autocopy off by default and transcript-view-only.
- `0894a3f` — startup on the coder screen; GitHub allow-list; Repo tab = repo detail
  (commits, changed files, CI runs, APK artifact download + install, prompt-against-
  repo); public repos supported; WindowSizeClass-driven layout.
- `3c5330b` — onboarding (capabilities screen), `?` explain mode, engine/doctor peek,
  Termux self-diagnosis ladder with copyable fixes; runtime RUN_COMMAND permission.
- `7951255` — reliable app↔Termux workspace I/O: atomic write + `sync` + nonce poll.
- `bae76eb` — phone control: AccessibilityService + loopback API (127.0.0.1:8790) +
  `vpc` wrapper in Termux.
- `82507e6` — system HUD overlay (L0 line, Pause/Steer/Halt, deploy banner, action
  ripples) + draw-to-crop scribbles with UI-tree hit-testing.

Specs: `docs/product-trust.md` (control ownership, L0–L3 visibility, consent,
ledger, autonomy), `docs/coder-ux.md` (onboarding, insight, help, form factors).

## Verified on the Retroid (`af4b22ee`)

- App launches on the coder screen; no crash; unit tests green across every pass.
- Termux is installed/bootstrapped: node v24.22.3, tmux 3.8, git 2.56.1, pi 1.6.1.
- pi RPC in tmux: `get_state` answered; `steer` queued; `clear_queue`+`abort`
  acknowledged; a real prompt ran the full lifecycle and stopped at the provider 401
  (no key was set at that time — a live model turn has not been run yet).
- Shizuku install works: `cp` to `/data/local/tmp` + `pm install -r -t` → in-place
  upgrade (`firstInstallTime` unchanged). Signing on-phone proven with apksig.
- Public-repo flow works against `skomae/Lfc` (seeded with the generated scaffold;
  CI run 45979152071 green; artifact installed at versionCode 29929565).
- Loopback control API verified from `curl` and from Termux via `vpc ping`/`vpc ui`.
- HUD strip + scribble draw mode + deploy banner verified (screenshots in
  `~/.hermes/cache/scratch/hud_*.png`).

## Still open (needs a live agent run or a decision)

1. **L0 line + Pause/Steer/Halt live**: wired but only the deploy-ready and draw
   states were exercised; the tool-call line needs a running session (set an API key
   and vibe a project to see it).
2. **Action ripple**: `HudGestureFeed` is wired but needs agent-driven `vpc` calls to
   trigger. Confirm after the first real `vpc tap`/`swipe`.
3. **Signing key rotated**: `CoderKeystore` regenerated because app data was `pm clear`ed
   during testing, so the OLD `dev.vibed.notesdemob` can't update in place
   (`INSTALL_FAILED_UPDATE_INCOMPATIBLE`). Fresh projects (`dev.vibed.lfc`) are fine.
   For a stable device: don't clear app data, or uninstall the stale test app.
4. **Overlay occludes the coder's own top bar** when the coder is foreground — drag the
   strip by its handle, or park the banner (Later). Polish item.
5. **Settings hides non-system overlays** (`mForceHideNonSystemOverlayWindow`), so the
   strip can't draw over Android Settings — expected, not a bug.
6. **Unplugged end-to-end** (speak → agent taps the target app via `vpc` → build →
   deploy → relaunch) has not been exercised in one continuous run yet; every piece
   is verified individually.

## How to run it

On the phone:
- Termux once: `pkg update && pkg install -y git nodejs libc++ tmux && npm i -g @earendil-works/pi-coding-agent`
- `mkdir -p ~/.termux && echo 'allow-external-apps=true' >> ~/.termux/termux.properties && termux-reload-settings`
- Enable VoicePad Coder in Accessibility (Settings → Accessibility); allow
  "Display over other apps"; grant Termux `com.termux.permission.RUN_COMMAND` (the
  doctor does this).
- In VoicePad Coder: add provider key (deepseek-flash), add GitHub token, pick the
  workspace, then Idea → "Create & vibe" or Repo → pick a repo → "Prompt against this
  repo". The deck opens **recording** and warms the repo in the background (read →
  stage → import → pi session). Say what to do: each finished sentence becomes a take
  with `send` / `cue` / `interrupt`, and the chips above pick hermes, pi or
  claude. The typed field still takes a pasted prompt, as a take.

Watch it: `tmux attach -t vpc-<slug>` (the app shows the exact line).

## Checking on the agent

- The HUD strip is the session's surface: it is up while a turn runs, while a
  session is held, and whenever a tmux session exists at all. Idle reads as
  `idle · <last step>` with `ask sends a follow-up · close ends the session`.
- The middle line is the check-in, not the transcript: project · agent/model ·
  elapsed · `24 steps · 3 edits · 5 commands` · queued · build ready.
- `ask` opens the mic for one utterance and `send` hands it over: a running turn
  gets it as a steer, a held or idle session gets it as a follow-up in the same
  context, and with no session at all it becomes a new prompt for that project.
  Everything lands in the log as an `ask` line.
- Voice check-ins: "status", "what's it doing", "any progress", "is it still
  working" answer in one line (`status` line in the log) and start nothing.
- Sessions outlive the app: on launch/refresh the app asks Termux
  (`tmux has-session -t vpc-<slug>`) which projects are still live, so the strip
  comes back after a restart. That probe goes through Termux's RUN_COMMAND
  result channel; if ColorOS blocks it you'll see
  `OplusAppStartupManager: prevent start com.termux` in logcat — allow Termux to
  auto-start, or use the Retroid.

## How commands reach Termux

Two carriers, chosen by evidence rather than by hope:

- **intent** — Termux's `RUN_COMMAND` service. Nothing to set up. Some ROMs refuse
  the start silently (ColorOS logs `OplusAppStartupManager: prevent start com.termux
  … by com.voicepad.coder`), and `startService` still returns success, so the app
  proves it: on launch it asks Termux to write a nonce into `logs/intent-probe.txt`
  and waits 3 s. No nonce, no carrier.
- **queue** — `bin/vpc-daemon.sh`, run *inside* Termux (whose uid is allowed to do
  everything the app isn't). It polls `jobs/in` for envelopes and writes
  `jobs/out/<id>.{out,err,exit}`; `jobs/daemon.heartbeat` is touched every second.
  Start it once:

  ```
  tmux new -d -s vpc-daemon bash /sdcard/Documents/VoicePadCoder/bin/vpc-daemon.sh
  ```

  It runs command-per-command in a login shell, so `pi`, `tmux` and `git` are the
  same ones the user has. `logs/daemon.log` holds one line per job (id, tag, exit).

The settings row `transport · auto | intent | queue` pins one. `auto` uses the
daemon when its heartbeat is fresh and falls back to the intent otherwise. The
doctor has a `transport` rung that names the carrier, and when neither works it
shows the daemon line with a `copy` button. With nothing carrying commands the
status strip says so instead of "Sending to pi…".

## Reading the log

The app writes its own log — agent stream, prompts, failures, crashes, one line
each — to its external files dir, so it can be read off the phone without a
debugger (this works on a release install too):

```
adb shell ls -l /sdcard/Android/data/com.voicepad.coder/files/logs
adb shell cat  /sdcard/Android/data/com.voicepad.coder/files/logs/voicepad.log
adb pull       /sdcard/Android/data/com.voicepad.coder/files/logs
```

`voicepad.log` rotates to `voicepad.1.log` at 1.5 MB (one old file kept), so an
install that runs for months can't fill storage. `last-crash.txt` sits in the
same folder: the last unexpected close (Java trace, ANR, native tombstone), and
it is also appended to the log at the next launch. Live lines are mirrored to
logcat with a `VoicePad.<tag>` prefix, e.g. `adb logcat -s VoicePad.agent`.

The same controls are in the app: coder → gear → **diagnostics · logs** — size,
view, copy, delete, and a switch that stops writing (the files stay until
deleted).

Drive the phone from the agent: `vpc tap X Y | swipe X1 Y1 X2 Y2 | text ... | key
back|home|recents|power|enter | launch PKG | ui | shot | state | ping`.

## Credentials note

The signing key is made on the phone and sent to each project repo as the sealed
Actions secrets `VPC_KEYSTORE_B64` / `VPC_KEYSTORE_PASSWORD` before every CI build. API keys / GitHub token live
in the app's coder prefs. The GitHub PAT used tonight is fine-grained and scoped to
selected repos (`skomae/Lfc` is public + admin for testing); rotate it and/or widen
it to All repositories + Administration/Actions/Contents write before relying on
repo creation.
