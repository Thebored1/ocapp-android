-- memories.kind 'seen': a synced note that memory has already learned from the chat with this id
-- (title = curator version), so no device reads that chat again.
alter table public.memories drop constraint if exists memories_kind_check;
alter table public.memories add constraint memories_kind_check check (kind in ('profile', 'topic', 'seen'));
