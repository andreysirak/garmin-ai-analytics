"""Prepare and verify Mac -> Colima/Docker -> kind PostgreSQL bind mounts."""

import argparse
import json
import os
import re
import subprocess
import sys
import uuid
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
STORAGE_ROOT = Path(os.environ.get("GARMIN_DATABASE_STORAGE_ROOT", ROOT / "data/postgresql"))
DATABASES = {
    "airflow": {"node_path": "/mnt/postgresql-airflow", "data_directory": "data"},
    "garmin-analytics": {"node_path": "/mnt/postgresql-garmin-analytics", "data_directory": "pgdata"},
}
MARKER = ".volume-id"
PROBE_IMAGE = "busybox:1.37"


def volume_identity(directory: Path, database: str) -> str:
    """Read a prepared volume identity without creating missing directories."""
    identity = (directory / MARKER).read_text().strip()
    if not re.fullmatch(re.escape(database) + r":[0-9a-f]{32}", identity):
        raise ValueError(f"Invalid storage identity for {database}")
    return identity


def prepare(directory: Path, database: str) -> None:
    """Explicitly initialize an empty volume root; never adopt unidentified data."""
    directory.mkdir(parents=True, exist_ok=True)
    if not (directory / MARKER).exists():
        if any(directory.iterdir()):
            raise ValueError(f"{database}: unidentified nonempty directory; migrate using the guide")
        with (directory / MARKER).open("x") as marker:
            marker.write(f"{database}:{uuid.uuid4().hex}\n")
    volume_identity(directory, database)
    # Only the volume root changes. Never recursively chmod/chown database files.
    os.chown(directory, -1, os.getgid())
    os.chown(directory / MARKER, -1, os.getgid())
    directory.chmod(0o2770)
    (directory / MARKER).chmod(0o640)


def run(command: list[str]) -> str:
    """Capture command output so failures cannot expose database configuration."""
    return subprocess.run(command, check=True, capture_output=True, text=True).stdout.strip()


def check_host(directory: Path, database: str, group: int) -> None:
    """Check marker identity, write access, and PostgreSQL ownership as the host UID."""
    identity = volume_identity(directory, database)
    uid = os.getuid()
    actual = run([
        "docker", "run", "--rm", "--user", f"{uid}:{uid}", "--group-add", str(group),
        "--mount", f"type=bind,source={directory.resolve()},target=/storage",
        PROBE_IMAGE, "sh", "-ec",
        '''probe=$(mktemp -d /storage/.write-check.XXXXXX)
trap 'rm -f "$probe/write"; rmdir "$probe"' EXIT
touch "$probe/write"
cat /storage/.volume-id
stat -c %u "$probe"
if [ -e "/storage/$1" ]; then
    test -d "/storage/$1"
    stat -c %u "/storage/$1"
else
    echo absent
fi''', "sh", DATABASES[database]["data_directory"],
    ]).splitlines()
    if not actual or actual[0] != identity:
        raise ValueError(f"{database}: Colima/Docker sees a different storage directory")
    if len(actual) != 3:
        raise ValueError(f"{database}: cannot verify PostgreSQL directory ownership")
    if actual[1] != str(uid) or actual[2] not in ("absent", str(uid)):
        raise ValueError(f"{database}: PostgreSQL data must be owned by the host UID {uid}; "
                         "check Colima ownership mapping; existing files were not changed")


def check_node_mount(node: dict, directory: Path, database: str) -> None:
    """Reject absent, read-only, or incorrectly sourced kind mounts."""
    target = DATABASES[database]["node_path"]
    mounts = [mount for mount in node.get("Mounts", []) if mount.get("Destination") == target]
    if len(mounts) != 1:
        raise ValueError(f"{database}: missing kind bind mount; explicit cluster recreation required")
    mount = mounts[0]
    if (mount.get("Type") != "bind" or mount.get("RW") is not True
            or Path(mount.get("Source", "")).resolve() != directory.resolve()):
        raise ValueError(f"{database}: incorrect or read-only kind bind mount")


