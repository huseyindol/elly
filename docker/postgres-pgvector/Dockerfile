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
# Yerel derleme:
#   docker build --platform linux/amd64 -t elly-postgres-pgvector:16-alpine docker/postgres-pgvector
# =============================================================================
ARG PG_IMAGE=postgres:16-alpine

FROM ${PG_IMAGE} AS build
ARG PGVECTOR_VERSION=0.8.7
ARG PGVECTOR_SHA256=cac0b10c360f05b2d521200105ba3697e773d4cd3731f5a915a7e37ebe0bea85
RUN apk add --no-cache --virtual .build-deps build-base \
 && wget -q -O /tmp/pgvector.tar.gz "https://github.com/pgvector/pgvector/archive/refs/tags/v${PGVECTOR_VERSION}.tar.gz" \
 && echo "${PGVECTOR_SHA256}  /tmp/pgvector.tar.gz" | sha256sum -c - \
 && mkdir -p /tmp/pgvector \
 && tar -xzf /tmp/pgvector.tar.gz -C /tmp/pgvector --strip-components=1 \
 && cd /tmp/pgvector \
 && make OPTFLAGS="" with_llvm=no \
 && make install with_llvm=no DESTDIR=/out

FROM ${PG_IMAGE}
ARG PGVECTOR_VERSION=0.8.7
LABEL org.opencontainers.image.title="elly-postgres-pgvector" \
      org.opencontainers.image.description="postgres (alpine) + pgvector ${PGVECTOR_VERSION}" \
      org.opencontainers.image.source="https://github.com/huseyindol/elly"
COPY --from=build /out/usr/local/ /usr/local/
