INSERT INTO staging.stg_garmin_daily_summary_v2 AS target
    (user_profile_id, calendar_date, payload, source_archive)
SELECT (record.payload ->> 'userProfilePk')::bigint,
       (record.payload ->> 'calendarDate')::date,
       record.payload,
       %s::text
FROM jsonb_array_elements(%s::jsonb -> 'data') AS record(payload)
ORDER BY 1, 2
ON CONFLICT (user_profile_id, calendar_date)
DO UPDATE SET payload = EXCLUDED.payload, source_archive = EXCLUDED.source_archive
WHERE (target.payload, target.source_archive)
    IS DISTINCT FROM (EXCLUDED.payload, EXCLUDED.source_archive)