def check_node(cluster: str, only: str | None = None) -> dict:
    """Verify selected node mounts against host identities before deployment."""
    name = f"{cluster}-control-plane"
    node = json.loads(run(["docker", "inspect", name]))[0]
    for database, settings in DATABASES.items():
        if only and database != only:
            continue
        directory = STORAGE_ROOT / database
        check_node_mount(node, directory, database)
        actual = run(["docker", "exec", name, "cat", f"{settings['node_path']}/{MARKER}"])
        if actual != volume_identity(directory, database):
            raise ValueError(f"{database}: kind does not see the expected host storage")
    return node


def check_destroy(cluster: str) -> None:
    """Show every bound PV and reject unexpected storage for data we promise to keep."""
    node = check_node(cluster)
    expected = {
        "airflow/airflow-dags": "/mnt/airflow-dags",
        "airflow-jobs/garmin-raw-data": "/mnt/garmin-raw-data",
        "airflow/airflow-postgresql-data": DATABASES["airflow"]["node_path"],
        "garmin-analytics/garmin-postgresql-data": DATABASES["garmin-analytics"]["node_path"],
    }
    mounts = {m["Destination"]: Path(m["Source"]).resolve()
              for m in node["Mounts"] if m["Type"] == "bind"}
    for target, directory in (("/mnt/garmin-raw-data", "data/raw/garmin"), ("/mnt/airflow-dags", "airflow/dags")):
        if mounts.get(target) != (ROOT / directory).resolve():
            raise ValueError(f"Cannot verify host mount for {target}")
    volumes = json.loads(run(["kubectl", "--context", f"kind-{cluster}", "get", "pv", "-o", "json"]))
    for volume in volumes["items"]:
        spec = volume["spec"]
        claim = spec.get("claimRef", {})
        name = f"{claim.get('namespace')}/{claim.get('name')}"
        path = spec.get("hostPath", {}).get("path")
        if name in expected and path == expected[name]:
            print(f"{name}: host files retained at {mounts[path]}")
        elif (name in ("airflow/airflow-logs", "garmin-analytics/garmin-chat-models")
              and spec.get("storageClassName") == "standard"
              and path and path.startswith("/var/local-path-provisioner/")):
            print(f"{name}: expect loss of cluster-local files ({path})")
        else:
            raise ValueError(f"Unverified PV {volume['metadata']['name']} ({name}). Back up and review before deletion")


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=["prepare", "check-host", "check", "check-destroy", "identity"])
    parser.add_argument("--cluster", default="garmin-ai-analytics")
    parser.add_argument("--context")
    parser.add_argument("--database", choices=DATABASES)
    args = parser.parse_args()
    if args.context is not None and args.context != f"kind-{args.cluster}":
        parser.error("The Kubernetes context must match the checked kind cluster")
    try:
        if args.action == "check-destroy":
            check_destroy(args.cluster)
            return
        if args.action == "identity":
            if not args.database:
                parser.error("identity requires --database")
            print(volume_identity(STORAGE_ROOT / args.database, args.database))
            return
        if os.getuid() == 0:
            raise ValueError("Run local database storage setup as a non-root host user")
        for database in ([args.database] if args.database else DATABASES):
            directory = STORAGE_ROOT / database
            if args.action == "prepare":
                prepare(directory, database)
            check_host(directory, database, os.getgid())
        if args.action == "check":
            check_node(args.cluster, args.database)
    except ValueError as exception:
        sys.exit(f"{exception}. Operation stopped; see docs/database-storage.md.")
    except (OSError, IndexError, subprocess.CalledProcessError):
        sys.exit(
            "Database storage check failed; PostgreSQL must not start. Check prepared directories, "
            "Colima writable mounts, database UID ownership/permissions, and kind extraMounts. "
            "Existing data/cluster were not replaced. See docs/database-storage.md."
        )
    print("Database storage identities and write permissions verified")


if __name__ == "__main__":
    main()
