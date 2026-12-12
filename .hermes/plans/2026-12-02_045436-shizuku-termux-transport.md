# Reaching Termux on a ROM that blocks cross-app service starts

> **Status:** Task 0 was run on the OPPO and **the Shizuku sender is dead** — read the
> Task 0 result before implementing anything. The live plan is Tasks 1-5 (daemon queue).

**Goal:** get prompts, steers, follow-ups, session probes and the doctor to reach Termux on
the OPPO (ColorOS, Android 17), where `OplusAppStartupManager` refuses to let
`com.voicepad.coder` start `com.termux/.app.RunCommandService`.

**Architecture (revised):** the app stops trying to start Termux. A small script runs
*inside* Termux — in a tmux session the user starts once — polls the shared folder for jobs,
executes each in Termux and writes stdout/exit back. The app keeps its current script
strings; only the transport changes. Shizuku stays what it already is: `pm install` as
uid 2000.

**Tech stack:** Kotlin, the app's existing shared workspace (`WorkspacePaths.JOBS`), bash in
Termux, tmux, pi RPC, Shizuku (installs only).

---

## Task 0 result (done 2026-12-02, failed for an unexpected reason)

```sh
adb shell am start-service -n com.termux/com.termux.app.RunCommandService … --ez com.termux.RUN_COMMAND_BACKGROUND true …
```

```
Starting service: Intent { cmp=com.termux/.app.RunCommandService (has extras) }
Error: Requires permission com.termux.permission.RUN_COMMAND
```

- `com.termux.permission.RUN_COMMAND` is `prot=dangerous` on Termux's manifest, shell (uid
  2000) does not hold it, and a permission cannot be granted to a uid that is not a package
  (`pm grant` targets packages).
- `shizuku_server` runs as `shell` (`ps -A -o USER,NAME`), so `IShizukuService.newProcess`
  is uid 2000 as well: same wall. No root on this device.
- The OEM hook never got a chance to answer, so the question "does ColorOS block shell too?"
  is still open — but it no longer matters, because shell cannot get past Termux's own
  permission check.

Two facts that survive and are worth keeping:
- The app *does* hold `RUN_COMMAND` (doctor says granted). The only thing stopping today's
  design is the OEM hook, so if the user ever enables ColorOS auto-start for **Termux**, the
  existing Intent path starts working again with no code change.
- uid 2000 can read `/sdcard`, which is what the daemon plan uses. Nothing in the daemon
  path needs a permission the app or shell lacks, because Termux runs the work itself.

## Revised approach: Termux-side daemon, app writes jobs

```
app                       shared folder                     Termux
──────────────────────────────────────────────────────────────────────────
CoderController  ──►   jobs/in/<id>.json   ──►   vpc-daemon.sh (tmux "vpc-daemon")
 (same scripts)                                 bash -lc <script>, writes back
                 ◄──   jobs/out/<id>.out   ◄───
                       jobs/out/<id>.err
                       jobs/out/<id>.exit
                       jobs/daemon.heartbeat  (touched every 2 s)
```

- `TermuxBridge.run` / `runWithResult` keep producing the same `bash -lc '…'` payload; they
  just hand it to the queue instead of an Intent when the Intent path is blocked.
- Liveness is a file: no heartbeat for 10 s ⇒ the app reports "bridge not running — open
  Termux and run `vpc-daemon`" and shows the command to paste. That is a state the doctor
  and the strip can show honestly instead of "Sending to pi…" forever.

### Task 1: the daemon script

**Files:** create `android/app/src/main/assets/vpc-daemon.sh`; on first run the app writes it
to `<workspace>/bin/vpc-daemon.sh` and logs the path.

```sh
#!/data/data/com.termux/files/usr/bin/bash
# Run jobs queued by VoicePad Coder. Start once: tmux new -d -s vpc-daemon vpc-daemon.sh
# Payload is base64 so quoting and newlines survive the trip.
ROOT=/sdcard/Documents/VoicePadCoder/jobs
mkdir -p "$ROOT/in" "$ROOT/out"
while :; do
  date +%s > "$ROOT/daemon.heartbeat"
  for f in "$ROOT"/in/*.json; do
    [ -e "$f" ] || continue
    id=${f##*/}; id=${id%.json}
    script=$(sed -n 's/.*"script_b64": *"\([^"]*\)".*/\1/p' "$f" | base64 -d)
    if [ -z "$script" ]; then
      echo "empty job" > "$ROOT/out/$id.err"; echo 2 > "$ROOT/out/$id.exit"
    else
      bash -lc "$script" > "$ROOT/out/$id.out" 2> "$ROOT/out/$id.err"
      echo $? > "$ROOT/out/$id.exit"
    fi
    rm -f "$f"
  done
  sleep 1
done
```

