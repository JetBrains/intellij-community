//! The tests that run the native files binary as a process.
//!
//! The tests read the path of the binary from `CARGO_BIN_EXE_native-files` at run time. Where the variable is absent,
//! each test skips with a message.

#![expect(clippy::tests_outside_test_module, reason = "a Cargo integration test has no #[cfg(test)] module")]

use std::fs::File;
use std::io::Write as _;
use std::path::{Path, PathBuf};
use std::process::{Command, Output};

use zip::ZipWriter;
use zip::write::SimpleFileOptions;

fn binary() -> Option<PathBuf> {
    if let Some(path) = std::env::var_os("CARGO_BIN_EXE_native-files") {
        // Bazel names the binary relative to the start directory, and each run starts the binary in another directory.
        Some(std::path::absolute(path).unwrap())
    } else {
        eprintln!("CARGO_BIN_EXE_native-files is not set; run `cargo test` to include the binary");
        None
    }
}

fn run(binary: &Path, directory: &Path, arguments: &[&str]) -> Output {
    Command::new(binary).args(arguments).current_dir(directory).output().unwrap()
}

fn write_jar(path: &Path) {
    let mut writer = ZipWriter::new(File::create(path).unwrap());
    for (name, data) in [
        ("com/pty4j/PtyProcess.class", "class"),
        ("resources/com/pty4j/native/linux/x86-64/libpty.so", "lib"),
        ("resources/com/pty4j/native/linux/x86-64/pty4j-unix-spawn-helper", "helper"),
    ] {
        writer.start_file(name, SimpleFileOptions::default()).unwrap();
        writer.write_all(data.as_bytes()).unwrap();
    }
    writer.finish().unwrap();
}

/// A run that succeeds writes its outputs and nothing to stdout or stderr. Relative paths resolve against the working
/// directory, the exec root of an action.
#[test]
fn a_run_that_succeeds_writes_only_its_outputs() {
    let Some(binary) = binary() else { return };
    let dir = testkit::TempDir::new();
    write_jar(&dir.path().join("pty4j-0.13.4.jar"));
    let output = run(
        &binary,
        dir.path(),
        &[
            "--library=pty4j-0.13.4.jar",
            "--native-lib=pty4j",
            "--platform=linux_x64",
            "--tree=out/native",
            "--metadata-file=out/native.metadata.json",
            "--archive=out/native.tar",
        ],
    );
    assert!(output.status.success(), "{output:?}");
    assert!(output.stdout.is_empty() && output.stderr.is_empty(), "{output:?}");
    for file in [
        "out/native/linux/x86-64/libpty.so",
        "out/native/linux/x86-64/pty4j-unix-spawn-helper",
        "out/native.tar",
    ] {
        assert!(dir.path().join(file).is_file(), "{file}");
    }
}

/// A failed run prints one `ERROR:` line and exits with 1.
#[test]
fn a_failed_run_prints_the_error_and_exits_with_1() {
    let Some(binary) = binary() else { return };
    let dir = testkit::TempDir::new();
    let output = run(
        &binary,
        dir.path(),
        &[
            "--library=absent-1.0.jar",
            "--native-lib=absent",
            "--platform=linux_x64",
            "--archive=out.tar",
        ],
    );
    assert_eq!(output.status.code(), Some(1), "{output:?}");
    let stderr = String::from_utf8(output.stderr).unwrap();
    assert!(stderr.starts_with("ERROR: ") && stderr.contains("absent-1.0.jar"), "{stderr}");
    assert_eq!(String::from_utf8_lossy(&output.stdout), "");
}
