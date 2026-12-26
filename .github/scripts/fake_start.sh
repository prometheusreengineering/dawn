#!/usr/bin/env bash
# Starts dawn-fake (.github/dawn-fake), Dawn's backend on loopback, and writes verity-fake.json: verity.json's games,
# signed in to it. Run from the repository root, after .github/scripts/verity_profile.sh, so verity.json has the
# loader's paths and, in CI, every version Dawn ships. It needs Java 25, dawn-fake.jar and dawn-fake-agent.jar in
# deps/dawn-fake/, and the catalog and manifests dawn_targets.py plan downloaded.
#
# dawn-fake listens on 127.0.0.1:443 in the background. Dawn Loader asks api.dawn.gg for its version's manifest before
# it loads Dawn, so dawn-fake answers with the ones plan saved.
# The profile gets the agent, first so it redirects api.dawn.gg before anything looks it up, the fake's CA, the Dawn
# user it signs in as (which makes verity/VerityChecks run the signed-in checks), and its test token
# (DAWN_ACCESS_TOKEN). Don't commit it.
#
# Requests it had no answer for are listed in fake/unanswered.txt; .github/scripts/fake_stop.sh stops it.
set -euo pipefail

profile=verity-fake.json
# FakeBackend.USER_ID
user=00000000-0000-4000-8000-00000000da00

# Dawn's websocket only connects to port 443.
if [ "$(uname -s)" = Linux ] && [ "$(id -u)" != 0 ]; then
  if [ "$(sysctl -n net.ipv4.ip_unprivileged_port_start)" -gt 443 ]; then
    echo "Port 443 needs: sudo sysctl -w net.ipv4.ip_unprivileged_port_start=443" >&2
    exit 1
  fi
fi

rm -rf fake
mkdir -p fake/manifests
# Dawn's manifest for every version dawn_targets.py plan found: deps/dawn/<target>/manifest.json for Forge and NeoForge,
# deps/dawn/fabric/<target>.json for Fabric. dawn-fake reads them as fake/manifests/<target>/manifest.json.
for manifest in deps/dawn/*/manifest.json deps/dawn/fabric/*-fabric.json; do
  [ -f "$manifest" ] || continue
  case "$manifest" in
    */manifest.json) target="$(basename "$(dirname "$manifest")")" ;;
    *) target="$(basename "$manifest" .json)" ;;
  esac
  mkdir -p "fake/manifests/$target"
  cp "$manifest" "fake/manifests/$target/manifest.json"
done
echo "Serving Dawn's manifest for $(ls fake/manifests | wc -l) versions"

nohup java -jar deps/dawn-fake/dawn-fake.jar --catalog deps/dawn/catalog.json --manifests fake/manifests \
  --ca fake/ca.pem --token fake/token.txt --unanswered fake/unanswered.txt > fake/server.log 2>&1 &
echo $! > fake/server.pid

# ca.pem appears once it listens.
for _ in $(seq 1 60); do
  [ -f fake/ca.pem ] && break
  kill -0 "$(cat fake/server.pid)" 2>/dev/null || { cat fake/server.log >&2; echo "dawn-fake exited" >&2; exit 1; }
  sleep 0.5
done
[ -f fake/ca.pem ] || { cat fake/server.log >&2; echo "dawn-fake didn't start" >&2; exit 1; }

# a path Java on Windows reads too (D:/a/..., not /d/a/...)
root="$(cygpath -m "$PWD" 2>/dev/null || pwd)"
token="$(tr -d '\r\n' < fake/token.txt)"

jq --arg root "$root" --arg user "$user" --arg token "$token" '
    .name += "-fake"
    | .description = "verity.json games, signed in to dawn-fake (.github/scripts/fake_start.sh)"
    | .mods = [{"path": "deps/dawn-fake/dawn-fake-agent.jar", "agent": true}] + .mods
    | .jvm.args += [
        "-Dprometheus.fake.hosts=api.dawn.gg",
        "-Dprometheus.fake.address=127.0.0.1",
        "-Dprometheus.fake.ca=" + $root + "/fake/ca.pem",
        "-Dprometheus.verity.dawnUser=" + $user
      ]
    | .game.env.DAWN_ACCESS_TOKEN = $token' verity.json > "$profile"
echo "dawn-fake serves api.dawn.gg on 127.0.0.1:443 as user $user, for $(jq '.targets | length' "$profile") targets"
