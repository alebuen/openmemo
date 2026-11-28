#!/usr/bin/env bash
# Builds the image locally, ships it to the `homeserver` SSH alias and starts it on NPM's network.
set -euo pipefail
cd "$(dirname "$0")"
ssh homeserver "docker network inspect system_default >/dev/null"
platform="linux/$(ssh homeserver uname -m | sed 's/x86_64/amd64/;s/aarch64/arm64/')"
docker build --platform "$platform" -t openmemo-whisper:latest .
docker save openmemo-whisper:latest | gzip > "${TMPDIR:-/tmp}/openmemo-whisper.tar.gz"
ssh homeserver "mkdir -p ~/openmemo-whisper"
scp docker-compose.homeserver.yml env.homeserver "${TMPDIR:-/tmp}/openmemo-whisper.tar.gz" homeserver:openmemo-whisper/
ssh homeserver "cd ~/openmemo-whisper && gunzip -c openmemo-whisper.tar.gz | docker load && rm openmemo-whisper.tar.gz \
  && docker compose -f docker-compose.homeserver.yml up -d && docker image prune -f"
ssh homeserver "tailscale serve --bg --https=8448 http://127.0.0.1:8792" && echo "Ready: https://homeserver.<tailnet>.ts.net:8448/v1/audio/transcriptions"
