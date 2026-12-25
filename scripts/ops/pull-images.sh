#!/bin/sh
# Runs on the Docker host of a stack; release-integration-test.sh calls it.
#
#   pull-images.sh <registry prefix> <commit>          pulls the commit's images and writes them, by digest, to
#                                                      images.env in the current folder
#   pull-images.sh --prune <registry prefix> <file>... removes that registry's images that none of the files name
set -eu

if [ "$1" = "--prune" ]; then
  prefix=$2
  shift 2
  keep=$(cat "$@" 2>/dev/null || true)
  [ -n "$keep" ] || { echo "No images to keep were named, so none are removed." >&2; exit 1; }
  docker images --digests --format '{{.Repository}} {{.Tag}} {{.Digest}}' | grep "^$prefix/" | sort -u \
    | while read -r repository tag digest; do
      printf '%s\n' "$keep" | grep -qF "=$repository@$digest" && continue
      if [ "$tag" = "<none>" ]; then image="$repository@$digest"; else image="$repository:$tag"; fi
      docker rmi "$image" < /dev/null > /dev/null && echo "Removed $image" || true
    done
  exit 0
fi

prefix=$1
commit=$2
: > images.env.new
grep -v '^#' scripts/ci/images.txt | while read -r service variable local; do
  docker pull --quiet "$prefix/$service:$commit" < /dev/null > /dev/null
  digest=$(docker inspect -f '{{range .RepoDigests}}{{println .}}{{end}}' "$prefix/$service:$commit" \
    | grep "^$prefix/$service@sha256:" | head -1)
  [ -n "$digest" ] || { echo "No digest for $service" >&2; exit 1; }
  echo "$variable=$digest" >> images.env.new
done
mv images.env.new images.env
cat images.env
