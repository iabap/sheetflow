ARG NODE_IMAGE=docker.io/library/node:22.22.3-bookworm-slim@sha256:e21fc383b50d5347dc7a9f1cae45b8f4e2f0d39f7ade28e4eef7d2934522b752
ARG MAVEN_IMAGE=docker.io/library/maven:3.9.16-eclipse-temurin-17@sha256:1a352420f7aba21f5ad08df31bab55f74c013fb491f1ae8ab1dd7ff9ed698584
ARG JAVA_IMAGE=docker.io/library/eclipse-temurin:17.0.20_8-jre-noble@sha256:39d618b8fda3408cfe792db2b666c0e3db8ea4ae263ab4d0c3805933e5355f45

FROM ${NODE_IMAGE} AS frontend-build
WORKDIR /build/frontend
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY mcp/sheetflow-mcp.mjs /build/mcp/
COPY mcp/skills/sheetflow/SKILL.md /build/mcp/skills/sheetflow/
COPY frontend/ ./
RUN npm run build && test -s dist/index.html

FROM ${MAVEN_IMAGE} AS backend-build
WORKDIR /build/backend
COPY backend/pom.xml ./
COPY backend/src/ ./src/
COPY --from=frontend-build /build/frontend/dist/ ./src/main/resources/static/
RUN mvn -B -ntp -DskipTests package && test -s target/sheetflow.jar

FROM ${JAVA_IMAGE} AS runtime
WORKDIR /app
RUN groupadd --gid 10001 sheetflow \
    && useradd --uid 10001 --gid 10001 --home-dir /app --no-create-home --shell /usr/sbin/nologin sheetflow \
    && mkdir -p /data /logs /app/config \
    && chown 10001:10001 /data /logs
COPY --from=backend-build /build/backend/target/sheetflow.jar /app/sheetflow.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/sheetflow.jar"]
