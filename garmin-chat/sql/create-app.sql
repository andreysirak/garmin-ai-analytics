-- Run as the database administrator after both staging tables exist.
\set ON_ERROR_STOP on
BEGIN;
DO $$
BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'garmin_chat_app') THEN
    CREATE ROLE garmin_chat_app LOGIN NOINHERIT NOSUPERUSER NOCREATEDB NOCREATEROLE
      NOREPLICATION NOBYPASSRLS;
  END IF;
END
$$;
GRANT CONNECT ON DATABASE garmin_analytics TO garmin_chat_app;
GRANT USAGE ON SCHEMA staging TO garmin_chat_app;
GRANT SELECT ON TABLE staging.stg_garmin_sleep, staging.stg_garmin_daily_summary_v2
  TO garmin_chat_app;
-- PUBLIC privileges and memberships are inherited even without explicit grants.
DO $$
BEGIN
  IF EXISTS (SELECT FROM pg_roles WHERE rolname = 'garmin_chat_app'
      AND (NOT rolcanlogin OR rolinherit OR rolsuper OR rolcreatedb OR rolcreaterole
          OR rolreplication OR rolbypassrls))
      OR EXISTS (SELECT FROM pg_auth_members WHERE member = 'garmin_chat_app'::regrole)
      OR has_database_privilege('garmin_chat_app', current_database(), 'CREATE')
      OR has_database_privilege('garmin_chat_app', current_database(), 'TEMPORARY')
      OR EXISTS (SELECT FROM pg_namespace n
          WHERE has_schema_privilege('garmin_chat_app', n.oid, 'CREATE'))
      OR has_table_privilege('garmin_chat_app', 'staging.stg_garmin_sleep', 'INSERT,UPDATE,DELETE,TRUNCATE')
      OR has_table_privilege('garmin_chat_app', 'staging.stg_garmin_daily_summary_v2',
          'INSERT,UPDATE,DELETE,TRUNCATE') THEN
    RAISE EXCEPTION 'garmin_chat_app has excess privileges; review role, memberships and PUBLIC grants';
  END IF;
END
$$;
COMMIT;
\ir 001-chat.sql
