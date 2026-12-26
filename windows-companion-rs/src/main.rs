#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

use std::process::ExitCode;
use std::sync::Arc;
use std::time::Duration;

use flippad_companion::input;
use flippad_companion::protocol::SERVER_VERSION;
use flippad_companion::qr;
use flippad_companion::server::{FlipPadServer, ServerConfig, parse_args, print_help};
use flippad_companion::tray::{self, TrayConfig};

fn report_fatal(gui_mode: bool, message: &str) {
    if gui_mode {
        tray::show_error_dialog("FlipPad Companion", message);
    } else {
        eprintln!("FlipPad Companion error: {message}");
    }
}

fn extract_query_param(uri: &str, key: &str) -> Option<String> {
    let query = uri.split_once('?')?.1;
    for pair in query.split('&') {
        let (k, v) = pair.split_once('=')?;
        if k == key && !v.is_empty() {
            return Some(v.replace("%20", " "));
        }
    }
    None
}

fn print_startup_banner(server: &FlipPadServer, config: &ServerConfig) {
    if config.quiet {
        return;
    }
    let ports = server.ports();
    let uri = server.connect_uri();
    let lan_ip = extract_query_param(uri, "lan").unwrap_or_else(|| String::from("127.0.0.1"));
    let ts_ip = extract_query_param(uri, "ts");

    println!("FlipPad Companion v{SERVER_VERSION}");
    println!("  LAN IP:      {lan_ip}");
    if let Some(ts) = ts_ip {
        println!("  Tailscale:   {ts}");
    }
    println!("  UDP / TCP:   {} / {}", ports.udp, ports.tcp);
    println!("  Web UI:      http://127.0.0.1:{}/", ports.web);
    println!("  Control App: http://127.0.0.1:{}/desktop", ports.web);
    println!("  Pair mode:   {}", server.pair_mode());
    if let Some(pin) = server.required_pin() {
        println!("  Pairing PIN: {pin}");
    }
    println!("  Host ID:     {}", server.host_id());
    println!("  Fingerprint: {}", server.fingerprint());

    if let Ok(ascii_qr) = qr::render_ascii_qr(uri, 1) {
        println!("\n{ascii_qr}");
    }
    println!("Press Ctrl+C to stop.");
}

async fn wait_for_shutdown_signal(mut shutdown_rx: tokio::sync::watch::Receiver<bool>) {
    while !*shutdown_rx.borrow() {
        if shutdown_rx.changed().await.is_err() {
            std::future::pending::<()>().await;
        }
    }
}

fn close_server_gracefully(runtime: &tokio::runtime::Runtime, mut server: Arc<FlipPadServer>) {
    for _ in 0..10 {
        match Arc::try_unwrap(server) {
            Ok(mut owned) => {
                runtime.block_on(owned.close());
                return;
            }
            Err(shared) => {
                server = shared;
                std::thread::sleep(Duration::from_millis(20));
            }
        }
    }
    // Fallback if a detached pairing dialog briefly holds an upgraded Arc reference.
    server.input().release_all();
    server.input().close();
}

fn main() -> ExitCode {
    let raw_args: Vec<String> = std::env::args().skip(1).collect();
    let wants_console = raw_args
        .iter()
        .any(|arg| matches!(arg.as_str(), "--console" | "--help" | "-h"));
    if wants_console {
        tray::attach_or_alloc_console();
    }

    let config = match parse_args(raw_args) {
        Ok(cfg) => cfg,
        Err(err) => {
            report_fatal(
                !wants_console && cfg!(windows),
                &format!("Invalid arguments: {err}"),
            );
            return ExitCode::FAILURE;
        }
    };

    if config.show_help {
        print_help();
        return ExitCode::SUCCESS;
    }

    input::init_dpi_awareness();

    let gui_tray_mode = cfg!(windows) && !config.console;
    let _instance_guard = if gui_tray_mode {
        match tray::acquire_single_instance_lock() {
            Some(guard) => Some(guard),
            None => {
                tray::open_control_window(config.web_port);
                return ExitCode::SUCCESS;
            }
        }
    } else {
        None
    };

    let runtime = match tokio::runtime::Builder::new_multi_thread()
        .enable_all()
        .build()
    {
        Ok(rt) => rt,
        Err(err) => {
            report_fatal(
                gui_tray_mode,
                &format!("Failed to start async runtime: {err}"),
            );
            return ExitCode::FAILURE;
        }
    };

    let server = match runtime.block_on(FlipPadServer::start(config.clone())) {
        Ok(srv) => Arc::new(srv),
        Err(err) => {
            report_fatal(
                gui_tray_mode,
                &format!("Failed to start FlipPad server: {err}"),
            );
            return ExitCode::FAILURE;
        }
    };

    let (shutdown_tx, shutdown_rx) = tokio::sync::watch::channel(false);
    runtime.spawn(async move {
        if tokio::signal::ctrl_c().await.is_ok() {
            let _ = shutdown_tx.send(true);
        }
    });

    let mut exit_code = ExitCode::SUCCESS;
    if gui_tray_mode {
        let tray_config = TrayConfig {
            web_port: server.ports().web,
            minimized: config.minimized,
        };
        if let Err(err) = tray::run_tray_loop_with_shutdown(
            Arc::clone(&server),
            tray_config,
            runtime.handle().clone(),
            shutdown_rx,
        ) {
            report_fatal(true, &format!("System tray error: {err}"));
            exit_code = ExitCode::FAILURE;
        }
    } else {
        print_startup_banner(&server, &config);
        let srv_wait = Arc::clone(&server);
        runtime.block_on(async move {
            tokio::select! {
                () = srv_wait.shutdown_requested() => {},
                () = wait_for_shutdown_signal(shutdown_rx) => {},
            }
        });
    }

    close_server_gracefully(&runtime, server);
    drop(_instance_guard);
    exit_code
}
