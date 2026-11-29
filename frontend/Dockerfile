# syntax=docker/dockerfile:1.7
FROM node:24.15.0-bookworm-slim@sha256:4e6b70dd6cbfc88c8157ba19aa3d9f9cce6ba4703576d55459e45efcbc9c5f5d AS build
WORKDIR /src
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY . .
ARG BIZAGENT_RELEASE
RUN test -n "$BIZAGENT_RELEASE" && VITE_BIZAGENT_RELEASE="$BIZAGENT_RELEASE" npm run build

FROM nginx:1.28.2-alpine@sha256:5b4900b042ccfa8b0a73df622c3a60f2322faeb2be800cbee5aa7b44d241649e AS runtime
ARG BIZAGENT_RELEASE
RUN test -n "$BIZAGENT_RELEASE"
ENV BIZAGENT_RELEASE=$BIZAGENT_RELEASE NGINX_ENVSUBST_FILTER=^BIZAGENT_RELEASE$
COPY nginx/default.conf.template /etc/nginx/templates/default.conf.template
COPY nginx/security-headers.inc /etc/nginx/security-headers.inc
COPY nginx/gateway-error.html /usr/share/nginx/html/gateway-error.html
COPY --from=build /src/dist/ /usr/share/nginx/html/
