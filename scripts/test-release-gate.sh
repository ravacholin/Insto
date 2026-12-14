#!/usr/bin/env bash
# Tests of scripts/release-gate.sh with a fake gh (no network). Run: bash scripts/test-release-gate.sh
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT

# The fake gh answers from files: pulls, runs and jobs, chosen by the URL. It applies --jq with jq.
cat > "$work/gh" <<'FAKE'
#!/usr/bin/env bash
url=$2; filter=$4
case "$url" in
  */pulls) file=$FAKE_DIR/pulls.json ;;
  *runs\?head_sha=*event=pull_request*) file=$FAKE_DIR/pr-runs.json ;;
  *runs\?head_sha=*event=workflow_dispatch*) file=$FAKE_DIR/manual-runs.json ;;
  */jobs*) file=$FAKE_DIR/jobs.json ;;
esac
[[ -f "$file" ]] || file=$FAKE_DIR/empty-runs.json
jq -r "$filter" "$file"
FAKE
chmod +x "$work/gh"
export INSTO_GATE_GH=$work/gh FAKE_DIR=$work
echo '{"workflow_runs":[]}' > "$work/empty-runs.json"
echo '[{"merged_at":"x","head":{"sha":"head1"}}]' > "$work/pulls.json"
fails=0
check() { # name expected-exit
  local code=0
  bash "$here/release-gate.sh" owner/repo main1 > "$work/out" 2>&1 || code=$?
  if [[ $code -ne $2 ]]; then echo "FAIL $1: exit $code"; cat "$work/out"; fails=$((fails+1)); else echo "ok $1"; fi
}
run() { echo "{\"workflow_runs\":[{\"id\":7,\"name\":\"Android tests\",\"status\":\"$1\",\"conclusion\":\"$2\",\"created_at\":\"$3\"}]}"; }
jobs() { echo "{\"jobs\":[{\"name\":\"checks\",\"conclusion\":\"$1\"},{\"name\":\"test\",\"conclusion\":\"$2\"},{\"name\":\"advisory\",\"conclusion\":\"$3\"}]}"; }

run completed success 1 > "$work/pr-runs.json"; jobs success success success > "$work/jobs.json"
check "green pull request" 0
jobs success success failure > "$work/jobs.json"
check "advisory failed" 1
jobs success success skipped > "$work/jobs.json"
check "advisory skipped" 1
run completed failure 1 > "$work/pr-runs.json"
check "run failed" 1
run in_progress null 1 > "$work/pr-runs.json"
check "run pending" 1
# A later red run is not hidden by an earlier green one.
echo '{"workflow_runs":[{"id":1,"name":"Android tests","status":"completed","conclusion":"success","created_at":"2026-01-01"},{"id":2,"name":"Android tests","status":"completed","conclusion":"failure","created_at":"2026-01-02"}]}' > "$work/pr-runs.json"
jobs success success success > "$work/jobs.json"
check "latest run wins" 1
rm "$work/pr-runs.json"
check "no run at all" 1
run completed success 1 > "$work/manual-runs.json"
check "manual run on the commit" 0
[[ $fails -eq 0 ]] || exit 1
