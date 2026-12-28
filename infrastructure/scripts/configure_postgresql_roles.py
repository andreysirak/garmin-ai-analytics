"""Apply grants and initialize unset role passwords without rotating existing passwords."""

import argparse
import os
import subprocess
import sys
from pathlib import Path

from database_credentials import checked_secrets
from local_credentials import CHAT_PASSWORD, DEFAULT_FILE, ROLE_PASSWORDS, load, value

CHAT_SQL = Path(__file__).resolve().parents[2] / "garmin-chat/sql"
SERVICE = "garmin-postgresql.garmin-analytics.svc.cluster.local"
ROLES_SQL = Path(__file__).resolve().parents[1] / "postgresql/roles.sql"
ADMIN_COMMAND = (
    'export PGPASSWORD="$(cat "$POSTGRES_PASSWORD_FILE")"; '
    'exec psql -X -w -h garmin-postgresql.garmin-analytics.svc.cluster.local '
    '-U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 "$@"'
)


def psql(context: str, arguments: list[str], contents: str = "", admin: bool = True):
    """Use stdin without a TTY; capture prompts/errors and never put passwords in arguments."""
    command = ["kubectl", "--context", context, "-n", "garmin-analytics", "exec", "-i",
               "statefulset/garmin-postgresql", "-c", "postgresql", "--"]
    if admin:
        command.extend(["sh", "-ec", ADMIN_COMMAND, "sh", *arguments])
    else:
        command.extend(["env", "-u", "PGPASSWORD", "PGPASSFILE=/dev/null", "psql", "-X",
                        "-h", SERVICE, "-d", "garmin_analytics", *arguments])
    return subprocess.run(command, input=contents, capture_output=True, text=True, timeout=60)


def existing_passwords(context: str) -> set[str]:
    """Query only role names with passwords, never their stored verifiers."""
    result = psql(context, ["-At", "-c", "SELECT rolname FROM pg_authid WHERE rolname IN "
                           "('garmin_schema_manager', 'garmin_loader', 'garmin_chat_app') AND rolpassword IS NOT NULL"])
    if result.returncode:
        raise ValueError("Cannot inspect analytics roles using the configured bootstrap account")
    return set(result.stdout.splitlines())


def check_password(context: str, role: str, password: str) -> None:
    """Authenticate through the Service, rejecting passwordless/trust configurations."""
    entry = CHAT_PASSWORD if role == "garmin_chat_app" else ROLE_PASSWORDS[role]
    query = ["-U", role, "-At", "-c", "SELECT 1"]
    if psql(context, ["-w", *query], admin=False).returncode == 0:
        raise ValueError(f"{entry}: database must require password authentication")
    if psql(context, ["-W", *query], password + "\n", admin=False).returncode:
        raise ValueError(f"{entry}: conflicts with the existing PostgreSQL login; "
                         "deployment never rotates passwords")


def chat_setup(context: str, profile: int) -> str:
    """Check a validated bigint after analytics is ready, before changing any grants."""
    result = psql(context, ["-At"], f"""
        SELECT EXISTS (SELECT FROM staging.stg_garmin_daily_summary_v2 WHERE user_profile_id = {profile})
            OR EXISTS (SELECT FROM staging.stg_garmin_sleep WHERE user_profile_id = {profile});
    """)
    if result.returncode or result.stdout.strip() != "t":
        raise ValueError("Check both staging tables and chat.profile_id. Load Garmin records or use "
                         "make chat-sample-data on a fresh synthetic database (docs/getting-started.md)")
    # Resolve the relative include locally because psql reads stdin in the Pod.
    return (CHAT_SQL / "create-app.sql").read_text().replace(
        r"\ir 001-chat.sql", (CHAT_SQL / "001-chat.sql").read_text())


def configure(context: str, credentials: dict, chat: bool = False) -> None:
    """Validate every existing password before grants or password initialization."""
    if checked_secrets(context, credentials, "chat" if chat else "analytics"):
        raise ValueError("Missing database Secret. Run make kuber")
    passwords = {"garmin_chat_app": CHAT_PASSWORD} if chat else ROLE_PASSWORDS
    sql = chat_setup(context, credentials["chat"]["profile_id"]) if chat else ROLES_SQL.read_text()
    existing = existing_passwords(context)
    for role, entry in passwords.items():
        if role in existing:
            check_password(context, role, value(credentials, entry))
    result = psql(context, [], sql)
    if result.returncode:
        raise ValueError("Role/grant setup failed; check privileges and schema (docs/postgresql.md)")
    for role, entry in passwords.items():
        if role not in existing:
            password = value(credentials, entry)
            # psql encrypts client-side. No plaintext password appears in SQL or server logs.
            result = psql(context, ["-c", f"\\password {role}"], f"{password}\n{password}\n")
            if result.returncode:
                raise ValueError(f"{entry}: could not initialize the PostgreSQL password")
        check_password(context, role, value(credentials, entry))


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--file", type=Path, default=os.environ.get("CREDENTIALS_FILE", DEFAULT_FILE))
    parser.add_argument("--chat", action="store_true", help="Configure only the Chat login and schema")
    args = parser.parse_args()
    try:
        configure(os.environ.get("KUBE_CONTEXT", "kind-garmin-ai-analytics"),
                  load(args.file, "chat" if args.chat else "analytics"), chat=args.chat)
    except ValueError as exception:
        sys.exit(str(exception))
    except (OSError, subprocess.SubprocessError):
        sys.exit("PostgreSQL role setup failed; credential values were suppressed")
    print("PostgreSQL roles configured; existing passwords preserved")


if __name__ == "__main__":
    main()
