#!/bin/sh
set -eu

# Runs init-storage.sh twice against a throwaway RustFS and checks what each service's storage account may and may not
# do, and that a second run keeps the secrets. Needs Docker; uses random keys and removes everything afterwards.
cd "$(cd "$(dirname "$0")/../.." && pwd)"
name="rag-storage-init-$$"
image=$(sed -n 's/^    image: \(rustfs\/rustfs:[^ ]*\)$/\1/p' compose.yaml | head -1)
root_key="root$(od -An -N6 -tx1 /dev/urandom | tr -d ' \n')"
root_secret="p/+=@:$(od -An -N12 -tx1 /dev/urandom | tr -d ' \n')"
cleanup() {
  docker rm -f "$name" >/dev/null 2>&1 || true
  docker network rm "$name" >/dev/null 2>&1 || true
  docker volume rm "$name-rag" "$name-extractor" >/dev/null 2>&1 || true
}
trap cleanup EXIT HUP INT TERM

docker network create "$name" >/dev/null
docker run -d --name "$name" --network "$name" --network-alias rustfs \
  -e RUSTFS_ACCESS_KEY="$root_key" -e RUSTFS_SECRET_KEY="$root_secret" -e RUSTFS_ADDRESS=:9000 "$image" /data >/dev/null

in_client() { # script, with both account volumes and the root key
  docker run --rm --user 0 --network "$name" -v "$name-rag:/accounts/rag-service" \
    -v "$name-extractor:/accounts/extractor-service" \
    -v "$PWD/platform-core/storage/init-storage.sh:/opt/init-storage.sh:ro" \
    -e S3_ACCESS_KEY="$root_key" -e S3_SECRET_KEY="$root_secret" -e S3_BUCKET=rag-documents \
    --entrypoint /bin/sh "$image" -c "$1"
}
in_client 'sh /opt/init-storage.sh && cat /accounts/*/app.s3.secret-key | cksum > /accounts/rag-service/.first'
in_client 'sh /opt/init-storage.sh >/dev/null && cat /accounts/*/app.s3.secret-key | cksum | cmp - /accounts/rag-service/.first' \
  || { echo "A second run changed the secrets" >&2; exit 1; }

in_client '
  export HOME=/tmp
  failed=0
  for service in rag-service extractor-service; do
    rc alias set $service http://rustfs:9000 "$(cat /accounts/$service/app.s3.access-key)" \
      "$(cat /accounts/$service/app.s3.secret-key)" >/dev/null
  done
  may() { "$@" >/dev/null 2>/tmp/error || { echo "should be allowed: $*"; cat /tmp/error; failed=1; }; }
  may_not() { if "$@" >/dev/null 2>&1; then echo "should be refused: $*"; failed=1; fi; }
  b=rag-documents; echo hello > /tmp/file
  may rc cp /tmp/file rag-service/$b/uploads/a.txt
  may rc cat rag-service/$b/uploads/a.txt
  may rc ls rag-service/$b/
  may rc cat extractor-service/$b/uploads/a.txt
  may rc cp /tmp/file extractor-service/$b/extracted/a.txt.md
  may_not rc cp /tmp/file extractor-service/$b/uploads/a.txt
  may_not rc rm extractor-service/$b/uploads/a.txt
  may_not rc ls extractor-service/$b/
  may_not rc admin user list extractor-service/
  may_not rc admin user list rag-service/
  may_not rc mb rag-service/another-bucket
  may_not rc ls rag-service/another-bucket/
  may rc rm rag-service/$b/uploads/a.txt
  may_not rc cat rag-service/$b/uploads/a.txt
  exit $failed' || exit 1
# Replacing a lost or removed secret: the new one works and the old one no longer does.
in_client '
  export HOME=/tmp
  cd /accounts/extractor-service
  rc alias set old http://rustfs:9000 extractor-service "$(cat app.s3.secret-key)" >/dev/null
  rc cp /etc/hostname old/rag-documents/extracted/b.md >/dev/null
  rm app.s3.secret-key
  sh /opt/init-storage.sh >/dev/null
  rc alias set new http://rustfs:9000 extractor-service "$(cat app.s3.secret-key)" >/dev/null
  rc cat new/rag-documents/extracted/b.md >/dev/null
  ! rc cat old/rag-documents/extracted/b.md >/dev/null 2>&1' || { echo "Replacing a secret failed" >&2; exit 1; }
echo "Storage accounts have the rights they need and no more."
