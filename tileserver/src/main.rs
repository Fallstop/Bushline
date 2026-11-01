use anyhow::Result;
use bushline_tiles::{
    assemble::{LayerConfig, assemble},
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
        #[arg(long)]
        retain: Vec<String>,
    },
    /// List (or with --delete, remove) objects no current or retained release references.
    Gc {
        #[arg(long)]
        delete: bool,
    },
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
            let listener = tokio::net::TcpListener::bind(&listen).await?;
            axum::serve(listener, routes::router(Arc::new(Store::new(dir))))
                .with_graceful_shutdown(async {
                    let _ = tokio::signal::ctrl_c().await;
                })
                .await?;
        }
        Command::Assemble {
            release,
            published,
            config,
            retain,
        } => {
            let configs: Vec<LayerConfig> = config
                .iter()
                .map(|p| Ok(serde_json::from_slice(&std::fs::read(p)?)?))
                .collect::<Result<_>>()?;
            assemble(&dir, &release, &published, &configs, &retain)?;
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
