-- Reject changed bytes before parsing JSONB or writing any rows.
WITH checked_archive AS (
    SELECT CASE
        WHEN sha256(convert_to(raw_json, 'UTF8')) = decode(%(archive_sha256)s, 'hex')
        THEN raw_json
        ELSE 'Archive changed after Check (expected SHA-256 ' || COALESCE(%(archive_sha256)s, 'missing') || ')'
    END::jsonb AS payload
    FROM (VALUES (%(payload)s::text)) AS archive(raw_json)
)
INSERT INTO {{ params.schema_name | quote_identifier('schema_name') }}.{{ params.table_name | quote_identifier('table_name') }}
    (user_profile_id, calendar_date, payload)
SELECT (payload ->> 'userProfilePK')::bigint,
       COALESCE((payload ->> 'calendarDate')::date, %(processing_date)s::date),
       payload
FROM checked_archive
WHERE true
ON CONFLICT (user_profile_id, calendar_date)
DO UPDATE SET payload = EXCLUDED.payload
