#!/usr/bin/env bash
# Stops the dawn-fake .github/scripts/fake_start.sh started and lists what it had no answer for, in the log and the job summary
# when there is one. Run from the repository root.
set -euo pipefail

if [ -f fake/server.pid ]; then
  kill "$(cat fake/server.pid)" 2>/dev/null || true
  rm -f fake/server.pid
fi

summary="${GITHUB_STEP_SUMMARY:-/dev/null}"
{
  echo "### Requests dawn-fake had no answer for"
  if [ -s fake/unanswered.txt ]; then
    echo '```'
    cat fake/unanswered.txt
    echo '```'
  else
    echo "None."
  fi
} | tee -a "$summary"
