#!/bin/bash
# Only the dedicated rehearsal resources are provisioned here. Never uses the main .env.
set -euo pipefail
cd /opt/activity
umask 077
for p in race-runtime race-runtime/secrets race-state; do
  [[ ! -L "$p" ]]
done
install -d -m 700 -o root -g root race-runtime race-runtime/secrets
install -d -m 700 -o 10001 -g 10001 race-state
for f in mysql-root spring.datasource.password app.initial-password; do
  path="race-runtime/secrets/$f"
  [[ ! -L "$path" ]]
  if [[ ! -s "$path" ]]; then
    if docker volume inspect activity_race-demo-data >/dev/null 2>&1; then
      echo 'Existing rehearsal DB volume has missing credentials; nothing was reset.' >&2
      exit 1
    fi
    [[ ! -e "$path" ]] || { echo 'Empty rehearsal credential file; refusing overwrite.' >&2; exit 1; }
    temp=$(mktemp "race-runtime/secrets/.new-XXXXXX")
    openssl rand -hex 24 > "$temp"
    chmod 444 "$temp"
    mv -T "$temp" "$path"
  fi
  test -f "$path"
done
