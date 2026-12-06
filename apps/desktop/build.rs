fn main() {
    // Relay draws its own Material 3 components (D11); the built-in material
    // style only covers the few std widgets used (ScrollView).
    let config = slint_build::CompilerConfiguration::new().with_style("material".into());
    slint_build::compile_with_config("ui/app.slint", config).expect("compile Slint UI");

    // The logo on relay.exe itself (Explorer, taskbar, Alt+Tab). Built on Windows only (no cross-compile).
    #[cfg(windows)]
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        println!("cargo:rerun-if-changed=packaging/relay.ico");
        let mut res = winresource::WindowsResource::new();
        res.set_icon("packaging/relay.ico");
        res.compile().expect("embed the Windows icon");
    }
}
