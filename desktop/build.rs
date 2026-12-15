use std::path::PathBuf;
use std::process::Command;

fn main() {
    let manifest = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").expect("manifest dir"));
    let target = std::env::var("TARGET").unwrap_or_default();
    let stretch_dir = manifest.join("../app/src/main/cpp/stretch");

    println!("cargo:rerun-if-changed=src/stretch_shim.cpp");
    println!(
        "cargo:rerun-if-changed={}",
        stretch_dir.join("signalsmith-stretch.h").display()
    );
    println!(
        "cargo:rerun-if-changed={}",
        stretch_dir.join("signalsmith-linear/stft.h").display()
    );

    let windows_gnu = target.ends_with("-windows-gnu");
    let mut build = cc::Build::new();
    build
        .cpp(true)
        .std("c++17")
        .file("src/stretch_shim.cpp")
        .include(&stretch_dir)
        .warnings(false);
    if windows_gnu {
        // Link libstdc++ statically ourselves below so the single EXE never
        // depends on libstdc++-6.dll. The default would emit a dynamic
        // -lstdc++, and an explicit -lstdc++ ignores -static-libstdc++.
        build.cpp_set_stdlib(None);
    }
    let compiler = windows_gnu.then(|| build.get_compiler());
    build.compile("klyd_stretch");

    if let Some(compiler) = compiler {
        let probe = Command::new(compiler.path())
            .arg("-print-file-name=libstdc++.a")
            .output();
        let archive = probe
            .ok()
            .filter(|output| output.status.success())
            .map(|output| String::from_utf8_lossy(&output.stdout).trim().to_string())
            .map(PathBuf::from)
            .filter(|path| path.is_absolute() && path.exists());
        match archive {
            Some(path) => {
                if let Some(dir) = path.parent() {
                    println!("cargo:rustc-link-search=native={}", dir.display());
                }
                println!("cargo:rustc-link-lib=static=stdc++");
            }
            None => {
                println!(
                    "cargo:warning=libstdc++.a not found for {target}; \
                     the executable may need libstdc++-6.dll"
                );
                println!("cargo:rustc-link-lib=stdc++");
            }
        }
    }
}
