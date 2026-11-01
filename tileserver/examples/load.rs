use anyhow::{Result, ensure};
use std::{sync::Arc, time::Instant};
#[tokio::main]
async fn main() -> Result<()> {
    let args: Vec<_> = std::env::args().collect();
    ensure!(
        args.len() == 5,
        "usage: load URL concurrency requests-per-worker output.json"
    );
    let concurrency: usize = args[2].parse()?;
    let count: usize = args[3].parse()?;
    ensure!(concurrency > 0 && count > 0, "positive counts required");
    let client = reqwest::Client::new();
    let url = Arc::new(args[1].clone());
    for _ in 0..100 {
        let r = client.get(url.as_str()).send().await?;
        ensure!(r.status() == 200, "warmup failed");
        r.bytes().await?;
    }
    let barrier = Arc::new(tokio::sync::Barrier::new(concurrency + 1));
    let mut tasks = Vec::new();
    for _ in 0..concurrency {
        let client = client.clone();
        let url = url.clone();
        let barrier = barrier.clone();
        tasks.push(tokio::spawn(async move {
            barrier.wait().await;
            let mut latencies = Vec::with_capacity(count);
            let mut bytes = 0;
            for _ in 0..count {
                let start = Instant::now();
                let r = client.get(url.as_str()).send().await?;
                ensure!(r.status() == 200, "load request failed");
                bytes += r.bytes().await?.len();
                latencies.push(start.elapsed().as_secs_f64() * 1000.0);
            }
            Ok::<_, anyhow::Error>((latencies, bytes))
        }));
    }
    let start = Instant::now();
    barrier.wait().await;
    let mut latencies = Vec::new();
    let mut bytes = 0;
    for task in tasks {
        let (v, n) = task.await??;
        latencies.extend(v);
        bytes += n;
    }
    let seconds = start.elapsed().as_secs_f64();
    latencies.sort_by(f64::total_cmp);
    let result = serde_json::json!({"requests":latencies.len(),"concurrency":concurrency,"warmupRequests":100,"elapsedSeconds":seconds,"requestsPerSecond":latencies.len() as f64/seconds,"p50Milliseconds":latencies[(latencies.len()-1)/2],"p99Milliseconds":latencies[(latencies.len()-1)*99/100],"responseBytes":bytes,"errors":0});
    std::fs::write(&args[4], serde_json::to_vec_pretty(&result)?)?;
    println!("{result}");
    Ok(())
}
