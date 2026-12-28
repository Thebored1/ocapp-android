-- ocapp initial schema: chats, messages (a tree, for branching), encrypted user secrets.
-- Offline-first sync: clients write locally, push upserts (last write wins by updated_at),
-- and pull rows where server_updated_at > their cursor. Deletes are soft (deleted_at).

-- ---------------------------------------------------------------------------
-- server_updated_at: set by the server on every insert/update so pull cursors
-- never depend on device clocks.
-- ---------------------------------------------------------------------------
create or replace function public.set_server_updated_at()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  new.server_updated_at := clock_timestamp();
  return new;
end;
$$;

-- Last write wins: ignore an incoming update whose client updated_at is older
-- than what the server already has.
create or replace function public.reject_stale_update()
returns trigger
language plpgsql
set search_path = ''
as $$
begin
  if new.updated_at < old.updated_at then
    return null;  -- keep the newer row, silently skip
  end if;
  return new;
end;
$$;

-- ---------------------------------------------------------------------------
-- chats
-- ---------------------------------------------------------------------------
create table public.chats (
  id                uuid primary key,
  user_id           uuid not null default auth.uid() references auth.users (id) on delete cascade,
  title             text not null default '',
  model_id          text,
  pinned            boolean not null default false,
  -- Branching / forks. No foreign keys on these: rows can arrive in any order
  -- during sync, and a fork must survive its source chat being deleted.
  active_leaf_id         uuid,   -- last message of the branch currently shown
  forked_from_chat_id    uuid,
  forked_from_message_id uuid,
  created_at        timestamptz not null,
  updated_at        timestamptz not null,
  deleted_at        timestamptz,
  server_updated_at timestamptz not null default clock_timestamp()
);

create index chats_user_cursor_idx on public.chats (user_id, server_updated_at);

-- ---------------------------------------------------------------------------
-- messages
-- parts: JSON array of {type: text|reasoning|tool_call|tool_result|source, ...}
-- ---------------------------------------------------------------------------
create table public.messages (
  id                uuid primary key,
  chat_id           uuid not null references public.chats (id) on delete cascade,
  user_id           uuid not null default auth.uid() references auth.users (id) on delete cascade,
  parent_id         uuid,  -- previous message in the tree; null for a root. No FK (sync order)
  role              text not null check (role in ('user', 'assistant', 'tool')),
  parts             jsonb not null default '[]'::jsonb check (jsonb_typeof(parts) = 'array'),
  model_id          text,
  usage             jsonb,
  status            text not null default 'complete'
                      check (status in ('complete', 'interrupted', 'error')),
  created_at        timestamptz not null,
  updated_at        timestamptz not null,
  deleted_at        timestamptz,
  server_updated_at timestamptz not null default clock_timestamp()
);

create index messages_user_cursor_idx on public.messages (user_id, server_updated_at);
create index messages_chat_order_idx on public.messages (chat_id, created_at, id);
create index messages_chat_parent_idx on public.messages (chat_id, parent_id);  -- siblings for ‹ n/m ›

-- ---------------------------------------------------------------------------
-- user_secrets: API keys encrypted on the device with a passphrase-derived key.
-- The server only ever sees ciphertext.
-- ---------------------------------------------------------------------------
create table public.user_secrets (
  user_id           uuid primary key default auth.uid() references auth.users (id) on delete cascade,
  kdf               text not null check (kdf in ('argon2id', 'pbkdf2-sha256')),
  kdf_params        jsonb not null,
  salt              bytea not null,
  nonce             bytea not null,
  ciphertext        bytea not null,
  updated_at        timestamptz not null,
  server_updated_at timestamptz not null default clock_timestamp()
);

-- ---------------------------------------------------------------------------
-- Triggers
-- ---------------------------------------------------------------------------
create trigger chats_stale before update on public.chats
  for each row execute function public.reject_stale_update();
create trigger chats_server_ts before insert or update on public.chats
  for each row execute function public.set_server_updated_at();

create trigger messages_stale before update on public.messages
  for each row execute function public.reject_stale_update();
create trigger messages_server_ts before insert or update on public.messages
  for each row execute function public.set_server_updated_at();

create trigger user_secrets_stale before update on public.user_secrets
  for each row execute function public.reject_stale_update();
create trigger user_secrets_server_ts before insert or update on public.user_secrets
  for each row execute function public.set_server_updated_at();

-- ---------------------------------------------------------------------------
-- Row Level Security: every row belongs to its user, nobody else can see it.
-- ---------------------------------------------------------------------------
alter table public.chats        enable row level security;
alter table public.messages     enable row level security;
alter table public.user_secrets enable row level security;

create policy "own chats" on public.chats
  for all to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

create policy "own messages" on public.messages
  for all to authenticated
  using ((select auth.uid()) = user_id)
  with check (
    (select auth.uid()) = user_id
    and exists (
      select 1 from public.chats c
      where c.id = chat_id and c.user_id = (select auth.uid())
    )
  );

create policy "own secrets" on public.user_secrets
  for all to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

-- Hard deletes are not part of sync; clients set deleted_at instead.
revoke delete on public.chats, public.messages from anon, authenticated;
revoke all on public.chats, public.messages, public.user_secrets from anon;
