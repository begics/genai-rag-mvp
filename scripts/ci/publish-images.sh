#!/bin/sh
# Publishes the application images from CI to the GitHub container registry, for the release script to deploy.
#
#   publish-images.sh candidate   pushes the images this job built and tested, tagged ci-<commit>
#   publish-images.sh release     gives those same images the tag <commit>, once every CI job has passed
#
# So an image tagged <commit> is the tested one, never a second build. Needs GITHUB_REPOSITORY, GITHUB_SHA,
# GITHUB_ACTOR and GITHUB_TOKEN. The images are built from a checkout of this repository and contain no settings.
set -eu

prefix="ghcr.io/$(printf %s "$GITHUB_REPOSITORY" | tr '[:upper:]' '[:lower:]')"
printf %s "$GITHUB_TOKEN" | docker login ghcr.io --username "$GITHUB_ACTOR" --password-stdin > /dev/null
trap 'docker logout ghcr.io > /dev/null' EXIT

grep -v '^#' "$(dirname "$0")/images.txt" | while read -r service variable local; do
  case "${1:-}" in
    candidate)
      docker tag "$local" "$prefix/$service:ci-$GITHUB_SHA"
      docker push --quiet "$prefix/$service:ci-$GITHUB_SHA" ;;
    release)
      docker buildx imagetools create --tag "$prefix/$service:$GITHUB_SHA" "$prefix/$service:ci-$GITHUB_SHA"
      echo "$variable=$prefix/$service:$GITHUB_SHA" ;;
    *) echo "Usage: $0 candidate|release" >&2; exit 2 ;;
  esac
done
