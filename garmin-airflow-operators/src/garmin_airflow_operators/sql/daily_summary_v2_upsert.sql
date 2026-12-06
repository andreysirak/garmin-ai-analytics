-- Reject changed bytes before parsing JSONB or writing any rows.
WITH checked_archive AS (
    SELECT CASE
        WHEN sha256(convert_to(raw_json, 'UTF8')) = decode(%(archive_sha256)s, 'hex')
        THEN raw_json
        ELSE 'Archive changed after Check (expected SHA-256 ' || COALESCE(%(archive_sha256)s, 'missing') || ')'
    END::jsonb AS payload
    FROM (VALUES (%(payload)s::text)) AS archive(raw_json)
)
INSERT INTO {{ params.schema_name | quote_identifier('schema_name') }}.{{ params.table_name | quote_identifier('table_name') }} AS target
    (user_profile_id, calendar_date, payload, source_archive)
SELECT (record.payload ->> 'userProfilePk')::bigint,
       (record.payload ->> 'calendarDate')::date,
       record.payload,
       %(source_archive)s::text
FROM checked_archive
CROSS JOIN LATERAL jsonb_array_elements(checked_archive.payload -> 'data') AS record(payload)
ORDER BY 1, 2
ON CONFLICT (user_profile_id, calendar_date)
DO UPDATE SET payload = EXCLUDED.payload, source_archive = EXCLUDED.source_archive
WHERE (target.payload, target.source_archive)
    IS DISTINCT FROM (EXCLUDED.payload, EXCLUDED.source_archive)
