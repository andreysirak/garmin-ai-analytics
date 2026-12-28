-- Run once as the database administrator, with psql.
\set ON_ERROR_STOP on
CREATE ROLE garmin_chat_writer LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE
  NOREPLICATION NOBYPASSRLS;
GRANT CONNECT ON DATABASE garmin_analytics TO garmin_chat_writer;
\password garmin_chat_writer
\ir 001-chat.sql
