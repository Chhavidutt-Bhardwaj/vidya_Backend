#!/usr/bin/env bash
# =============================================================================
# DEV ONLY: drop and recreate the LOCAL Vidya databases.
#
#   ./scripts/dev/reset-local-db.sh            # asks for confirmation
#   ./scripts/dev/reset-local-db.sh --yes      # no prompt
#
# Drops vidya_master and every vidya_tenant_* database on the local server, then
# creates an empty vidya_master. On the next start with SPRING_PROFILES_ACTIVE=dev:
#   1. master Flyway recreates the schema and the V18/V22 seed data;
#   2. db/seed/dev/R__dev_school_logins_and_tenants.sql adds the school logins;
#   3. DevTenantAutoProvisioner creates a tenant DB for every ACTIVE school.
#
# Refuses to run against anything but localhost / 127.0.0.1.
# =============================================================================
set -euo pipefail

PGHOST="${PGHOST:-localhost}"
PGPORT="${PGPORT:-5432}"
PGUSER="${PROVISION_DB_ADMIN_USER:-postgres}"
export PGPASSWORD="${PROVISION_DB_ADMIN_PASS:-0001}"
MASTER_DB="vidya_master"

case "$PGHOST" in
  localhost|127.0.0.1|::1) ;;
  *) echo "Refusing to reset databases on non-local host '$PGHOST'." >&2; exit 1 ;;
esac

psql_admin() { psql -h "$PGHOST" -p "$PGPORT" -U "$PGUSER" -d postgres -v ON_ERROR_STOP=1 "$@"; }

TENANT_DBS=$(psql_admin -tAc "SELECT datname FROM pg_database WHERE datname LIKE 'vidya\_tenant\_%'")

echo "Server: $PGHOST:$PGPORT (user $PGUSER)"
echo "Will DROP: $MASTER_DB ${TENANT_DBS//$'\n'/ }"
if [[ "${1:-}" != "--yes" ]]; then
  read -r -p "Type 'reset' to continue: " answer
  [[ "$answer" == "reset" ]] || { echo "Cancelled."; exit 1; }
fi

for db in $MASTER_DB $TENANT_DBS; do
  echo "Dropping $db"
  psql_admin -qc "DROP DATABASE IF EXISTS \"$db\" WITH (FORCE)"
done

echo "Creating empty $MASTER_DB"
psql_admin -qc "CREATE DATABASE \"$MASTER_DB\""

# Redis caches the tenant registry (TenantRegistryServiceImpl.CACHE_KEY_PREFIX). Clear only those keys;
# the local Redis may hold other applications' data.
if command -v redis-cli >/dev/null 2>&1; then
  REDIS=(redis-cli -h "${REDIS_HOST:-localhost}" -p "${REDIS_PORT:-6379}")
  "${REDIS[@]}" --scan --pattern 'vidya:tenant:code:*' 2>/dev/null | while read -r key; do
    "${REDIS[@]}" del "$key" >/dev/null
  done || true
fi

cat <<EOF

Done. Start the app with the dev profile:
  SPRING_PROFILES_ACTIVE=dev ./mvnw spring-boot:run

Dev school logins (POST /api/v1/auth/login):
  admin@delhiheritage.edu.in      / SchoolAdmin@123   (SCHOOL_ADMIN)
  principal@delhiheritage.edu.in  / Principal@123     (PRINCIPAL)
EOF
