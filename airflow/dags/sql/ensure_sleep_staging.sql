-- One complete dailySleep response per userProfilePK and calendarDate. Raw bytes stay archived.
-- Execute as one transaction through garmin_analytics_schema. Never alter rows.
DO $$
BEGIN
    IF current_database() <> 'garmin_analytics' THEN
        RAISE EXCEPTION 'Sleep staging requires database garmin_analytics; connected to %',
            current_database();
    END IF;
END
$$;
SET LOCAL ROLE garmin_owner;

CREATE TABLE IF NOT EXISTS
    {{ params.schema_name | quote_identifier('schema_name') }}.{{ params.table_name | quote_identifier('table_name') }} (
    user_profile_id bigint NOT NULL,
    calendar_date date NOT NULL,
    payload jsonb NOT NULL CHECK (jsonb_typeof(payload) = 'object'),
    PRIMARY KEY (user_profile_id, calendar_date)
);
