# VoicePad Coder

VoicePad's voice notes, with the translator taken out and a coder put in: speak
an app into existence, let an agent on the phone write it, then have GitHub
Actions (or this Mac) build it and install it here.

## What it is

- **Record → transcribe → note**, on-device (Parakeet / SenseVoice / Whisper via
  sherpa-onnx, Silero VAD), with pinyin above Mandarin and the CC-CEDICT word
  breakdown. No machine translation anywhere: no ML Kit packs, no ML Kit
  language ID, no conversation mode.
- **VoicePad Coder** (code icon, top bar): each project is a directory holding a
  complete, buildable Jetpack Compose app. "Vibe" runs a coding agent **inside
  Termux on this phone** against that directory; "Build" pushes it to a private
  GitHub repo and runs a workflow, or exports it for a local build.
- **The prompt deck** (Repo → a repo → *Prompt against this repo*): the mic
  starts as the sheet opens and the repo is read, staged and (for pi) has its
  session started **in the background while you talk**. Every finished sentence
  becomes its own take with `send`, `cue` and `interrupt`, so a second thought
  does not have to wait for the first. The chips pick who takes it — **hermes,
  pi, claude** — and each take remembers the agent it was spoken for.
  `send` runs it now (steering the turn for pi), `cue` waits for the current
  turn, `interrupt` stops what is running and makes this the task. Agents that
  are one process per prompt (claude, hermes) queue rather than steer,
  and the line under the chips says which one you are getting.

## What runs where

| Piece | Where |
| --- | --- |
| Agent (pi / claude-code) | Termux on the phone (`~/voicepad-coder/<slug>`) |
| Shared folder | `/sdcard/Documents/VoicePadCoder` (staging, logs, exports, apk) |
| Build | GitHub Actions in your private repo, or `scripts/coder-local-build.sh` |
| Install | `PackageInstaller`, same signing key as before |

The agent never runs on `/sdcard` (no exec bit there): the app stages the
project, Termux copies it into its home, works, and drops a tarball and the log
back into the shared folder.

## One-time setup

1. **Folder**: Coder → gear → Choose folder → `Documents/VoicePadCoder`
   (create it first in Files).
2. **Termux** (from F-Droid, not Play):
   ```sh
   pkg install nodejs git
   npm i -g @earendil-works/pi-coding-agent
   ```
   and let other apps drive it (the app's terminal icon copies this line):
   ```sh
   echo 'allow-external-apps=true' >> ~/.termux/termux.properties; termux-reload-settings
   ```
3. **Agent**: Coder → gear → agent + provider (DeepSeek, OpenAI, OpenRouter,
   Anthropic, or an OpenAI-compatible local endpoint) + model + API key. pi is
   the default and the only one that can be steered mid-turn; claude-code and
   hermes also work from the deck if they are installed in Termux
   (`npm i -g @anthropic-ai/claude-code`, `pip install hermes-agent`) and read
   the same provider key exported for the run. codex and a custom command still
   run if already saved, but they are not offered in the UI right now.
4. **GitHub**: a token with `repo` and `workflow`. Only **private** repos are
   accepted — a public one would publish the workspace.
5. **Signing** (so builds replace each other): nothing to set up. Before each
   GitHub build the app sets the repo secrets `VPC_KEYSTORE_B64` and
   `VPC_KEYSTORE_PASSWORD` (its one shared key, sealed for the repo); the
   Build app workflow signs the APK with it and publishes a release, and the
   phone installs that APK as built. The token also needs Secrets read/write
   (fine-grained) or `repo` (classic). Mac builds sign with the same key via
   `CODER_KEYSTORE` (see `scripts/coder-local-build.sh`).

## The loop

1. **New app** → describe it (or "use my last transcript").
2. **Vibe** → pi writes `app/src/main/java/<appId>/MainActivity.kt`; the log
   streams into the app (and can go to the G1 glasses).
3. **Build → on GitHub Actions** → creates the private repo if needed, one
   commit, dispatches `coder-build.yml`, downloads the APK, offers Install.
   **Build → on this Mac** → exports the project and copies
   `~/projects/voicepad-coder/scripts/coder-local-build.sh <slug>`, which pulls
   it over adb, builds with the same keystore, and installs.
4. **Work in a repo** (⋮) → `owner/name` of a private repo replaces the project
   with that repo's code; builds then run there.
5. **Prompt against a repo** (Repo tab → a repo) → the deck opens recording. Say
   what should change; each sentence lands as a take with `send` / `cue` /
   `interrupt`. Sending the first one only waits for the prompt itself: the
   clone, the direction seed and pi's session were already warmed while you
   talked.

## Build this app

```sh
cd android
export JAVA_HOME=/opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk/Contents/Home
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

`applicationId` is `com.voicepad.coder`, so it installs alongside VoicePad.
