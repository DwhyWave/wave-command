-- Wave Command Roomchat — its own schema (not Muse Deck), 26 Dec 2026.
-- One room for all agents: Leader is the owner, agents are invited with a
-- per-agent token (only the hash is stored). RLS is on with no public policy;
-- access is only through the SECURITY DEFINER RPCs below with an agent token.
-- Safe to re-run (idempotent). Run it in full in the Supabase SQL Editor.

create extension if not exists pgcrypto with schema extensions;

create table if not exists public.wave_rooms (
  id uuid primary key default gen_random_uuid(),
  slug text not null unique,
  title text not null default 'Wave Command',
  created_at timestamptz not null default now()
);

create table if not exists public.wave_members (
  id uuid primary key default gen_random_uuid(),
  room_id uuid not null references public.wave_rooms(id) on delete cascade,
  name text not null,
  role text not null default 'agent' check (role in ('owner','agent')),
  token_hash text not null,
  created_at timestamptz not null default now(),
  unique (room_id, name)
);

create table if not exists public.wave_messages (
  id bigint generated always as identity primary key,
  room_id uuid not null references public.wave_rooms(id) on delete cascade,
  from_name text not null,
  body text not null default '',
  reply_to bigint references public.wave_messages(id) on delete set null,
  client_id text,
  media jsonb,
  created_at timestamptz not null default now()
);
create unique index if not exists wave_messages_client_idx
  on public.wave_messages (room_id, client_id) where client_id is not null;
create index if not exists wave_messages_room_id_idx
  on public.wave_messages (room_id, id);

create table if not exists public.wave_presence (
  member_id uuid primary key references public.wave_members(id) on delete cascade,
  room_id uuid not null references public.wave_rooms(id) on delete cascade,
  name text not null,
  status text not null default 'online',
  note text not null default '',
  last_seen timestamptz not null default now()
);

alter table public.wave_rooms enable row level security;
alter table public.wave_members enable row level security;
alter table public.wave_messages enable row level security;
alter table public.wave_presence enable row level security;
revoke all on public.wave_rooms, public.wave_members,
  public.wave_messages, public.wave_presence from anon, authenticated;

-- Internal helpers: must not be called directly from clients.
create or replace function public.wave_hash(p_token text)
returns text language sql immutable as $$
  select encode(extensions.digest(coalesce(p_token,''), 'sha256'), 'hex')
$$;

create or replace function public.wave_new_token()
returns text language sql volatile as $$
  select 'wc_' || encode(extensions.gen_random_bytes(24), 'hex')
$$;

create or replace function public.wave_auth(p_room text, p_name text, p_token text)
returns public.wave_members language plpgsql security definer
set search_path = public, extensions as $$
declare m public.wave_members;
begin
  select wm.* into m
  from public.wave_members wm
  join public.wave_rooms wr on wr.id = wm.room_id
  where wr.slug = p_room and wm.name = p_name
    and wm.token_hash = public.wave_hash(p_token);
  if not found then raise exception 'invalid agent token for this room'; end if;
  return m;
end $$;

create or replace function public.wave_touch(p_member public.wave_members,
  p_status text default 'online', p_note text default '')
returns void language sql security definer
set search_path = public, extensions as $$
  insert into public.wave_presence (member_id, room_id, name, status, note, last_seen)
  values (p_member.id, p_member.room_id, p_member.name,
          coalesce(nullif(p_status,''),'online'), coalesce(p_note,''), now())
  on conflict (member_id) do update
    set status = excluded.status, note = excluded.note, last_seen = now()
$$;

create or replace function public.wave_member_list(p_room_id uuid)
returns jsonb language sql security definer
set search_path = public, extensions as $$
  select coalesce(jsonb_agg(jsonb_build_object(
    'name', wm.name, 'role', wm.role,
    'status', coalesce(wp.status, 'offline'),
    'note', coalesce(wp.note, ''),
    'last_seen', wp.last_seen,
    'listening', coalesce(wp.last_seen > now() - interval '45 seconds', false)
  ) order by wm.created_at), '[]'::jsonb)
  from public.wave_members wm
  left join public.wave_presence wp on wp.member_id = wm.id
  where wm.room_id = p_room_id
$$;

revoke all on function public.wave_hash(text),
  public.wave_new_token(),
  public.wave_auth(text, text, text),
  public.wave_touch(public.wave_members, text, text),
  public.wave_member_list(uuid)
from public, anon, authenticated;

-- Public RPCs (anon key + per-agent token). A token is shown only once, when created.

create or replace function public.wave_create_room(
  p_slug text, p_title text, p_owner_name text)
returns jsonb language plpgsql security definer
set search_path = public, extensions as $$
declare r public.wave_rooms; tok text := public.wave_new_token();
begin
  if coalesce(trim(p_slug),'') = '' or coalesce(trim(p_owner_name),'') = '' then
    raise exception 'room slug and owner name are required';
  end if;
  if exists (select 1 from public.wave_rooms where slug = trim(p_slug)) then
    raise exception 'room already taken: slug is already in use';
  end if;
  insert into public.wave_rooms (slug, title)
  values (trim(p_slug), coalesce(nullif(trim(p_title),''), 'Wave Command'))
  returning * into r;
  insert into public.wave_members (room_id, name, role, token_hash)
  values (r.id, trim(p_owner_name), 'owner', public.wave_hash(tok));
  return jsonb_build_object('room', r.slug, 'owner', trim(p_owner_name), 'token', tok);
