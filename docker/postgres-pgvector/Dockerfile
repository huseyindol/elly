# syntax=docker/dockerfile:1
# =============================================================================
# Elly Postgres + pgvector (Alpine)
# -----------------------------------------------------------------------------
# Mevcut prod imajı `postgres:16-alpine` ile AYNI taban (musl libc) korunur.
# Debian tabanlı `pgvector/pgvector` imajına GEÇMİYORUZ: glibc ↔ musl collation
# farkı mevcut veri dizinindeki text index'lerinin sıralamasını bozabilir.
#
# pgvector kaynaktan, sabit sürüm + SHA-256 doğrulamasıyla derlenir:
#   - OPTFLAGS=""   → -march=native KAPALI. CI makinesinin CPU'suna özel komut
#                     üretilirse sunucuda SIGILL ile çöker (pgvector README).
#   - with_llvm=no  → JIT bitcode üretilmez (clang/llvm sürüm eşleşmesi gerekmez).
# Son aşamaya yalnız derlenmiş eklenti dosyaları kopyalanır; derleme araçları imaja girmez.
#
# TEK KAYNAK: PG_IMAGE ve PGVECTOR_VERSION/SHA256 yalnız burada tanımlanır. CI
# (postgres-pgvector-image.yml) etiketi bu değerlerden üretir:
#   <PG sürümü>-alpine-pgvector<sürüm>  ör. 16.16-alpine-pgvector0.8.7
# Taban imaj etiket + DIGEST ile sabit (tekrar üretilebilir derleme). Güncellerken prod'daki
# sürümü kontrol edin: kubectl exec postgres-tenant1-0 -n elly -- postgres --version
# (major aynı kalmalı; minor geriye gitmemeli).
#
# Yerel derleme:
#   docker build --platform linux/amd64 -t elly-postgres-pgvector:local docker/postgres-pgvector
# =============================================================================
# postgres:16-alpine == postgres:16.16-alpine (2026-12-09'da aynı digest)
ARG PG_IMAGE=postgres:16.16-alpine@sha256:a0aa83bb6b608d6d3471e79745b6be0fd25f09d1ae6a2ad87bb4b0074816ffbf
ARG PGVECTOR_VERSION=0.8.7
ARG PGVECTOR_SHA256=cac0b10c360f05b2d521200105ba3697e773d4cd3731f5a915a7e37ebe0bea85

FROM ${PG_IMAGE} AS build
ARG PGVECTOR_VERSION
ARG PGVECTOR_SHA256
RUN apk add --no-cache --virtual .build-deps build-base \
 && wget -q -O /tmp/pgvector.tar.gz "https://github.com/pgvector/pgvector/archive/refs/tags/v${PGVECTOR_VERSION}.tar.gz" \
 && echo "${PGVECTOR_SHA256}  /tmp/pgvector.tar.gz" | sha256sum -c - \
 && mkdir -p /tmp/pgvector \
 && tar -xzf /tmp/pgvector.tar.gz -C /tmp/pgvector --strip-components=1 \
 && cd /tmp/pgvector \
 && make OPTFLAGS="" with_llvm=no \
 && make install with_llvm=no DESTDIR=/out

FROM ${PG_IMAGE}
ARG PGVECTOR_VERSION
LABEL org.opencontainers.image.title="elly-postgres-pgvector" \
      org.opencontainers.image.description="postgres (alpine) + pgvector ${PGVECTOR_VERSION}" \
      org.opencontainers.image.source="https://github.com/huseyindol/elly"
COPY --from=build /out/usr/local/ /usr/local/
