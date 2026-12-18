# Single-service image: React build + Spring Boot + nginx in one container.
# Used by docker compose locally and by Render in production (nginx listens
# on $PORT and proxies /api, /ws to the backend on 127.0.0.1:8084), so the
# frontend and API share one origin and the SameSite=Lax auth cookie works.

FROM node:22-alpine AS frontend-build
WORKDIR /frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend ./
RUN npm run build

FROM maven:3.9-eclipse-temurin-21 AS backend-build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B -Dmaven.test.skip=true package

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN apt-get update \
 && apt-get install -y --no-install-recommends nginx gettext-base \
 && rm -rf /var/lib/apt/lists/* \
 && useradd -r -u 10001 app \
 && mkdir -p /usr/share/nginx/html \
 && chown -R app:app /app /usr/share/nginx/html /var/log/nginx /var/lib/nginx
COPY --from=backend-build /app/target/realtime-chat-1.0.0.jar app.jar
COPY --from=frontend-build /frontend/dist /usr/share/nginx/html
COPY deploy/nginx.conf.template /etc/nginx/nginx.conf.template
COPY deploy/entrypoint.sh /entrypoint.sh
RUN chmod +x /entrypoint.sh
USER app
EXPOSE 8080
ENTRYPOINT ["/entrypoint.sh"]
