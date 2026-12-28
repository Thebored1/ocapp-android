-- Memory photos: a private bucket, one folder per user (<user id>/<photo id>.jpg). Each signed-in
-- user can only read, add, replace and delete files in their own folder; the task runner uses the
-- service key.
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
values ('memory-photos', 'memory-photos', false, 5242880, array['image/jpeg'])
on conflict (id) do nothing;

drop policy if exists "memory photos: read own" on storage.objects;
drop policy if exists "memory photos: add own" on storage.objects;
drop policy if exists "memory photos: replace own" on storage.objects;
drop policy if exists "memory photos: delete own" on storage.objects;

create policy "memory photos: read own" on storage.objects for select to authenticated
  using (bucket_id = 'memory-photos' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "memory photos: add own" on storage.objects for insert to authenticated
  with check (bucket_id = 'memory-photos' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "memory photos: replace own" on storage.objects for update to authenticated
  using (bucket_id = 'memory-photos' and (storage.foldername(name))[1] = (select auth.uid())::text);
create policy "memory photos: delete own" on storage.objects for delete to authenticated
  using (bucket_id = 'memory-photos' and (storage.foldername(name))[1] = (select auth.uid())::text);
