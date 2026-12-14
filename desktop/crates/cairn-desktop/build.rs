fn main() {
    println!("cargo:rerun-if-changed=src/provider.cpp");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows") {
        cc::Build::new()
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
