#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use nexsend_core::runtime::RuntimeConfig;
use nexsend_desktop_lib::DesktopShellState;
use std::path::PathBuf;

#[tokio::main]
async fn main() -> Result<(), Box<dyn std::error::Error>> {
    tracing_subscriber::fmt()
        .with_env_filter("info")
        .with_target(false)
        .init();

    let data_dir = std::env::var("LOCALAPPDATA")
        .or_else(|_| std::env::var("HOME"))
        .map(PathBuf::from)
        .unwrap_or_else(|_| std::env::temp_dir())
        .join("NexSend");

    let shell = DesktopShellState::load_or_init(&data_dir, "Desktop PC", "127.0.0.1");
    let mut cfg = RuntimeConfig::default();
    cfg.download_dir = data_dir.join("Downloads");

    let runtime = shell.start_runtime(cfg).await?;
    let (snap, _) = shell.get_snapshot_and_qr();
    tracing::info!(
        "NexSend Desktop ready: {} ({}) | TCP={} HTTP={}",
        snap.local_profile.display_name,
        snap.local_profile.device_id,
        runtime.transfer_addr,
        runtime.browser_share_addr
    );

    tokio::signal::ctrl_c().await?;
    runtime.shutdown().await;
    Ok(())
}
