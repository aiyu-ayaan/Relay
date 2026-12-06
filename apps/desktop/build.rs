fn main() {
    // Relay draws its own Material 3 components (D11); the built-in material
    // style only covers the few std widgets used (ScrollView).
    let config = slint_build::CompilerConfiguration::new().with_style("material".into());
    slint_build::compile_with_config("ui/app.slint", config).expect("compile Slint UI");
}
