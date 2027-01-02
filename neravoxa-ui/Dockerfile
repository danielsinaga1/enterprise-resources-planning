# ========== BUILD STAGE ==========
# Node 24 LTS (Node 20 reached end of life in April 2026; Vite 7 needs Node 20.19+ / 22.12+).
FROM node:24-alpine AS builder
WORKDIR /app

COPY package.json package-lock.json ./
RUN npm ci

COPY . .
# Build with empty API base URLs so the bundle uses same-origin relative requests;
# nginx proxies /api and /uploads to the gateway. Optional keys can be injected
# at build time via --build-arg if ever needed.
ARG VITE_API_URL=""
ENV VITE_API_URL=$VITE_API_URL
RUN npm run build

# ========== RUN STAGE ==========
# Current nginx stable branch (1.27 and 1.28 no longer receive updates).
FROM nginx:1.30-alpine
ENV TZ=Asia/Jakarta

COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=builder /app/dist /usr/share/nginx/html

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=5 \
  CMD wget -qO- http://127.0.0.1/ >/dev/null 2>&1 || exit 1

EXPOSE 80
