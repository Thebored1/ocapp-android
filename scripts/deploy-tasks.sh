#!/usr/bin/env bash
# Deploys scheduled tasks to Supabase through the Management API (no CLI needed):
#   1. the database change (memories.kind 'task'),
#   2. the "tasks" Edge Function (the shared Kotlin core as WebAssembly) and its secret,
#   3. a pg_cron job that checks every minute and calls it only when a task is due.
# Needs SUPABASE_ACCESS_TOKEN (a personal access token) and SUPABASE_URL in .env.
set -euo pipefail
cd "$(dirname "$0")/.."
env_val() { { grep -E "^$1=" .env || true; } | head -1 | cut -d= -f2- | sed 's/^"//; s/"$//'; }
TOKEN="$(env_val SUPABASE_ACCESS_TOKEN)"; URL="$(env_val SUPABASE_URL)"
[ -n "$TOKEN" ] || { echo "SUPABASE_ACCESS_TOKEN missing in .env"; exit 1; }
REF="$(echo "$URL" | sed -E 's#https://([^.]+)\..*#\1#')"
API="https://api.supabase.com/v1/projects/$REF"
auth=(-H "Authorization: Bearer $TOKEN")

# A secret only pg_cron and the function know (kept in .env so re-deploys reuse it).
SECRET="$(env_val TASKS_SECRET)"
if [ -z "$SECRET" ]; then SECRET="$(head -c 24 /dev/urandom | base64 | tr -dc 'A-Za-z0-9')"; [ -z "$(tail -c1 .env)" ] || echo >> .env; echo "TASKS_SECRET=$SECRET" >> .env; fi

sql() {  # runs SQL from stdin
  python3 -c 'import json,sys; print(json.dumps({"query": sys.stdin.read()}))' \
    | curl -sS --fail-with-body "${auth[@]}" -H "Content-Type: application/json" -X POST "$API/database/query" --data-binary @- >/dev/null
}

echo "1/4 database"
sql < supabase/migrations/20261201000000_tasks.sql

echo "2/4 build"
JAVA_HOME="${JAVA_HOME:-$HOME/.local/opt/jdk-21.0.13.1+2}" ./gradlew -q :taskrunner:compileProductionLibraryKotlinWasmJsOptimize
node scripts/build-tasks.mjs

echo "3/4 function"
python3 -c 'import json,sys; print(json.dumps([{"name": "TASKS_SECRET", "value": sys.argv[1]}]))' "$SECRET" \
  | curl -sS --fail-with-body "${auth[@]}" -H "Content-Type: application/json" -X POST "$API/secrets" --data-binary @- >/dev/null
F=supabase/functions/tasks
curl -sS --fail-with-body "${auth[@]}" -X POST "$API/functions/deploy?slug=tasks" \
  -F 'metadata={"entrypoint_path":"index.ts","name":"tasks","verify_jwt":false};type=application/json' \
  -F "file=@$F/index.ts;filename=index.ts" -F "file=@$F/runner.mjs;filename=runner.mjs" -F "file=@$F/wasm.ts;filename=wasm.ts" \
  | python3 -c 'import json,sys; d=json.load(sys.stdin); print("   ", d.get("slug"), "version", d.get("version"), d.get("status"))'

echo "4/4 schedule (every minute; the function only starts when a task is due)"
sql <<SQL
create extension if not exists pg_cron;
create extension if not exists pg_net;
select cron.unschedule(jobid) from cron.job where jobname = 'ocapp-tasks';
select cron.schedule('ocapp-tasks', '* * * * *', \$cron\$
  select net.http_post(
    url := '$URL/functions/v1/tasks',
    headers := jsonb_build_object('Content-Type', 'application/json', 'x-cron-secret', '$SECRET'),
    body := '{}'::jsonb,
    timeout_milliseconds := 10000)
  where exists (
    select 1 from public.memories
    where kind = 'task' and deleted_at is null
      and body::json->>'status' = 'active'
      and (body::json->>'nextRunAt')::bigint <= (extract(epoch from now()) * 1000)::bigint)
\$cron\$);
SQL
echo "done"
