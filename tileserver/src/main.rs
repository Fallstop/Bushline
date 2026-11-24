use anyhow::Result;
use bushline_tiles::{
    assemble::{LayerConfig, assemble_with},
    datasets::DatasetConfig,
    routes,
    store::Store,
};
use clap::{Parser, Subcommand};
use std::{path::PathBuf, sync::Arc};
#[derive(Parser)]
struct Cli {
    #[arg(long, env = "BUSHLINE_DATA_DIR")]
    data_dir: Option<PathBuf>,
    #[command(subcommand)]
    command: Command,
}
#[derive(Subcommand)]
enum Command {
    Serve {
        #[arg(long, env = "BUSHLINE_LISTEN", default_value = "127.0.0.1:8088")]
        listen: String,
    },
    Assemble {
        #[arg(long)]
        release: String,
        #[arg(long)]
        published: String,
        #[arg(long, required = true)]
        config: Vec<PathBuf>,
        /// A dataset config (see `datasets.rs`); repeat for each dataset.
        #[arg(long)]
        dataset: Vec<PathBuf>,
        #[arg(long)]
        retain: Vec<String>,
    },
    /// List (or with --delete, remove) objects no current or retained release references.
    Gc {
        #[arg(long)]
        delete: bool,
    },
}
fn read_all<T: serde::de::DeserializeOwned>(paths: &[PathBuf]) -> Result<Vec<T>> {
    use anyhow::Context;
    paths
        .iter()
        .map(|p| {
            serde_json::from_slice(&std::fs::read(p)?)
                .with_context(|| format!("config {}", p.display()))
        })
        .collect()
}
/// Shorter than the ten seconds Docker waits before killing a stopping container.
const DRAIN: std::time::Duration = std::time::Duration::from_secs(8);
/// The caches hold up to 576 files open (512 archives, 64 downloads) besides the connections;
/// containers commonly start with a soft limit of 1024 under a much higher hard limit.
fn raise_open_files() {
    let mut limit = libc::rlimit {
        rlim_cur: 0,
        rlim_max: 0,
    };
    // SAFETY: both calls only read or write the struct passed to them.
    unsafe {
        if libc::getrlimit(libc::RLIMIT_NOFILE, &mut limit) == 0 && limit.rlim_cur < limit.rlim_max
        {
            limit.rlim_cur = limit.rlim_max.min(65536).max(limit.rlim_cur);
            libc::setrlimit(libc::RLIMIT_NOFILE, &limit);
        }
    }
}
#[tokio::main]
async fn main() -> Result<()> {
    tracing_subscriber::fmt()
        .json()
        .with_env_filter(
            tracing_subscriber::EnvFilter::try_from_default_env().unwrap_or_else(|_| "info".into()),
        )
        .init();
    let cli = Cli::parse();
    let dir = cli.data_dir.unwrap_or_else(|| {
        PathBuf::from(std::env::var_os("HOME").unwrap_or_default())
            .join(".local/share/bushline/tiles")
    });
    match cli.command {
        Command::Serve { listen } => {
            raise_open_files();
            let store = Arc::new(Store::new(dir));
            // Started now rather than by the first request, which then waits for less of it.
            // A store that is not ready yet is reported by the requests themselves.
            let early = store.clone();
            tokio::task::spawn_blocking(move || early.snapshot().map(drop));
            let listener = routes::listener(tokio::net::TcpListener::bind(&listen).await?);
            let stopping = Arc::new(tokio::sync::Notify::new());
            let stop = stopping.clone();
            let served =
                axum::serve(listener, routes::router(store)).with_graceful_shutdown(async move {
                    // `docker stop` sends SIGTERM, which a process running as PID 1 ignores
                    // unless it asks for it: the container then takes ten seconds to be killed.
                    use tokio::signal::unix::{SignalKind, signal};
                    match signal(SignalKind::terminate()) {
                        Ok(mut terminate) => tokio::select! {
                            _ = tokio::signal::ctrl_c() => {}
                            _ = terminate.recv() => {}
                        },
                        Err(_) => {
                            let _ = tokio::signal::ctrl_c().await;
                        }
                    }
                    stop.notify_one();
                });
            // Requests in flight get this long to finish; a download to a stalled client
            // would otherwise keep a stopped server alive.
            let deadline = async {
                stopping.notified().await;
                tokio::time::sleep(DRAIN).await;
            };
            tokio::select! {
                result = served => result?,
                // Not a return: dropping the runtime would wait for reads still on the pool.
                _ = deadline => std::process::exit(0),
            }
        }
        Command::Assemble {
            release,
            published,
            config,
            dataset,
            retain,
        } => {
            let configs: Vec<LayerConfig> = read_all(&config)?;
            let datasets: Vec<DatasetConfig> = read_all(&dataset)?;
            assemble_with(&dir, &release, &published, &configs, &datasets, &retain)?;
        }
        Command::Gc { delete } => {
            let (files, bytes) = bushline_tiles::gc::gc(&dir, delete)?;
            println!(
                "{files} objects, {bytes} bytes {}",
                if delete { "removed" } else { "removable" }
            );
        }
    }
    Ok(())
}
