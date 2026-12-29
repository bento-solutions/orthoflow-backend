#!/usr/bin/env bash
# OrthoFlow "parity" deploy (orthoflow.bento212.com), beside production. Since
# 3 Dec 2026 it shows the new-design branch.
#
#   deploy-parity.sh <backend|front> <image-tag>
#     What CI runs on a push to new-design, in the repo of that service: the GitHub
#     runner built the image and streamed it in with `docker load`; this starts it.
#     Only that service is recreated. The other one is pinned to the image it is
#     already running, so a frontend deploy no longer restarts the backend (two
#     minutes without an API) and neither can roll the other back.
#
#   deploy-parity.sh
#     By hand: pulls both repos, builds both images on the box and starts them.
#     Slow, avoid at busy hours: this VPS (1 vCPU, 4 GB, shared with production and
#     the CRM) cannot build Maven and Angular without starving them.
#
# Layout mirrors production (see docker-compose.parity.yml for what is kept
# apart): this checkout is the backend repo, with the frontend repo cloned into
# ./frontend. Each image is tagged with the commit of its own repo.
#
# Never touches production: a different compose project, containers, volumes,
# network, Traefik routers and image names. It does not prune images host-wide.
set -euo pipefail

APP_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
COMPOSE_FILE=docker-compose.parity.yml
PROJECT=orthoflow-parity

cd "$APP_DIR"

# Refuse to run from a checkout that is not the parity one: the project name is
# what keeps the volumes apart from production's.
if [ "$(basename "$APP_DIR")" != "$PROJECT" ]; then
  echo "ERROR: run this from a checkout named '$PROJECT' (this is '$(basename "$APP_DIR")')" >&2
  exit 2
fi
[ -f .env ] || { echo "ERROR: $APP_DIR/.env is missing (DB_PASSWORD and JWT_SECRET are required)" >&2; exit 2; }

dc() { docker compose -p "$PROJECT" -f "$COMPOSE_FILE" "$@"; }

# Both repos are PUBLIC, so fetches need no credentials. Same flags as deploy.sh:
# HTTP/1.1 dodges the HTTP/2 401 on anonymous upload-pack with git 2.43, and the
# cleared helper/extraheader ignore any stale cached token. Do NOT reuse this if
# a repo is ever made private.
git_pub() {
  GIT_TERMINAL_PROMPT=0 git \
    -c http.version=HTTP/1.1 \
    -c credential.helper= \
    -c 'http.https://github.com/.extraheader=' \
    "$@"
}

# --ff-only fails loudly rather than clobbering a hand edit on the box.
sync_repo() {
  local dir="$1" branch
  branch="$(git -C "$dir" rev-parse --abbrev-ref HEAD)"
  git_pub -C "$dir" fetch --quiet origin "$branch"
  git_pub -C "$dir" merge --ff-only --quiet "origin/$branch"
  echo "$dir: $branch @ $(git -C "$dir" rev-parse --short=12 HEAD)"
}

# The tag of the image a service is running now; empty when it is not running.
running_tag() {
  local container
  container="$(dc ps -q "$1" 2>/dev/null || true)"
  [ -z "$container" ] || docker inspect -f '{{.Config.Image}}' "$container" | sed 's/.*://'
}

wait_healthy() {
  local service="$1" container status="" restarts deadline=$((SECONDS + 240))
  container="$(dc ps -q "$service")"
  if [ -z "$container" ]; then
    echo "ERROR: could not resolve the '$service' container for project '$PROJECT'" >&2
    dc ps >&2
    exit 1
  fi
  echo "Waiting for $PROJECT/$service ($container) to become healthy..."
  restarts="$(docker inspect -f '{{.RestartCount}}' "$container")"
  # Measured on the clock: Java can need two minutes on this one-core server when it
  # is busy, and giving up sooner reported working deploys as failed.
  while [ "$SECONDS" -lt "$deadline" ]; do
    status="$(docker inspect -f '{{if .State.Health}}{{.State.Health.Status}}{{else}}nohealthcheck{{end}}' "$container" 2>/dev/null || echo missing)"
    # A container that restarts while we wait has crashed: no point waiting out the rest.
    [ "$(docker inspect -f '{{.RestartCount}}' "$container" 2>/dev/null || echo "$restarts")" = "$restarts" ] || status=crashed
    case "$status" in
      healthy|nohealthcheck) echo "$PROJECT/$service up ($status) after ${SECONDS}s"; return 0 ;;
      unhealthy|crashed)
        echo "ERROR: $PROJECT/$service is $status" >&2
        docker logs "$container" --tail 80 >&2
        exit 1
        ;;
    esac
    sleep 1
  done
  echo "ERROR: $PROJECT/$service did not become healthy within 240s (last status: ${status:-unknown})" >&2
  docker logs "$container" --tail 80 >&2
  exit 1
}

if [ $# -gt 0 ]; then
  SERVICE="$1"
  TAG="${2:?usage: deploy-parity.sh [<backend|front> <image-tag>]}"
  PARITY_BACKEND_TAG="$(running_tag backend)"
  PARITY_FRONT_TAG="$(running_tag front)"
  case "$SERVICE" in
    backend) PARITY_BACKEND_TAG="$TAG" ;;
    front)   PARITY_FRONT_TAG="$TAG" ;;
    *) echo "ERROR: service must be 'backend' or 'front', got '$SERVICE'" >&2; exit 2 ;;
  esac
  export PARITY_BACKEND_TAG PARITY_FRONT_TAG
  IMAGE="orthoflow-parity-$SERVICE"
  docker image inspect "$IMAGE:$TAG" >/dev/null 2>&1 || { echo "ERROR: $IMAGE:$TAG is not loaded on this host" >&2; exit 2; }

  if [ "$SERVICE" = backend ]; then
    # The database comes with the backend, so a committed change to it is applied.
    dc up -d --no-build db backend
    wait_healthy db
  else
    dc up -d --no-build --no-deps front
  fi
  wait_healthy "$SERVICE"

  # Keep the running image and the one before it, for a quick rollback.
  docker image ls "$IMAGE" --format '{{.Tag}}' | grep -vx "$TAG" | tail -n +2 \
    | xargs -r -I{} docker image rm "$IMAGE:{}" >/dev/null || true
else
  [ -d frontend/.git ] || { echo "ERROR: ./frontend is not a clone of orthoflow-front" >&2; exit 2; }
  sync_repo .
  sync_repo frontend
  PARITY_BACKEND_TAG="$(git rev-parse --short=12 HEAD)"
  PARITY_FRONT_TAG="$(git -C frontend rev-parse --short=12 HEAD)"
  export PARITY_BACKEND_TAG PARITY_FRONT_TAG
  # One at a time: Maven and the Angular build together would spike memory on a
  # host that also serves production and the CRM.
  dc build backend
  dc build front
  dc up -d
  wait_healthy db
  wait_healthy backend
  wait_healthy front
fi

echo "Parity is up: backend $PARITY_BACKEND_TAG, front $PARITY_FRONT_TAG"
