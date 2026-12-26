#!/usr/bin/env bash
# Starts the recorded Dawn backend and writes verity-replay.json: verity.json's games, signed in to it. Run from the
# repository root, after .github/scripts/verity_profile.sh, so verity.json has the loader's paths and, in CI, every
# version Dawn ships. It needs Java 25, minecraft-dawn-data's snapshot in replay/ (recording.py fetch) and
# $PROMETHEUS_CI, the folder of prometheusreengineering/.github's CI scripts.
#
# dawn-replay listens on 127.0.0.1:443 in the background. Dawn Loader asks api.dawn.gg for its version's manifest before
# it loads Dawn, and the recording only has the one it was recorded on, so it answers the others from the ones
# dawn_targets.py plan downloaded.
# The profile gets replay-agent, first so it redirects api.dawn.gg before anything looks it up, the replay's CA, the
# Dawn user it signs in as (which makes verity/VerityChecks run the signed-in checks), and its test token
# (DAWN_ACCESS_TOKEN). Don't commit it.
#
# recording.py finish stops it, with replay/unanswered.txt (what the recording had no answer for) and
# replay/changes.txt (changes to the account, which the patch must never send).
set -euo pipefail
profile=verity-replay.json

# Dawn's websocket only connects to port 443.
if [ "$(uname -s)" = Linux ] && [ "$(id -u)" != 0 ] && [ "$(sysctl -n net.ipv4.ip_unprivileged_port_start)" -gt 443 ]; then
  echo "Port 443 needs: sudo sysctl -w net.ipv4.ip_unprivileged_port_start=443" >&2
  exit 1
fi

# Dawn's manifest for every version dawn_targets.py plan found: deps/dawn/<target>/manifest.json for Forge and NeoForge,
# deps/dawn/fabric/<target>.json for Fabric. dawn-replay reads them as replay/manifests/<target>/manifest.json.
rm -rf replay/manifests replay/ca replay/token.txt
mkdir -p replay/manifests
for manifest in deps/dawn/*/manifest.json deps/dawn/fabric/*-fabric.json; do
  [ -f "$manifest" ] || continue
  case "$manifest" in
    */manifest.json) target="$(basename "$(dirname "$manifest")")" ;;
    *) target="$(basename "$manifest" .json)" ;;
  esac
  mkdir -p "replay/manifests/$target"
  cp "$manifest" "replay/manifests/$target/manifest.json"
done
echo "Serving Dawn's manifest for $(ls replay/manifests | wc -l) versions"

py=python3; [ "${RUNNER_OS:-}" = Windows ] && py=python
# ca.pem appears once the replay listens.
"$py" -I "$PROMETHEUS_CI/recording.py" start replay --jar dawn-replay.jar --ready replay/ca/ca.pem -- \
  serve --recording replay/published.jsonl --ca replay/ca/ca.pem --token replay/token.txt \
  --unanswered replay/unanswered.txt --changes replay/changes.txt --manifests replay/manifests

# a path Java on Windows reads too (D:/a/..., not /d/a/...)
root="$(cygpath -m "$PWD" 2>/dev/null || pwd)"
token="$(tr -d '\r\n' < replay/token.txt)"
user="$(jq -r 'select(.type == "http" and (.path | startswith("/v2/profile/me"))) | .body.profile.userId.value' \
  replay/published.jsonl | head -1 | tr -d '\r')"
[ -n "$user" ] && [ "$user" != null ] || { echo "the recording has no profile" >&2; exit 1; }

jq --arg root "$root" --arg user "$user" --arg token "$token" '
    .name += "-replay"
    | .description = "verity.json games, signed in to a recording of the test account (.github/scripts/replay_start.sh)"
    | .mods = [{"path": "replay/replay-agent.jar", "agent": true}] + .mods
    | .jvm.args += [
        "-Dprometheus.replay.hosts=api.dawn.gg",
        "-Dprometheus.replay.address=127.0.0.1",
        "-Dprometheus.replay.ca=" + $root + "/replay/ca/ca.pem",
        "-Dprometheus.verity.dawnUser=" + $user
      ]
    | .game.env.DAWN_ACCESS_TOKEN = $token' verity.json > "$profile"
echo "dawn-replay serves api.dawn.gg on 127.0.0.1:443 as user $user, for $(jq '.targets | length' "$profile") targets"
