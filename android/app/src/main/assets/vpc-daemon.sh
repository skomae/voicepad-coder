#!/data/data/com.termux/files/usr/bin/bash
# VoicePad Coder job runner.
#
# Start it once in Termux (it survives in tmux after that):
#   tmux new -d -s vpc-daemon bash /sdcard/Documents/VoicePadCoder/bin/vpc-daemon.sh
#
# Why this exists: on ROMs that refuse to let other apps start Termux's
# RUN_COMMAND service (ColorOS: "OplusAppStartupManager: prevent start
# com.termux"), the app cannot hand commands over. It only writes an envelope
# into jobs/in/; this loop is Termux itself, so it needs no permission and no
# cross-app start. The heartbeat file tells the app it is alive.
#
# Envelope (one line, written by JobQueue, atomically renamed into place):
#   {"script_b64": "<base64 of the bash script>", "tag": "prompt", "ts": 1700000000000}
# Answer, three files per job id:
#   jobs/out/<id>.out   stdout
#   jobs/out/<id>.err   stderr
#   jobs/out/<id>.exit  exit code (written last, so its presence means "done")

ROOT=/sdcard/Documents/VoicePadCoder/jobs
IN="$ROOT/in"
OUT="$ROOT/out"
LOGS=/sdcard/Documents/VoicePadCoder/logs

mkdir -p "$IN" "$OUT" "$LOGS"
exec >>"$LOGS/daemon.log" 2>&1
echo "$(date '+%F %T') daemon start pid $$"
trap 'echo "$(date "+%F %T") daemon stop"; exit 0' TERM INT

while :; do
  date +%s > "$ROOT/daemon.heartbeat" 2>/dev/null

  for f in "$IN"/*.json; do
    [ -e "$f" ] || continue
    id=${f##*/}
    id=${id%.json}
    b64=$(sed -n 's/.*"script_b64": *"\([^"]*\)".*/\1/p' "$f")
    tag=$(sed -n 's/.*"tag": *"\([^"]*\)".*/\1/p' "$f")
    [ -n "$tag" ] || tag=job

    if [ -z "$b64" ]; then
      echo "no script in envelope" > "$OUT/$id.err"
      echo 2 > "$OUT/$id.exit"
      echo "$(date '+%F %T') $id $tag exit=2 (empty envelope)"
    else
      script=$(printf '%s' "$b64" | base64 -d)
      # bash -lc: the same login shell RUN_COMMAND used, so PATH finds node/pi/tmux.
      bash -lc "$script" > "$OUT/$id.out" 2> "$OUT/$id.err"
      rc=$?
      echo "$rc" > "$OUT/$id.exit"
      echo "$(date '+%F %T') $id $tag exit=$rc"
    fi

    # The app reads these through Android's document provider, which reads the
    # backing store: without sync the answer can stay in the FUSE buffer.
    sync
    rm -f "$f"
  done

  sleep 1
done
