-- Memory groups: the area an entry is filed in ("Mercury", "University", "Money"), named by the model.
-- Also the 'file' kind: a file the user attached, kept whole.
alter table public.memories add column if not exists grp text not null default '';
alter table public.memories drop constraint if exists memories_kind_check;
alter table public.memories add constraint memories_kind_check check (kind in ('profile', 'topic', 'seen', 'task', 'file'));
