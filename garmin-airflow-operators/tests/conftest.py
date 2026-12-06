import json

import pytest


@pytest.fixture
def payload():
    return {
        "userProfileId": 12,
        "calendarDate": "2026-11-09",
        "totalSteps": 8100,
        "bodyBatteryDynamicFeedbackEvent": {"bodyBatteryLevel": "HIGH"},
        "endOfDayBodyBatteryDynamicFeedbackEvent": {"bodyBatteryLevel": "LOW"},
        "bodyBatteryActivityEventList": [{"eventType": "ACTIVITY", "bodyBatteryImpact": -8}],
        "unknownGarminField": {"nested": [1, None, "sensitive synthetic value"]},
        "lastSyncTimestampGMT": "2026-11-09T17:18:29.941Z",
    }


@pytest.fixture
def archive(tmp_path, payload):
    directory = tmp_path / "2026-11-09/4"
    directory.mkdir(parents=True)
    (directory / "_SUCCESS").touch()
    path = directory / "2026-11-09.json"
    path.write_bytes((json.dumps(payload, indent=2) + "\r\n").encode("utf-8"))
    return path
