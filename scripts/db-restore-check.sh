#!/usr/bin/env bash
# Proves that a backup restores: into a new database of its own, compared table by table with the
# live one, then dropped. The live database is only read.
#
# Usage: scripts/db-restore-check.sh <file.dump> [...]
#   PGHOST PGPORT PGUSER PGPASSWORD   as for psql; the user must be allowed to create databases
#
# Fails when the restore reports an error or a table is missing. Row counts are shown side by side:
# they differ only by what was written since the backup.
#
# To restore for real, with the services stopped:
#   createdb algotrade_order_db_restored && pg_restore --exit-on-error --no-owner -d algotrade_order_db_restored <file.dump>
# then point ORDER_DB_URL at it (or rename the databases) and start the services.
set -euo pipefail

[[ $# -gt 0 ]] || { echo "Usage: $0 <file.dump> [...]" >&2; exit 2; }

counts() {   # schema.table|rows, for every table of a database
  psql -X -A -t -d "$1" -c "
    SELECT format('%I.%I', table_schema, table_name) || '|' ||
           (xpath('/row/n/text()', query_to_xml(format('SELECT count(*) AS n FROM %I.%I', table_schema, table_name), false, true, '')))[1]::text
    FROM information_schema.tables
    WHERE table_type = 'BASE TABLE' AND table_schema NOT IN ('pg_catalog', 'information_schema')
    ORDER BY 1" | tr -d '\r'
}

failed=0
for file in "$@"; do
  live="$(basename "$file" | sed -E 's/_[0-9]{8}-[0-9]{6}\.dump$//')"
  check="restore_check_$(date +%s)_$$"
  createdb "$check"
  trap 'dropdb --if-exists "$check"' EXIT
  started=$SECONDS
  pg_restore --exit-on-error --no-owner --dbname="$check" "$file"
  restored="$(counts "$check")"
  now="$(counts "$live")"
  missing="$(comm -13 <(cut -d'|' -f1 <<< "$restored" | sort) <(cut -d'|' -f1 <<< "$now" | sort))"
  changed="$(diff <(echo "$restored") <(echo "$now") | grep '^[<>]' || true)"
  echo "$live: restored in $((SECONDS - started)) s, $(wc -l <<< "$restored" | tr -d ' ') tables, $(awk -F'|' '{n+=$2} END {print n}' <<< "$restored") rows"
  [[ -z "$changed" ]] || { echo "  rows changed since the backup (< backup, > live):"; sed 's/^/    /' <<< "$changed"; }
  if [[ -n "$missing" ]]; then
    echo "  MISSING tables:"; sed 's/^/    /' <<< "$missing"; failed=1
  fi
  dropdb "$check"
  trap - EXIT
done
exit $failed
