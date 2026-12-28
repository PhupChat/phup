# O contexto é a raiz do repositório, porque o servidor usa a mesma criptografia do app:
# docker build -f server/Dockerfile .
FROM node:22-slim AS painel
WORKDIR /admin
COPY server/admin/package.json server/admin/package-lock.json ./
RUN npm ci
COPY server/admin .
RUN npm run build

FROM node:22-slim AS navegador
WORKDIR /navegador
COPY server/browser/package.json server/browser/package-lock.json ./
RUN npm ci
COPY server/browser .
RUN npm run build

FROM rust:1-slim-bookworm AS build
WORKDIR /app
COPY crypto crypto
COPY server server
RUN cargo build --release --locked --manifest-path server/Cargo.toml

FROM gcr.io/distroless/cc-debian12:nonroot
COPY --from=build /app/server/target/release/phup-server /phup-server
COPY --from=painel /admin/dist /admin
COPY --from=navegador /navegador/dist /web
EXPOSE 8080
CMD ["/phup-server"]
