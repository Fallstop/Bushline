//! Replays a request list (see the `sample` example) and reports latency and throughput.
use anyhow::{Result, ensure};
use clap::Parser;
use std::{
    collections::BTreeMap,
    path::PathBuf,
    sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    },
    time::Instant,
};

#[derive(Parser)]
struct Args {
    /// Bare origin, for example http://127.0.0.1:8098. It is not written to the result.
    origin: String,
    /// Request list: one root-relative path per line, replayed in order by all workers.
    #[arg(long)]
    urls: PathBuf,
    #[arg(long, default_value_t = 16)]
    concurrency: usize,
    /// Measured requests; defaults to one pass over the list.
    #[arg(long)]
    requests: Option<usize>,
    /// Unmeasured requests from the start of the list before the run; 0 keeps a cold run cold.
    #[arg(long, default_value_t = 0)]
    warmup: usize,
    /// All requests as streams of one prior-knowledge HTTP/2 connection instead of
    /// one HTTP/1.1 connection per worker.
    #[arg(long)]
    h2: bool,
    /// Server process on this machine; adds its CPU time per request and its resident memory,
    /// which stay comparable when the machine is too busy for latency to be.
    #[arg(long)]
    server_pid: Option<u32>,
    #[arg(long)]
    out: Option<PathBuf>,
    /// Free-text description copied into the result (build, cache state, machine load).
    #[arg(long, default_value = "")]
    label: String,
}
struct Sample {
    class: usize,
    status: u16,
    bytes: usize,
    millis: f64,
}
/// Groups paths the way the server's work differs: tiles per layer, archives, metadata.
fn class(path: &str) -> String {
    let parts: Vec<_> = path.split('/').collect();
    match parts.as_slice() {
        ["", "v1", "r", _, "t", layer, ..] => format!("tile:{layer}"),
        ["", "v1", "o", ..] => "object".into(),
        ["", "v1", "r", _, "layers", _, "cells.json"] => "cells".into(),
        _ => "metadata".into(),
    }
}
/// User plus system CPU seconds so far; Linux reports them in 10 ms ticks.
fn cpu_seconds(pid: u32) -> Option<f64> {
    let stat = std::fs::read_to_string(format!("/proc/{pid}/stat")).ok()?;
    let mut fields = stat.rsplit_once(')')?.1.split_whitespace();
    let user: f64 = fields.nth(11)?.parse().ok()?;
    let system: f64 = fields.next()?.parse().ok()?;
    Some((user + system) / 100.0)
}
fn resident_kib(pid: u32, key: &str) -> Option<u64> {
    let status = std::fs::read_to_string(format!("/proc/{pid}/status")).ok()?;
    let line = status.lines().find(|l| l.starts_with(key))?;
    line.split_whitespace().nth(1)?.parse().ok()
}
fn summary(v: &mut [f64]) -> serde_json::Value {
    v.sort_by(f64::total_cmp);
    let at = |q: f64| v[((v.len() - 1) as f64 * q) as usize];
    serde_json::json!({"p50": at(0.5), "p90": at(0.9), "p99": at(0.99), "p999": at(0.999), "max": at(1.0)})
}
#[tokio::main]
async fn main() -> Result<()> {
    let args = Args::parse();
    let list = std::fs::read_to_string(&args.urls)?;
    let paths: Vec<&str> = list.lines().filter(|l| l.starts_with('/')).collect();
    ensure!(
        !paths.is_empty() && args.concurrency > 0,
        "empty request list"
    );
    let mut names: Vec<String> = paths.iter().map(|p| class(p)).collect();
    names.sort();
    names.dedup();
    let targets: Arc<Vec<(String, usize)>> = Arc::new(
        paths
            .iter()
            .map(|p| {
                (
                    format!("{}{p}", args.origin),
                    names.binary_search(&class(p)).unwrap(),
                )
            })
            .collect(),
    );
    let mut builder = reqwest::Client::builder().pool_max_idle_per_host(args.concurrency);
    if args.h2 {
        builder = builder.http2_prior_knowledge();
    }
    let client = builder.build()?;
    for (url, _) in targets.iter().cycle().take(args.warmup) {
        client.get(url).send().await?.bytes().await?;
    }
    let total = args.requests.unwrap_or(targets.len());
    let next = Arc::new(AtomicUsize::new(0));
    let barrier = Arc::new(tokio::sync::Barrier::new(args.concurrency + 1));
    let mut tasks = Vec::new();
    for _ in 0..args.concurrency {
        let (client, targets, next, barrier) = (
            client.clone(),
            targets.clone(),
            next.clone(),
            barrier.clone(),
        );
        tasks.push(tokio::spawn(async move {
            barrier.wait().await;
            let mut samples = Vec::new();
            let mut errors = 0usize;
            loop {
                let i = next.fetch_add(1, Ordering::Relaxed);
                if i >= total {
                    return (samples, errors);
                }
                let (url, class) = &targets[i % targets.len()];
                let start = Instant::now();
                let done = async {
                    let r = client.get(url).send().await?;
                    let status = r.status().as_u16();
                    Ok::<_, reqwest::Error>((status, r.bytes().await?.len()))
                };
                match done.await {
                    Ok((status, bytes)) => samples.push(Sample {
                        class: *class,
                        status,
                        bytes,
                        millis: start.elapsed().as_secs_f64() * 1000.0,
                    }),
                    Err(_) => errors += 1,
                }
            }
        }));
    }
    let cpu_before = args.server_pid.and_then(cpu_seconds);
    let start = Instant::now();
    barrier.wait().await;
    let mut samples = Vec::new();
    let mut errors = 0;
    for task in tasks {
        let (s, e) = task.await?;
        samples.extend(s);
        errors += e;
    }
    let seconds = start.elapsed().as_secs_f64();
    ensure!(!samples.is_empty(), "every request failed");
    let server = args.server_pid.and_then(|pid| {
        let cpu = cpu_seconds(pid)? - cpu_before?;
        Some(serde_json::json!({
            "cpuSeconds": cpu,
            "cpuMicrosecondsPerRequest": cpu * 1e6 / (samples.len() + errors) as f64,
            "residentKiB": resident_kib(pid, "VmRSS:"),
            "peakResidentKiB": resident_kib(pid, "VmHWM:"),
        }))
    });
    let bytes: usize = samples.iter().map(|s| s.bytes).sum();
    let mut statuses = BTreeMap::new();
    for s in &samples {
        *statuses.entry(s.status.to_string()).or_insert(0usize) += 1;
    }
    let mut classes = serde_json::Map::new();
    for (i, name) in names.iter().enumerate() {
        let mut v: Vec<f64> = samples
            .iter()
            .filter(|s| s.class == i)
            .map(|s| s.millis)
            .collect();
        let n: usize = samples
            .iter()
            .filter(|s| s.class == i)
            .map(|s| s.bytes)
            .sum();
        if !v.is_empty() {
            classes.insert(
                name.clone(),
                serde_json::json!({"requests": v.len(), "meanBytes": n / v.len(), "milliseconds": summary(&mut v)}),
            );
        }
    }
    let mut all: Vec<f64> = samples.iter().map(|s| s.millis).collect();
    let result = serde_json::json!({
        "label": args.label,
        "protocol": if args.h2 { "h2c, one connection" } else { "HTTP/1.1, one connection per worker" },
        "concurrency": args.concurrency,
        "warmupRequests": args.warmup,
        "requests": samples.len(),
        "errors": errors,
        "elapsedSeconds": seconds,
        "requestsPerSecond": samples.len() as f64 / seconds,
        "megabytesPerSecond": bytes as f64 / 1e6 / seconds,
        "responseBytes": bytes,
        "statuses": statuses,
        "server": server,
        "milliseconds": summary(&mut all),
        "classes": classes,
    });
    if let Some(out) = &args.out {
        std::fs::write(out, serde_json::to_vec_pretty(&result)?)?;
    }
    println!("{result}");
    Ok(())
}
