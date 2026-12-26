fn main() {
    // Without this a changed icon does not reach the program until something else changes.
    println!("cargo:rerun-if-changed=icons");
    tauri_build::build();

    // `tauri-build` attaches the Windows application manifest (with Common
    // Controls v6 required for `TaskDialogIndirect`) only via
    // `rustc-link-arg-bins`, which omits `--lib` unit test executables.
    // Linking `libresource.a`/`resource.lib` globally on Windows ensures
    // library test binaries also receive the manifest.
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        if let Ok(out_dir) = std::env::var("OUT_DIR") {
            for candidate in ["libresource.a", "resource.lib"] {
                let path = std::path::Path::new(&out_dir).join(candidate);
                if path.exists() {
                    println!("cargo:rustc-link-arg={}", path.display());
                    break;
                }
            }
        }
    }
}
