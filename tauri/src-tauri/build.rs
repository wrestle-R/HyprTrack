use std::{env, process::Command};

fn main() {
    // Build for Cargo's target, not the machine running the bundler. This also
    // makes local dev and CI exercise the exact same, browser-free engine.
    for input in [
        "../scripts/build-connect.py",
        "../../connect",
        "../../android/connect",
        "../../android/ci/native-notices.py",
    ] {
        println!("cargo:rerun-if-changed={input}");
    }
    println!("cargo:rerun-if-env-changed=HYPRTRACK_SIGNAL_URL");
    let python = if cfg!(windows) { "python" } else { "python3" };
    let result = Command::new(python)
        .args(["-B", "../scripts/build-connect.py"])
        .arg(env::var("TARGET").expect("Cargo target"))
        .env_remove("TAURI_SIGNING_PRIVATE_KEY")
        .env_remove("TAURI_SIGNING_PRIVATE_KEY_PASSWORD")
        .status()
        .expect("Python 3 is required to build the connection engine");
    assert!(result.success(), "Could not build the connection engine");
    tauri_build::build()
}
