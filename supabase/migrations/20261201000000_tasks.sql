-- memories.kind 'task': a scheduled task (title = name, body = JSON spec), synced like memory and
-- run on the server by the "tasks" Edge Function.
alter table public.memories drop constraint if exists memories_kind_check;
alter table public.memories add constraint memories_kind_check check (kind in ('profile', 'topic', 'seen', 'task'));
create index if not exists memories_tasks_idx on public.memories (kind) where kind = 'task' and deleted_at is null;
