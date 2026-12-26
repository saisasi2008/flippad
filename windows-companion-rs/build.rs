use std::env;
use std::path::{Path, PathBuf};
use std::process::Command;

fn find_windows_kit_rc() -> Option<PathBuf> {
    let kits_root = Path::new(r"C:\Program Files (x86)\Windows Kits\10\bin");
    let entries = std::fs::read_dir(kits_root).ok()?;
    let mut versions: Vec<PathBuf> = entries
        .filter_map(|e| e.ok().map(|entry| entry.path()))
        .filter(|p| p.join("x64").join("rc.exe").is_file())
        .collect();
    versions.sort();
    versions.pop().map(|p| p.join("x64").join("rc.exe"))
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
        let status = Command::new(windres)
            .args(["-I"])
            .arg(&assets_dir)
            .arg("-i")
            .arg(&rc_file)
            .arg("-O")
            .arg("coff")
            .arg("-o")
            .arg(&out_obj)
            .status();
        match status {
            Ok(s) if s.success() && out_obj.is_file() => {
                println!("cargo:rustc-link-arg-bin=FlipPad={}", out_obj.display());
            }
            _ => {
                println!(
                    "cargo:warning=windres failed; FlipPad.exe will build without embedded icon"
                );
            }
        }
    }
}
