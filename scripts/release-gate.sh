#!/usr/bin/env bash
# Release gate: a commit of main is releasable only when «Android tests» finished its three jobs (checks, test,
# advisory) with success for the pull request that produced it (its last head commit), or for a manual run
# (workflow_dispatch) on this same commit. A partial, cancelled, skipped or pending run does not count.
# Usage: scripts/release-gate.sh OWNER/REPO SHA   (needs gh with actions:read and pull-requests:read)
# INSTO_GATE_GH overrides the gh binary (tests).
set -euo pipefail

repo=${1:?repository}
sha=${2:?commit}
gh_bin=${INSTO_GATE_GH:-gh}
workflow="Android tests"
required=(checks test advisory)

# The heads to accept: the pull requests whose merge produced $sha, then $sha itself (a manual run on main).
heads=$("$gh_bin" api "repos/$repo/commits/$sha/pulls" --jq '.[] | select(.merged_at != null) | .head.sha' || true)
candidates=()
while IFS= read -r head; do [[ -n "$head" ]] && candidates+=("$head:pull_request"); done <<< "$heads"
candidates+=("$sha:workflow_dispatch")

for candidate in "${candidates[@]}"; do
  head=${candidate%%:*}
  event=${candidate##*:}
  # The most recent run of the workflow for that commit and event: an earlier green run never hides a later red one.
  run=$("$gh_bin" api "repos/$repo/actions/runs?head_sha=$head&event=$event&per_page=100" \
    --jq "[.workflow_runs[] | select(.name == \"$workflow\")] | sort_by(.created_at) | last | select(. != null) | \"\(.id) \(.status) \(.conclusion)\"")
  [[ -z "$run" ]] && continue
  read -r id status conclusion <<< "$run"
  if [[ "$status" != completed || "$conclusion" != success ]]; then
    echo "::error::«$workflow» $id ($event, ${head:0:7}) terminó como $status/$conclusion: no se publica."
    exit 1
  fi
  jobs=$("$gh_bin" api "repos/$repo/actions/runs/$id/jobs?per_page=100" --jq '.jobs[] | "\(.name)=\(.conclusion)"')
  for job in "${required[@]}"; do
    if ! grep -qx "$job=success" <<< "$jobs"; then
      echo "::error::«$workflow» $id: el job $job no terminó con success ($(grep "^$job=" <<< "$jobs" || echo ausente)). No se publica."
      exit 1
    fi
  done
  echo "Puerta del release: «$workflow» $id ($event, ${head:0:7}) completó checks, test y advisory."
  exit 0
done

echo "::error::No hay una corrida completa de «$workflow» para ${sha:0:7} ni para el PR que lo fusionó. Corré el workflow sobre main (workflow_dispatch) o fusioná un PR verificado."
exit 1
