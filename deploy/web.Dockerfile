# syntax=docker/dockerfile:1
# ============================================================================
# AAALife 前端 + 网关镜像（多阶段）：
#   stage build : node:22-alpine → npm ci + npm run build → /app/dist
#   stage final : caddy:2-alpine → dist 放 /srv，Caddyfile 烘焙到 /etc/caddy/Caddyfile
#
# 构建上下文必须是仓库根目录（compose: context: .., dockerfile: deploy/web.Dockerfile）：
#   docker build -f deploy/web.Dockerfile -t aaalife-web:local .
#
# 注意：
#   * 不 COPY frontend/.npmrc（本机指向 Windows 缓存路径）与 frontend/.env*；
#   * 上传目录不进入镜像；/uploads/* 由 Caddyfile 显式 404，媒体只能经后端鉴权接口访问；
#   * 站点域名/ACME 邮箱由 compose environment 注入，Caddyfile 用 {$SITE_ADDRESS} 占位。
# ============================================================================

FROM node:22-alpine AS build

WORKDIR /app

# 先只复制依赖清单以复用 npm 缓存层；npm ci 严格按 package-lock.json 安装。
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci --no-audit --no-fund

COPY frontend/ ./
RUN npm run build && test -f dist/index.html

FROM caddy:2-alpine AS runtime

# 静态站点（仅前端构建产物；不含 uploads、不含 .env）
COPY --from=build /app/dist /srv
# Caddyfile 与代码同版本发布（不在运行时挂载宿主文件，避免版本漂移）
COPY deploy/Caddyfile /etc/caddy/Caddyfile

EXPOSE 80 443 443/udp

# 健康状态由 deploy/verify.sh 的 HTTP 校验确认（Caddy 自身无独立 healthcheck）。
# Caddy 官方镜像默认以 root 运行以绑定 80/443；/data、/config 绑定 deploy/data/caddy。
