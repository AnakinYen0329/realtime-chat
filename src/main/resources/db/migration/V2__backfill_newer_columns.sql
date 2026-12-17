-- V2: columns added after the first ddl-auto era. Idempotent so it is a no-op
-- on a fresh V1 database and backfills an older baselined database.
alter table room_members add column if not exists inbox_status varchar(10) not null default 'ACCEPTED';
alter table room_members add column if not exists role varchar(10) not null default 'MEMBER';
alter table messages add column if not exists type varchar(10) not null default 'TEXT';
alter table messages add column if not exists image_url varchar(2048);
alter table messages add column if not exists client_message_id varchar(64);
alter table messages add column if not exists edited_at timestamp with time zone;
alter table messages add column if not exists deleted_at timestamp with time zone;
alter table messages add column if not exists reply_to_id bigint;
