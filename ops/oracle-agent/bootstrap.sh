#!/bin/bash
set -euo pipefail
cd /opt/peerphotos-agent
id peerphotos-agent >/dev/null 2>&1 || useradd --system --create-home --home-dir /var/lib/peerphotos-agent --shell /usr/sbin/nologin peerphotos-agent
install -d -m 0700 /etc/peerphotos-agent
systemctl enable --now docker
if ! docker container inspect peerphotos-model >/dev/null 2>&1; then
  docker run -d --name peerphotos-model --restart unless-stopped --memory 9g --cpus 2 \
    --log-opt max-size=10m --log-opt max-file=3 \
    -p 127.0.0.1:11434:11434 -v peerphotos-models:/root/.ollama \
    -e OLLAMA_NO_CLOUD=1 -e OLLAMA_NUM_PARALLEL=1 ollama/ollama:0.40.24
fi
docker start peerphotos-model >/dev/null
for attempt in {1..30}; do
  if docker exec peerphotos-model ollama list >/dev/null 2>&1; then break; fi
  sleep 2
done
docker exec peerphotos-model ollama pull qwen2.5-coder:7b
install -m 0644 peerphotos-agent.{service,timer} /etc/systemd/system/
systemctl daemon-reload
systemctl enable --now peerphotos-agent.timer
