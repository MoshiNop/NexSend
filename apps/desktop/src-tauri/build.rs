fn main() {
    // Without this a changed icon does not reach the program until something else changes.
    println!("cargo:rerun-if-changed=icons");

    // The program needs the manifest that asks Windows for Common Controls 6, because it uses
    // `TaskDialogIndirect`. `tauri-build` gives it to the program only, but the unit tests of the
    // library are programs too, and without it they do not start.
    let windows = std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows");
    let msvc = std::env::var("CARGO_CFG_TARGET_ENV").as_deref() == Ok("msvc");
    if windows && msvc {
        // The Microsoft linker refuses the resource file twice, so it embeds the manifest itself.
        let manifest = std::path::Path::new(&std::env::var("CARGO_MANIFEST_DIR").unwrap())
            .join("windows-app-manifest.xml");
        println!("cargo:rerun-if-changed={}", manifest.display());
        println!("cargo:rustc-link-arg=/MANIFEST:EMBED");
        println!("cargo:rustc-link-arg=/MANIFESTINPUT:{}", manifest.display());
        let attributes = tauri_build::Attributes::new()
            .windows_attributes(tauri_build::WindowsAttributes::new_without_app_manifest());
        tauri_build::try_build(attributes).expect("failed to run tauri-build");
        return;
    }

    tauri_build::build();
    if windows {
        // The GNU linker takes the whole resource file, also when it gets it twice.
        let resource = std::path::Path::new(&std::env::var("OUT_DIR").unwrap()).join("libresource.a");
        if resource.exists() {
            println!("cargo:rustc-link-arg={}", resource.display());
        }
    }
}
