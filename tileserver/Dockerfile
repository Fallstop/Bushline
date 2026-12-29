# Built from the root of the repository, whose tooling/ brings the compiler:
#   docker build -f tileserver/Dockerfile -t bushline-tiles:local .
FROM debian:trixie-slim AS build
RUN apt-get update \
 && apt-get install --yes --no-install-recommends ca-certificates clang curl git lld musl-dev
WORKDIR /build
COPY tooling/blood.sh tooling/
COPY toporender/blood/workspace.blood toporender/blood/
RUN ln -s "$(tooling/blood.sh)/blood" /usr/local/bin/blood
WORKDIR /build/tileserver
COPY tileserver/package.blood tileserver/package.lock ./
RUN blood pkg fetch
COPY tileserver ./
# A static binary needs no base image.
RUN blood build --release --frozen --target x86_64-unknown-linux-musl -o /bushline-tiles

FROM scratch
LABEL org.opencontainers.image.source=https://github.com/Fallstop/Bushline
COPY --from=build /bushline-tiles /usr/local/bin/bushline-tiles
USER 65534:65534
ENV BUSHLINE_DATA_DIR=/data BUSHLINE_LISTEN=0.0.0.0:8088
EXPOSE 8088
ENTRYPOINT ["bushline-tiles"]
CMD ["serve"]
