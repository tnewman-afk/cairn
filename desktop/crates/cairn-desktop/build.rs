fn main() {
    println!("cargo:rerun-if-changed=src/provider.cpp");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        println!("cargo:rerun-if-changed=src/quick.cpp");
        for lib in [
            "comctl32", "shell32", "user32", "gdi32", "dwmapi", "wtsapi32", "shcore",
        ] {
            println!("cargo:rustc-link-lib={lib}");
        }
        cc::Build::new()
            .file("src/quick.cpp")
            .flag_if_supported("/utf-8")
            .cpp(true)
            .std("c++20")
            .flag_if_supported("/EHsc")
            .file("src/provider.cpp")
            .compile("cairn_provider");
        for lib in ["ole32", "ncrypt", "bcrypt", "uuid"] {
            println!("cargo:rustc-link-lib={lib}");
        }
    }
}
