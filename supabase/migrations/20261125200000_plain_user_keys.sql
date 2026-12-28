-- ---------------------------------------------------------------------------
-- user_keys: the user's API keys (OpenCode Go, search providers) as plain JSON,
-- one row per user. Replaces the passphrase-encrypted user_secrets backup.
--
-- Protection: Row Level Security limits every read and write to the signed-in
-- owner, and the anon role has no access at all. Note: unlike the old backup,
-- these values are readable by anyone with admin access to this Supabase project
-- (dashboard, service_role key, database backups).
-- ---------------------------------------------------------------------------
create table if not exists public.user_keys (
  user_id    uuid primary key default auth.uid() references auth.users (id) on delete cascade,
  keys       jsonb not null default '{}'::jsonb check (jsonb_typeof(keys) = 'object'),
  updated_at timestamptz not null default now()
);

create or replace function public.touch_user_keys() returns trigger
language plpgsql set search_path = '' as $$
begin
  new.updated_at := now();
  return new;
end $$;

drop trigger if exists user_keys_touch on public.user_keys;
create trigger user_keys_touch before update on public.user_keys
  for each row execute function public.touch_user_keys();

alter table public.user_keys enable row level security;

drop policy if exists "own keys" on public.user_keys;
create policy "own keys" on public.user_keys
  for all to authenticated
  using ((select auth.uid()) = user_id)
  with check ((select auth.uid()) = user_id);

revoke all on public.user_keys from anon, public;
grant select, insert, update, delete on public.user_keys to authenticated;

-- The passphrase backup is gone; drop its table (it only ever held ciphertext).
drop table if exists public.user_secrets;