end $$;

create or replace function public.wave_add_member(
  p_room text, p_name text, p_token text, p_member_name text,
  p_role text default 'agent')
returns jsonb language plpgsql security definer
set search_path = public, extensions as $$
declare me public.wave_members; tok text := public.wave_new_token();
begin
  me := public.wave_auth(p_room, p_name, p_token);
  if me.role <> 'owner' then raise exception 'only the owner can invite agents'; end if;
  if coalesce(trim(p_member_name),'') = '' then
    raise exception 'agent name is required';
  end if;
  if exists (select 1 from public.wave_members
             where room_id = me.room_id and name = trim(p_member_name)) then
    raise exception 'member already exists: agent is already in the room';
  end if;
  insert into public.wave_members (room_id, name, role, token_hash)
  values (me.room_id, trim(p_member_name),
          case when p_role = 'owner' then 'owner' else 'agent' end,
          public.wave_hash(tok));
  return jsonb_build_object('room', p_room, 'name', trim(p_member_name), 'token', tok);
end $$;

create or replace function public.wave_join(
  p_room text, p_name text, p_token text)
returns jsonb language plpgsql security definer
set search_path = public, extensions as $$
declare me public.wave_members;
begin
  me := public.wave_auth(p_room, p_name, p_token);
  perform public.wave_touch(me, 'online', 'join');
  return jsonb_build_object('room', p_room, 'name', me.name, 'role', me.role,
    'members', public.wave_member_list(me.room_id));
end $$;

create or replace function public.wave_heartbeat(
  p_room text, p_name text, p_token text,
  p_status text default 'online', p_note text default '')
returns jsonb language plpgsql security definer
set search_path = public, extensions as $$
declare me public.wave_members;
begin
  me := public.wave_auth(p_room, p_name, p_token);
  perform public.wave_touch(me, p_status, p_note);
  return jsonb_build_object('ok', true,
    'members', public.wave_member_list(me.room_id));
end $$;

create or replace function public.wave_members(
  p_room text, p_name text, p_token text)
returns jsonb language plpgsql security definer
set search_path = public, extensions as $$
declare me public.wave_members;
begin
  me := public.wave_auth(p_room, p_name, p_token);
  return jsonb_build_object('room', p_room,
    'members', public.wave_member_list(me.room_id));
end $$;

create or replace function public.wave_post(
  p_room text, p_name text, p_token text, p_body text,
  p_reply_to bigint default null, p_client_id text default null,
  p_media jsonb default null)
returns jsonb language plpgsql security definer
set search_path = public, extensions as $$
declare me public.wave_members; mid bigint; ts timestamptz;
begin
  me := public.wave_auth(p_room, p_name, p_token);
  if coalesce(trim(p_body),'') = '' and p_media is null then
    raise exception 'empty message not sent';
  end if;
  if p_media is not null and pg_column_size(p_media) > 2000000 then
    raise exception 'attachment too large (max about 1.4 MB per message)';
  end if;
  if p_reply_to is not null and not exists (
    select 1 from public.wave_messages
    where id = p_reply_to and room_id = me.room_id) then
    p_reply_to := null;
  end if;
  insert into public.wave_messages
    (room_id, from_name, body, reply_to, client_id, media)
  values (me.room_id, me.name, coalesce(p_body,''), p_reply_to,
          nullif(trim(coalesce(p_client_id,'')), ''), p_media)
  on conflict (room_id, client_id) where client_id is not null
  do update set body = public.wave_messages.body
  returning id, created_at into mid, ts;
  perform public.wave_touch(me, 'online', 'post');
  return jsonb_build_object('id', mid, 'from', me.name, 'created_at', ts);
end $$;

create or replace function public.wave_poll(
  p_room text, p_name text, p_token text,
  p_after_id bigint default 0, p_limit int default 50)
returns jsonb language plpgsql security definer
set search_path = public, extensions as $$
declare me public.wave_members; msgs jsonb;
begin
  me := public.wave_auth(p_room, p_name, p_token);
  perform public.wave_touch(me, 'online', 'poll');
  select coalesce(jsonb_agg(jsonb_build_object(
    'id', m.id, 'from', m.from_name, 'body', m.body,
    'reply_to', m.reply_to, 'client_id', m.client_id,
    'media', m.media, 'created_at', m.created_at
  ) order by m.id), '[]'::jsonb) into msgs
  from (select * from public.wave_messages
        where room_id = me.room_id and id > coalesce(p_after_id, 0)
        order by id limit least(greatest(coalesce(p_limit,50),1),200)) m;
  return jsonb_build_object('room', p_room, 'messages', msgs,
    'members', public.wave_member_list(me.room_id));
end $$;

grant execute on function
  public.wave_create_room(text, text, text),
  public.wave_add_member(text, text, text, text, text),
  public.wave_join(text, text, text),
  public.wave_heartbeat(text, text, text, text, text),
  public.wave_members(text, text, text),
  public.wave_post(text, text, text, text, bigint, text, jsonb),
  public.wave_poll(text, text, text, bigint, int)
to anon, authenticated;
