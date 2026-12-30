// Verify the final artifact with the same key and verifier as the Tauri updater.
use base64::{engine::general_purpose::STANDARD, Engine};
use minisign_verify::{PublicKey, Signature};
use std::{env, fs};

fn main() -> Result<(), Box<dyn std::error::Error>> {
    let image = env::args_os().nth(1).ok_or("Missing AppImage path")?;
    let mut signature_path = image.clone();
    signature_path.push(".sig");
    let config: serde_json::Value = serde_json::from_str(include_str!("../tauri.conf.json"))?;
    let key = config["plugins"]["updater"]["pubkey"]
        .as_str()
        .ok_or("Missing updater public key")?;
    let public_key = PublicKey::decode(&String::from_utf8(STANDARD.decode(key)?)?)?;
    let encoded = fs::read_to_string(signature_path)?;
    let signature = Signature::decode(&String::from_utf8(STANDARD.decode(encoded.trim())?)?)?;
    public_key.verify(&fs::read(image)?, &signature, true)?;
    println!("Verified the final AppImage with the configured updater key.");
    Ok(())
}
