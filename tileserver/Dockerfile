FROM rust:1.98.0-bookworm AS build
WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY src ./src
RUN cargo build --release --locked

FROM debian:bookworm-slim
COPY --from=build /build/target/release/bushline-tiles /usr/local/bin/bushline-tiles
USER 65534:65534
ENV BUSHLINE_DATA_DIR=/data BUSHLINE_LISTEN=0.0.0.0:8088
EXPOSE 8088
ENTRYPOINT ["bushline-tiles"]
CMD ["serve"]
