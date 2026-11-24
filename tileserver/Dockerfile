FROM rust:1.98.0-bookworm AS build
WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY src ./src
# A static binary needs no base image. The explicit target keeps build scripts dynamic.
RUN target="$(rustc -vV | sed -n 's/^host: //p')" \
 && RUSTFLAGS="-C target-feature=+crt-static" cargo build --release --locked --target "$target" \
 && cp "target/$target/release/bushline-tiles" /bushline-tiles

FROM scratch
COPY --from=build /bushline-tiles /usr/local/bin/bushline-tiles
USER 65534:65534
ENV BUSHLINE_DATA_DIR=/data BUSHLINE_LISTEN=0.0.0.0:8088
EXPOSE 8088
ENTRYPOINT ["bushline-tiles"]
CMD ["serve"]
