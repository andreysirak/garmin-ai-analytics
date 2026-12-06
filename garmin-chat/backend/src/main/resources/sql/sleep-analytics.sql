SELECT sleep.calendar_date,
       COALESCE((
           SELECT jsonb_object_agg(fields.name, sleep.payload -> fields.name)
           FROM unnest(ARRAY[
               'id', 'calendarDate', 'sleepFromDevice', 'sleepTimeSeconds', 'sleepScores',
               'deepSleepSeconds', 'lightSleepSeconds', 'remSleepSeconds', 'awakeSleepSeconds',
               'unmeasurableSleepSeconds', 'sleepStartTimestampGMT', 'sleepEndTimestampGMT',
               'sleepStartTimestampLocal', 'sleepEndTimestampLocal', 'avgSleepStress',
               'averageRespirationValue', 'lowestRespirationValue', 'highestRespirationValue',
               'napTimeSeconds'
           ]) AS fields(name)
           -- JSON null survives this check. An absent key yields SQL NULL.
           WHERE (sleep.payload -> fields.name) IS NOT NULL
       ), '{}'::jsonb) AS measurements
FROM staging.stg_garmin_sleep AS sleep
WHERE sleep.user_profile_id = :profileId
  AND sleep.calendar_date BETWEEN :startDate AND :endDate
ORDER BY sleep.calendar_date
