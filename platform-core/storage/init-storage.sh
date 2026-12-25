#!/bin/sh
# Prepares RustFS: creates the bucket, and one storage account per service with only the rights it needs. Safe to run
# again. The accounts' secrets are generated here and written to one volume per service, which that service reads at
# start (Spring config tree); the root key stays in this container. A lost volume gets a new secret.
set -eu
umask 077
export HOME=/tmp
server=${S3_ENDPOINT:-http://rustfs:9000}
bucket=${S3_BUCKET:?set S3_BUCKET}
output=${EXTRACTOR_OUTPUT_PREFIX:-extracted/}
output=${output%/}

rc="rc --no-color --quiet"
tries=0
until $rc alias set root "$server" "$S3_ACCESS_KEY" "$S3_SECRET_KEY" > /dev/null 2>&1 && $rc ls root/ > /dev/null 2>&1; do
  tries=$((tries + 1))
  [ "$tries" -lt 60 ] || { echo "RustFS did not accept the root key at $server" >&2; exit 1; }
  sleep 2
done
$rc mb --ignore-existing "root/$bucket"

# account <service> <policy statements>
account() {
  folder=/accounts/$1
  if [ ! -s "$folder/app.s3.secret-key" ]; then
    od -An -N24 -tx1 /dev/urandom | tr -d ' \n' > "$folder/app.s3.secret-key"
  fi
  printf %s "$1" > "$folder/app.s3.access-key"
  # Each volume is mounted in one service only, which runs as another user.
  chmod 755 "$folder"
  chmod 444 "$folder/app.s3.secret-key" "$folder/app.s3.access-key"
  printf '{"Version":"2012-10-17","Statement":[%s]}' "$2" > "/tmp/$1.json"
  $rc admin user add root/ "$1" "$(cat "$folder/app.s3.secret-key")" > /dev/null
  $rc admin policy create root/ "$1" "/tmp/$1.json" > /dev/null
  $rc admin policy attach root/ "$1" --user "$1" > /dev/null
  echo "Storage account $1 is ready"
}

objects="arn:aws:s3:::$bucket/*"
account rag-service "
  {\"Effect\":\"Allow\",\"Action\":[\"s3:ListBucket\"],\"Resource\":[\"arn:aws:s3:::$bucket\"]},
  {\"Effect\":\"Allow\",\"Action\":[\"s3:GetObject\",\"s3:PutObject\",\"s3:DeleteObject\"],\"Resource\":[\"$objects\"]}"
# The extractor parses untrusted files: it reads an object it is told about, writes only its own output, and can
# neither list nor delete.
account extractor-service "
  {\"Effect\":\"Allow\",\"Action\":[\"s3:GetObject\"],\"Resource\":[\"$objects\"]},
  {\"Effect\":\"Allow\",\"Action\":[\"s3:PutObject\"],\"Resource\":[\"arn:aws:s3:::$bucket/$output/*\"]}"
