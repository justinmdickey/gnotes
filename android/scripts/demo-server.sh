#!/usr/bin/env bash
# A throwaway gnotes server with demo data on the build host, for fixtures and emulator checks. Never a real server.
#   BUILD_HOST=user@host SERVER_DIR=gnotes-server-src scripts/demo-server.sh start|stop|seed
# Needs on the build host: the repo checkout at ~/$SERVER_DIR with web/dist built, and a Docker volume holding a debug
# gnotes-server binary at /target/debug/gnotes-server (cargo build -p gnotes-server in a rust container with CARGO_TARGET_DIR=/target).
# The server listens on the host's loopback port $PORT; an emulator started with host networking reaches it as 10.0.2.2:$PORT.
set -euo pipefail
: "${BUILD_HOST:?set BUILD_HOST=user@build-host}"
SERVER_DIR=${SERVER_DIR:-gnotes-server-src}; PORT=${PORT:-18480}; NAME=${NAME:-gnotes-demo-server}
TARGET_VOLUME=${TARGET_VOLUME:-gnotes-demo-target}; PASSWORD=${DEMO_PASSWORD:-demo-password}
case "${1:-}" in
  start)
    ssh "$BUILD_HOST" bash -s <<REMOTE
set -e
docker rm -f $NAME >/dev/null 2>&1 || true
docker volume rm ${NAME}-data >/dev/null 2>&1 || true
docker volume create ${NAME}-data >/dev/null
RUN="docker run --rm -v \$HOME/$SERVER_DIR:/src -v $TARGET_VOLUME:/target -v ${NAME}-data:/data -e GNOTES_DATA_DIR=/data -e GNOTES_WEB_DIR=/src/web/dist -e GNOTES_PASSWORD=$PASSWORD --network host rust:1.97-slim"
\$RUN /target/debug/gnotes-server create-user demo --admin
docker run -d --name $NAME -v \$HOME/$SERVER_DIR:/src -v $TARGET_VOLUME:/target -v ${NAME}-data:/data -e GNOTES_DATA_DIR=/data -e GNOTES_WEB_DIR=/src/web/dist -e GNOTES_BIND=127.0.0.1:$PORT --network host rust:1.97-slim /target/debug/gnotes-server >/dev/null
for i in \$(seq 1 30); do curl -fs http://127.0.0.1:$PORT/api/health >/dev/null && break; sleep 1; done
curl -fs http://127.0.0.1:$PORT/api/health
REMOTE
    ;;
  seed)
    ssh "$BUILD_HOST" bash -s <<REMOTE
set -e
B=http://127.0.0.1:$PORT
J=\$(mktemp); trap 'rm -f \$J' EXIT
curl -fs -c \$J -H 'Content-Type: application/json' -d '{"username":"demo","password":"$PASSWORD"}' \$B/api/auth/login >/dev/null
KEY=\$(curl -fs -b \$J -H 'Content-Type: application/json' -d '{"name":"seed","scope":"write"}' \$B/api/me/keys | python3 -c 'import json,sys; print(json.load(sys.stdin)["token"])')
v1() { curl -fs -H "Authorization: Bearer \$KEY" -H 'Content-Type: application/json' "\$@"; }
id() { python3 -c 'import json,sys; print(json.load(sys.stdin)["id"])'; }
python3 - "\$B" "\$KEY" <<'PY'
import json, sys, urllib.request, datetime
base, key = sys.argv[1], sys.argv[2]
def call(method, path, body=None):
    req = urllib.request.Request(base + path, method=method, data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Authorization": "Bearer " + key, "Content-Type": "application/json"})
    return json.load(urllib.request.urlopen(req))
today = datetime.date.today()
def d(n): return (today + datetime.timedelta(days=n)).isoformat()
home = call("POST", "/api/v1/notebooks", {"name": "Home"})["id"]
kitchen = call("POST", "/api/v1/notebooks", {"name": "Kitchen", "parent_id": home})["id"]
garage = call("POST", "/api/v1/notebooks", {"name": "Garage", "parent_id": home})["id"]
personal = call("POST", "/api/v1/notebooks", {"name": "Personal"})["id"]
note = lambda nb, text: call("POST", "/api/v1/notes", {"notebook_id": nb, "text": text})
note(None, "# Welcome to Gnotes\n\nThis note lives at the top level. Link to [[Pantry]] or tag it #welcome.\n\n- [ ] Try the **format bar**\n- [x] Sign in")
note(kitchen, "# Pantry\n\nStaples to keep stocked.\n\n- [ ] Rice\n- [ ] Olive oil\n- [x] Salt #groceries")
note(kitchen, "# Groceries\n\n- [ ] Milk\n- [ ] Eggs @%s\n- [ ] Bread" % d(0))
note(garage, "# Garage\n\n- [ ] Call the plumber @%s 14:30\n- [ ] Sort the shelves @%s\n- [ ] Change the oil @%s every week\n- [ ] Clear the bench" % (d(0), d(-2), d(3)))
note(personal, "# Reading list\n\nBooks to read next.\n\n- [ ] The Dispossessed @%s\n- [ ] Piranesi" % d(10))
note(personal, "# Snippets\n\n\`\`\`sh\nls -la\n\`\`\`\n\nSee [[Welcome to Gnotes]] and #snippets.")
call("POST", "/api/v1/tasks", {"text": "Water the plants", "due": d(1), "time": "09:00"})
PY
curl -fs -b \$J \$B/api/tree | head -c 300; echo
REMOTE
    ;;
  stop)
    ssh "$BUILD_HOST" bash -s <<REMOTE
docker rm -f $NAME >/dev/null 2>&1 || true
docker volume rm ${NAME}-data >/dev/null 2>&1 || true
REMOTE
    ;;
  *) echo "usage: $0 start|seed|stop"; exit 2;;
esac
