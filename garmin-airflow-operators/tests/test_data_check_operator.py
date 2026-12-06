"""Archive validation for Garmin Check operators."""

import json
from hashlib import sha256

import pytest
from airflow.exceptions import AirflowException

from garmin_airflow_operators.data_check_operator import read_json_archive


def test_reader_preserves_archive_and_returns_object(archive, payload):
    before = archive.read_bytes()
    result = read_json_archive(str(archive))
    assert result == (payload, sha256(before).hexdigest())
    assert archive.read_bytes() == before
    assert (archive.parent / "_SUCCESS").read_bytes() == b""


@pytest.mark.parametrize("payload", [{}, {"generic": [1, None, {"nested": True}]}])
def test_generic_reader_has_no_garmin_key_requirements(archive, payload):
    archive.write_text(json.dumps(payload))
    assert read_json_archive(str(archive))[0] == payload


@pytest.mark.parametrize("contents, error", [
    (b'{"unfinished":', "not valid JSON"),
    (b"\xff", "not valid UTF-8 JSON"),
    (b"[]", "must be an object"),
    (b"null", "must be an object"),
    (b'"text"', "must be an object"),
    (b"true", "must be an object"),
    (b"42", "must be an object"),
    (b'{"value": NaN}', "not valid JSON"),
    (b'{"value": Infinity}', "not valid JSON"),
    (b'{"value": -Infinity}', "not valid JSON"),
])
def test_reader_rejects_invalid_json_without_changing_archive(archive, contents, error):
    archive.write_bytes(contents)
    with pytest.raises(AirflowException, match=error):
        read_json_archive(str(archive))
    assert archive.read_bytes() == contents


@pytest.mark.parametrize("json_file", [None, "", "relative/response.json", 42])
def test_reader_requires_absolute_file_path(json_file):
    with pytest.raises(AirflowException, match="json_file must be an absolute file path"):
        read_json_archive(json_file)


@pytest.mark.parametrize("path_kind", ["missing", "file"])
def test_reader_requires_existing_directory(tmp_path, path_kind):
    directory = tmp_path / "attempt"
    if path_kind == "file":
        directory.touch()
    with pytest.raises(AirflowException, match="not an existing archive directory"):
        read_json_archive(str(directory / "response.json"))


@pytest.mark.parametrize("filename", ["_SUCCESS", "2026-11-09.json"])
def test_reader_rejects_file_symlinks_outside_source(archive, tmp_path, filename):
    target = tmp_path / "outside"
    target.write_bytes(b"")
    path = archive.parent / filename
    path.unlink()
    path.symlink_to(target)
    with pytest.raises(AirflowException, match="must stay within the source directory"):
        read_json_archive(str(archive))


@pytest.mark.parametrize("directory_kind", ["normalized", "symlink"])
def test_reader_accepts_normalized_or_symlink_parent(archive, directory_kind):
    directory = archive.parent / "../4"
    if directory_kind == "symlink":
        directory = archive.parent.parent / "alias"
        directory.symlink_to(archive.parent, target_is_directory=True)
    assert read_json_archive(str(directory / archive.name))[0]["userProfileId"] == 12


@pytest.mark.parametrize("filename", ["nested/response.json", "alias.json"])
def test_reader_accepts_contained_relative_filename(archive, filename):
    path = archive.parent / filename
    if filename == "alias.json":
        path.symlink_to(archive)
    else:
        path.parent.mkdir()
        path.write_bytes(archive.read_bytes())
        (path.parent / "_SUCCESS").touch()
    result = read_json_archive(str(path))
    assert result[0]["userProfileId"] == 12


@pytest.mark.parametrize("missing", ["_SUCCESS", "2026-11-09.json", "nonempty_marker", "marker_directory"])
def test_reader_requires_completed_archive(archive, missing):
    before = archive.read_bytes()
    if missing == "nonempty_marker":
        (archive.parent / "_SUCCESS").write_text("incomplete")
    elif missing == "marker_directory":
        (archive.parent / "_SUCCESS").unlink()
        (archive.parent / "_SUCCESS").mkdir()
    else:
        (archive.parent / missing).unlink()
    error = "Cannot read JSON archive" if missing == archive.name else "_SUCCESS"
    with pytest.raises(AirflowException, match=error):
        read_json_archive(str(archive))
    if archive.exists():
        assert archive.read_bytes() == before


def test_reader_requires_marker_in_the_files_own_parent(archive):
    nested = archive.parent / "nested" / "response.json"
    nested.parent.mkdir()
    nested.write_bytes(archive.read_bytes())
    # The completed outer directory must not mark the nested directory as complete.
    with pytest.raises(AirflowException, match="_SUCCESS"):
        read_json_archive(str(nested))


def test_reader_rejects_a_directory_in_place_of_the_json_file(archive):
    directory = archive.parent / "not-a-file.json"
    directory.mkdir()
    with pytest.raises(AirflowException, match="Cannot read JSON archive"):
        read_json_archive(str(directory))