**Verify by hand before any app code:** in Termux run the script, then from adb
`echo '{"script_b64":"ZWNobyBoaQo="}' > /sdcard/Documents/VoicePadCoder/jobs/in/t1.json`
and check `jobs/out/t1.out` = `hi`, `t1.exit` = `0`.

### Task 2: the app writes jobs and reads results

**Files:** create `android/app/src/main/java/com/voicepad/app/coder/JobQueue.kt`; modify
`TermuxBridge.kt`.

- `JobQueue.enqueue(script): String` → `<workspace>/jobs/in/<uuid>.json` containing
  `{"script_b64":"…","tag":"…","ts":1234}` (base64 of the script, no JSON escaping bugs).
- `JobQueue.await(id, timeoutMs)` → polls `out/<id>.{out,err,exit}` on `Dispatchers.IO`
  (200 ms, 30 s cap) and returns a `Result(stdout, stderr, exit)`; `null` on timeout.
- `JobQueue.bridgeAlive()` → heartbeat younger than 10 s.
- `TermuxBridge.run(script)`: enqueue, log `job <id> tagged <tag> → daemon`.
- `TermuxBridge.runWithResult(script, onResult)`: enqueue + await, then `onResult`.
  If the bridge is dead, return `Unavailable("bridge not running")` — never a silent queue.

**Tests:** `JobQueueTest` — envelope round-trip with newlines/quotes/unicode, heartbeat
staleness boundary, `exit` missing while `out` exists ⇒ keep waiting, timeout path.

### Task 3: transport switch, not a rewrite

**Files:** modify `TermuxBridge.kt`, `CoderController.kt`.

```kotlin
enum class Transport { AUTO, INTENT, QUEUE }
fun choose(forced: Transport, intentBlocked: Boolean, daemonAlive: Boolean): Transport
```

- `AUTO` → `INTENT` if the intent probe ever answered, else `QUEUE` if the daemon is alive,
  else `NONE` (the honest OPPO state today).
- Persist the user's choice under a `transport` pref, like `DECK_AGENT`.
- Keep `TermuxResultReceiver` and the Intent branch: AOSP devices (Retroid) use it, and it
  costs nothing.

### Task 4: say it on screen and offer the fix

**Files:** modify `ui/CoderScreen.kt` (settings row + doctor), `HudOverlay.kt` (strip line).

- Doctor: `transport=queue`, `daemon=alive 1s ago`, `intent=blocked by OEM (prevent start
  com.termux)`, or when neither works: `open Termux and run vpc-daemon` + `copy`.
- Strip: `bridge off · open Termux → vpc-daemon` instead of a stuck "Sending to pi…", with a
  `copy` action for the one-liner.

### Task 5: prove the pipeline on the OPPO

1. Start the daemon; doctor → `transport=queue`, `daemon=alive`.
2. Vibe a project → `out/<id>.out` holds pi's answer, `events.jsonl` grows, the strip shows
   the tool call, voice `status` answers with steps/edits.
3. `halt` → held; `close` → `tmux ls` no longer lists `vpc-<slug>`.
4. Kill the app, relaunch → `scriptSessionList` (now a job) returns the live set and the
   strip comes back.
5. Kill the daemon → doctor says `daemon=dead`, strip says `bridge off`, and no call hangs
   (heartbeat check + 30 s cap).

## Files likely to change

- `android/app/src/main/assets/vpc-daemon.sh` (new)
- `android/app/src/main/java/com/voicepad/app/coder/JobQueue.kt` (new)
- `android/app/src/main/java/com/voicepad/app/coder/TermuxBridge.kt`
- `android/app/src/main/java/com/voicepad/app/coder/CoderController.kt`
- `android/app/src/main/java/com/voicepad/app/ui/CoderScreen.kt`, `HudOverlay.kt`
- `android/app/src/test/java/com/voicepad/app/coder/JobQueueTest.kt` (new)
- `RUNBOOK.md`, `README.md`, skill `android-termux-bridge`

## Risks / tradeoffs

- **One manual step per Termux restart.** The daemon has to be started once (tmux keeps it
  alive after that). This is the price of the OEM block, and it is visible in the app.
- **Latency** ~1 s per job (poll interval); a steer that must land mid-turn may want 250 ms.
  Lower the sleep, or use `inotifywait` if present.
- **base64 over a shared folder** is dumb on purpose: no jq/python dependency, no quoting
  bugs. Keep the envelope single-line.
- **Two transports.** Both need the same logging, and the doctor must always name which one
  is carrying traffic.
- **Wedged daemon.** A job file stays for inspection; the heartbeat plus the 30 s cap turn
  it into a visible state rather than a hang.
- **If even the daemon is unacceptable** (e.g. the user force-stops Termux): bundle arm64
  node + `pi` and run it under the app's own uid. Bigger, but removes Termux and the OEM
  question entirely.
