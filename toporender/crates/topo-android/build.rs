//! Links the Blood renderer, unless the Rust one is built in.

fn main() {
    println!("cargo:rerun-if-env-changed=TOPO_BLOOD_DIR");
    if std::env::var_os("CARGO_FEATURE_RUST_RENDERER").is_some() {
        return;
    }
    if let Some(dir) = std::env::var_os("TOPO_BLOOD_DIR") {
        println!("cargo:rustc-link-search=native={}", dir.to_string_lossy());
    }
    println!("cargo:rustc-link-lib=dylib=bushline_topo_blood");
}
