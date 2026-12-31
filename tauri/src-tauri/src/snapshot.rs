use base64::{engine::general_purpose::STANDARD, Engine};
#[cfg(target_os = "linux")]
use gtk::gdk_pixbuf::{prelude::PixbufLoaderExt, PixbufLoader};
use std::io::Write;
use tauri::Manager;

fn decode(payload: &str) -> Result<Vec<u8>, String> {
    if payload.len() > 12 * 1024 * 1024 {
        return Err("Snapshot is too large.".into());
    }
    let png = STANDARD.decode(payload).map_err(|e| e.to_string())?;
    if !png.starts_with(b"\x89PNG\r\n\x1a\n") || png.len() < 24 || &png[12..16] != b"IHDR" {
        return Err("Invalid snapshot.".into());
    }
    let width = u32::from_be_bytes(png[16..20].try_into().unwrap());
    let height = u32::from_be_bytes(png[20..24].try_into().unwrap());
    if !matches!((width, height), (1920, 1080) | (1080, 1600)) {
        return Err("Unexpected snapshot size.".into());
    }
    Ok(png)
}

#[cfg(target_os = "linux")]
// GTK clipboard ownership must be acquired on the window thread.
#[tauri::command]
pub fn copy_snapshot(payload: String) -> Result<(), String> {
    let bytes = decode(&payload)?;
    let loader = PixbufLoader::with_type("png").map_err(|e| e.to_string())?;
    loader.write(&bytes).map_err(|e| e.to_string())?;
    loader.close().map_err(|e| e.to_string())?;
    let image = loader.pixbuf().ok_or("Unable to read snapshot.")?;
    let clipboard = gtk::Clipboard::get(&gtk::gdk::SELECTION_CLIPBOARD);
    clipboard.set_image(&image);
    Ok(())
}

#[cfg(target_os = "macos")]
#[tauri::command]
pub fn copy_snapshot(payload: String) -> Result<(), String> {
    use objc2_app_kit::{NSPasteboard, NSPasteboardTypePNG};
    use objc2_foundation::NSData;
    let image = NSData::with_bytes(&decode(&payload)?);
    let board = NSPasteboard::generalPasteboard();
    board.clearContents();
    // SAFETY: AppKit exports this immutable PNG type on all supported systems.
    if board.setData_forType(Some(&image), unsafe { NSPasteboardTypePNG }) {
        Ok(())
    } else {
        Err("The pasteboard could not accept the snapshot.".into())
    }
}

#[cfg(windows)]
#[tauri::command]
pub async fn copy_snapshot(payload: String) -> Result<(), String> {
    tauri::async_runtime::spawn_blocking(move || {
        let png = decode(&payload)?;
        let rgba = image::load_from_memory_with_format(&png, image::ImageFormat::Png)
            .map_err(|_| "Unable to read snapshot.")?
            .into_rgba8();
        arboard::Clipboard::new()
            .and_then(|mut clipboard| {
                clipboard.set_image(arboard::ImageData {
                    width: rgba.width() as usize,
                    height: rgba.height() as usize,
                    bytes: rgba.into_raw().into(),
                })
            })
            .map_err(|_| "Could not copy the image to the Windows clipboard.".to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}

#[tauri::command]
pub async fn save_snapshot(app: tauri::AppHandle, payload: String) -> Result<String, String> {
    let folder = app
        .path()
        .download_dir()
        .or_else(|_| app.path().home_dir().map(|p| p.join("Downloads")))
        .map_err(|e| e.to_string())?;
    tauri::async_runtime::spawn_blocking(move || {
        let bytes = decode(&payload)?;
        std::fs::create_dir_all(&folder).map_err(|e| e.to_string())?;
        let path = folder.join(format!(
            "HyprTrack-Wrapped-{}.png",
            chrono::Utc::now().format("%Y%m%d-%H%M%S-%3f")
        ));
        let mut file = std::fs::File::create_new(&path).map_err(|e| e.to_string())?;
        if let Err(e) = file.write_all(&bytes).and_then(|_| file.sync_all()) {
            let _ = std::fs::remove_file(&path);
            return Err(e.to_string());
        }
        Ok(path.display().to_string())
    })
    .await
    .map_err(|e| e.to_string())?
}
