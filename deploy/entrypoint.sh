#!/bin/bash
# Runs Spring Boot (fixed internal port 8084) and nginx (listens on $PORT,
# set by Render; 8080 under docker compose) in one container.
set -u

export PORT="${PORT:-8080}"
envsubst '${PORT}' < /etc/nginx/nginx.conf.template > /tmp/nginx.conf

PORT=8084 java -jar /app/app.jar &
JAVA_PID=$!

nginx -c /tmp/nginx.conf -g 'daemon off;' &
NGINX_PID=$!

trap 'kill -TERM "$JAVA_PID" "$NGINX_PID" 2>/dev/null' TERM INT

# Exit as soon as either process dies so the platform restarts the service.
wait -n "$JAVA_PID" "$NGINX_PID"
STATUS=$?
kill -TERM "$JAVA_PID" "$NGINX_PID" 2>/dev/null
wait "$JAVA_PID" "$NGINX_PID" 2>/dev/null
exit "$STATUS"
