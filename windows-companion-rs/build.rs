use std::env;
use std::path::{Path, PathBuf};
use std::process::Command;

fn find_windows_kit_rc() -> Option<PathBuf> {
    let kits_root = Path::new(r"C:\Program Files (x86)\Windows Kits\10\bin");
    let entries = std::fs::read_dir(kits_root).ok()?;
    let mut versions: Vec<(Vec<u32>, PathBuf)> = entries
        .filter_map(|e| e.ok().map(|entry| entry.path()))
        .filter(|p| p.join("x64").join("rc.exe").is_file())
        .map(|p| {
            let key = p
                .file_name()
                .and_then(|n| n.to_str())
                .map(|s| {
                    s.split('.')
                        .filter_map(|seg| seg.parse::<u32>().ok())
                        .collect::<Vec<_>>()
                })
                .unwrap_or_default();
            (key, p)
        })
        .collect();
    versions.sort_by(|a, b| a.0.cmp(&b.0));
    versions.pop().map(|(_, p)| p.join("x64").join("rc.exe"))
}

fn find_windres() -> Option<PathBuf> {
    if Command::new("windres")
        .arg("--version")
        .output()
        .is_ok_and(|o| o.status.success())
    {
        return Some(PathBuf::from("windres"));
    }
    let fallback = PathBuf::from(r"C:\Program Files (x86)\Dev-Cpp\MinGW64\bin\windres.exe");
    fallback.is_file().then_some(fallback)
}

fn main() {
    println!("cargo:rerun-if-changed=assets/app.rc");
    println!("cargo:rerun-if-changed=assets/flippad.ico");

    if env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }

    let manifest_dir = match env::var("CARGO_MANIFEST_DIR") {
        Ok(d) => PathBuf::from(d),
        Err(_) => return,
    };
    let out_dir = match env::var("OUT_DIR") {
        Ok(d) => PathBuf::from(d),
        Err(_) => return,
    };
    let assets_dir = manifest_dir.join("assets");
    let rc_file = assets_dir.join("app.rc");
    if !rc_file.is_file() || !assets_dir.join("flippad.ico").is_file() {
        println!("cargo:warning=FlipPad icon resources missing; building without exe icon");
        return;
    }

    let target_env = env::var("CARGO_CFG_TARGET_ENV").unwrap_or_default();
    if target_env == "msvc" {
        let rc_exe = if Command::new("rc.exe")
            .arg("/?")
            .output()
            .is_ok_and(|o| o.status.success() || !o.stdout.is_empty() || !o.stderr.is_empty())
        {
            Some(PathBuf::from("rc.exe"))
        } else {
            find_windows_kit_rc()
        };
        let Some(rc_exe) = rc_exe else {
            println!(
                "cargo:warning=rc.exe not found; FlipPad.exe will build without embedded icon"
            );
            return;
        };
        let out_res = out_dir.join("flippad_res.res");
        let status = Command::new(rc_exe)
            .args(["/nologo", "/i"])
            .arg(&assets_dir)
            .arg(format!("/fo{}", out_res.display()))
            .arg(&rc_file)
            .status();
        match status {
            Ok(s) if s.success() && out_res.is_file() => {
                println!("cargo:rustc-link-arg-bin=FlipPad={}", out_res.display());
            }
            _ => {
                println!(
                    "cargo:warning=rc.exe failed; FlipPad.exe will build without embedded icon"
                );
            }
        }
    } else if target_env == "gnu" {
        let Some(windres) = find_windres() else {
            println!(
                "cargo:warning=windres not found; FlipPad.exe will build without embedded icon"
            );
            return;
        };
        let out_obj = out_dir.join("flippad_res.o");
        let mut cmd = Command::new(&windres);
        // MinGW windres on Windows breaks when its own directory path contains spaces
        // (e.g. `C:\Program Files (x86)\Dev-Cpp\MinGW64\bin`) because it invokes `gcc`
        // without quoting. Prepending its parent dir to PATH and passing a bare
        // `--preprocessor=gcc.exe` with `--use-temp-file` avoids shell-quoting issues.
        if let Some(parent) = windres.parent().filter(|p| !p.as_os_str().is_empty()) {
            let mut path_entries = vec![parent.to_path_buf()];
            if let Some(existing) = env::var_os("PATH") {
                path_entries.extend(env::split_paths(&existing));
            }
            if let Ok(joined) = env::join_paths(path_entries) {
                cmd.env("PATH", joined);
            }
            if parent.join("gcc.exe").is_file() {
                cmd.args([
                    "--use-temp-file",
                    "--preprocessor=gcc.exe",
                    "--preprocessor-arg=-E",
                    "--preprocessor-arg=-xc",
                    "--preprocessor-arg=-DRC_INVOKED",
                ]);
            }
        }
        let output = cmd
            .args(["-I"])
            .arg(&assets_dir)
            .arg("-i")
            .arg(&rc_file)
            .arg("-O")
            .arg("coff")
            .arg("-o")
            .arg(&out_obj)
            .output();
        match output {
            Ok(o) if o.status.success() && out_obj.is_file() => {
                println!("cargo:rustc-link-arg-bin=FlipPad={}", out_obj.display());
            }
            Ok(o) => {
                let err = String::from_utf8_lossy(&o.stderr);
                let first_line = err.lines().next().unwrap_or("unknown error").trim();
                println!(
                    "cargo:warning=windres failed ({first_line}); FlipPad.exe will build without embedded icon"
                );
            }
            Err(e) => {
                println!(
                    "cargo:warning=windres failed ({e}); FlipPad.exe will build without embedded icon"
                );
            }
        }
    }
}
