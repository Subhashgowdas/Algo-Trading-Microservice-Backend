#!/usr/bin/env bash
# Backs up every AlgoTrade database (pg_dump, custom format), each file complete or not there at all.
#
# Usage: scripts/db-backup.sh [directory]      (default: ./backups)
#   PGHOST PGPORT PGUSER PGPASSWORD   as for psql (or ~/.pgpass)
#   DATABASES           default: the five AlgoTrade databases; one that does not exist is an error
#   BACKUP_KEEP_DAYS    older backups in the directory are deleted (default 14)
#   BACKUP_S3_URI       also copied there, e.g. s3://my-bucket/algotrade (needs the aws CLI)
#
# Nightly on the server (after the MCX close), as a user that may read the databases:
#   30 0 * * *  cd /opt/algotrade && scripts/db-backup.sh /var/backups/algotrade >> /var/log/algotrade-backup.log 2>&1
# Check that a backup restores with scripts/db-restore-check.sh.
set -euo pipefail

OUT="${1:-backups}"
DATABASES="${DATABASES:-algotrade_auth_db algotrade_broker_db algotrade_order_db algotrade_market_db algotrade_notification_db}"
KEEP="${BACKUP_KEEP_DAYS:-14}"
STAMP="$(date +%Y%m%d-%H%M%S)"

mkdir -p "$OUT"
umask 077   # the files hold account data: readable by their owner only

for db in $DATABASES; do
  file="$OUT/${db}_$STAMP.dump"
  trap 'rm -f "$file.part"' EXIT
  pg_dump --format=custom --no-owner --file="$file.part" "$db"
  pg_restore --list "$file.part" > /dev/null   # readable to its end
  mv "$file.part" "$file"
  echo "$(date '+%F %T') $db -> $file ($(wc -c < "$file" | tr -d ' ') bytes)"
  if [[ -n "${BACKUP_S3_URI:-}" ]]; then
    aws s3 cp --only-show-errors "$file" "${BACKUP_S3_URI%/}/$(basename "$file")"
  fi
  find "$OUT" -maxdepth 1 -name "${db}_*.dump" -mtime "+$KEEP" -delete
done
