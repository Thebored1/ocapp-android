-- memories: what the models remember across chats. One profile per user ("About you", its id is
-- the user's own id) and any number of topics (Mercury, Game theory, ...). The body is free-form
-- Markdown, organised however the model (or the user, editing it) sees fit.
-- Synced like chats: last write wins by updated_at, pulled by server_updated_at, soft deletes.
create table if not exists public.memories (
  id                uuid primary key,
  user_id           uuid not null default auth.uid() references auth.users (id) on delete cascade,
  kind              text not null check (kind in ('profile', 'topic')),
  title             text not null default '',
  summary           text not null default '',
  body              text not null default '',
  created_at        timestamptz not null,
  updated_at        timestamptz not null,
  deleted_at        timestamptz,
  server_updated_at timestamptz not null default clock_timestamp()
);

create index if not exists memories_user_cursor_idx on public.memories (user_id, server_updated_at);

drop trigger if exists memories_stale on public.memories;
create trigger memories_stale before update on public.memories
  for each row execute function public.reject_stale_update();
drop trigger if exists memories_server_ts on public.memories;
create trigger memories_server_ts before insert or update on public.memories
  for each row execute function public.set_server_updated_at();

alter table public.memories enable row level security;

drop policy if exists "own memories" on public.memories;
create policy "own memories" on public.memories
  for all to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

revoke all on public.memories from anon, public;
grant select, insert, update on public.memories to authenticated;
