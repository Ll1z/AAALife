# syntax=docker/dockerfile:1
# ============================================================================
# AAALife 后端镜像（多阶段）：
#   stage build   : maven:3.9-eclipse-temurin-17 → mvn -DskipTests package
#   stage runtime : eclipse-temurin:17-jre-jammy → 仅 JRE + jar，非 root（UID 10001）
#
# 构建上下文必须是仓库根目录（compose: context: .., dockerfile: deploy/backend.Dockerfile）：
#   docker build -f deploy/backend.Dockerfile -t aaalife-backend:local .
#
# 注意：
#   * 不 COPY backend/.mvn（本机 maven.config 指向 Windows F: 盘，Linux 构建不可用）；
#   * 不 COPY .env / 任何密钥；运行期配置全部由 compose 的 environment 注入；
#   * 依赖缓存挂载（--mount=type=cache）需要 BuildKit（Docker 23+ / Compose v2 默认开启）。
# ============================================================================

FROM maven:3.9-eclipse-temurin-17 AS build

WORKDIR /build

# pom 与源码分开复制，便于源码变更时复用依赖层；只复制构建所需内容。
COPY backend/pom.xml ./pom.xml
COPY backend/src ./src

RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -DskipTests package \
 && test -f target/aaalife-backend.jar

FROM eclipse-temurin:17-jre-jammy AS runtime

ENV TZ=Asia/Shanghai \
    LANG=C.UTF-8 \
    APP_HOME=/app \
    JAVA_OPTS="-XX:MaxRAMPercentage=70.0 -XX:+UseG1GC -Dfile.encoding=UTF-8 -Duser.timezone=Asia/Shanghai"

# curl 仅用于 compose healthcheck；tzdata 保证日志/时区正确。
# 固定 UID/GID 10001：deploy/data/{uploads,multipart-tmp,logs} 由 up.sh chown 给该用户。
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl tzdata \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --gid 10001 aaalife \
 && useradd --uid 10001 --gid 10001 --home-dir /app --shell /usr/sbin/nologin --no-create-home aaalife \
 && mkdir -p /app /data/uploads /data/multipart-tmp /data/logs \
 && chown -R 10001:10001 /app /data

WORKDIR /app
COPY --from=build --chown=10001:10001 /build/target/aaalife-backend.jar /app/aaalife-backend.jar

USER 10001:10001
EXPOSE 8080

# 健康检查在 docker-compose.yml 中定义（curl http://127.0.0.1:8080/api/meta/upload-rules）。
# 启动参数：允许通过 JAVA_OPTS 调 JVM 内存（如 2GB 小内存机可设 -Xmx768m）。
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/aaalife-backend.jar"]
