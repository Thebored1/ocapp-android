-- QR device linking: the desktop shows a one-time QR code; the signed-in phone app
-- approves the request with its Supabase session, and the desktop claims the session once.
--
-- The table has RLS enabled and no policies, so clients cannot read/write it directly.
-- Only the SECURITY DEFINER functions below expose the minimal operations:
--   * create_device_link  (anon): desktop inserts a pending request (id + random secret).
--   * approve_device_link (authenticated): phone attaches its own session tokens.
--   * claim_device_link   (anon): desktop exchanges id + secret for the session once.
create table if not exists public.device_links (
  id               uuid primary key,
  secret           text not null,
  created_at       timestamptz not null default now(),
  expires_at       timestamptz not null,
  status           text not null default 'pending' check (status in ('pending', 'approved')),
  user_id          uuid references auth.users (id) on delete cascade,
  access_token     text,
  refresh_token    text,
  token_expires_at bigint,
  email            text
);

alter table public.device_links enable row level security;
revoke all on public.device_links from anon, authenticated;

create or replace function public.create_device_link(p_id uuid, p_secret text, p_expires_at timestamptz)
returns boolean
language plpgsql
security definer
set search_path = ''
as $$
begin
  if p_id is null or p_secret is null or length(p_secret) < 32 or p_expires_at <= now() then
    return false;
  end if;
  -- Keep the table small even if the desktop abandoned a request.
  delete from public.device_links where expires_at < now() - interval '10 minutes';
  insert into public.device_links (id, secret, expires_at)
  values (p_id, p_secret, p_expires_at)
  on conflict (id) do nothing;
  return found;
end;
$$;

revoke all on function public.create_device_link(uuid, text, timestamptz) from public;
grant execute on function public.create_device_link(uuid, text, timestamptz) to anon, authenticated;

create or replace function public.approve_device_link(
  p_id uuid,
  p_secret text,
  p_access_token text,
  p_refresh_token text,
  p_expires_at bigint
)
returns boolean
language plpgsql
security definer
set search_path = ''
as $$
declare
  uid uuid := auth.uid();
  user_email text;
begin
  if uid is null or p_access_token is null or p_refresh_token is null then
    return false;
  end if;
  select email into user_email from auth.users where id = uid;
  update public.device_links
     set status = 'approved',
         user_id = uid,
         access_token = p_access_token,
         refresh_token = p_refresh_token,
         token_expires_at = p_expires_at,
         email = user_email
   where id = p_id
     and secret = p_secret
     and status = 'pending'
     and expires_at > now();
  return found;
end;
$$;

revoke all on function public.approve_device_link(uuid, text, text, text, bigint) from public;
grant execute on function public.approve_device_link(uuid, text, text, text, bigint) to authenticated;

create or replace function public.claim_device_link(p_id uuid, p_secret text)
returns jsonb
language plpgsql
security definer
set search_path = ''
as $$
declare
  r public.device_links%rowtype;
begin
  select * into r
    from public.device_links
   where id = p_id
     and secret = p_secret
     and status = 'approved'
     and expires_at > now()
   for update;
  if not found then
    return null;
  end if;
  delete from public.device_links where id = r.id;
  return jsonb_build_object(
    'access_token', r.access_token,
    'refresh_token', r.refresh_token,
    'expires_at', r.token_expires_at,
    'user_id', r.user_id,
    'email', coalesce(r.email, '')
  );
end;
$$;

revoke all on function public.claim_device_link(uuid, text) from public;
grant execute on function public.claim_device_link(uuid, text) to anon, authenticated;
