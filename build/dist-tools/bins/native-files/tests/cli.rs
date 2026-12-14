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

/// The signing client runs in a directory of its own, and the tool finds it by a path relative to the working directory,
/// as an action names it.
#[cfg(unix)]
#[test]
fn a_relative_signing_client_resolves_against_the_working_directory() {
    let Some(binary) = binary() else { return };
    let dir = testkit::TempDir::new();
    // A Mach-O dynamic library without a load command: the header of 32 bytes.
    let mut library = Vec::new();
    for word in [0xfeed_facf_u32, 0x0100_000c, 0, 6, 0, 0, 0, 0] {
        library.extend(word.to_le_bytes());
    }
    let mut writer = ZipWriter::new(File::create(dir.path().join("jna-5.14.0.jar")).unwrap());
    writer
        .start_file("com/sun/jna/darwin-aarch64/libjnidispatch.jnilib", SimpleFileOptions::default())
        .unwrap();
    writer.write_all(&library).unwrap();
    writer.finish().unwrap();
    let client = dir.path().join("client.sh");
    std::fs::write(
        &client,
        "#!/bin/sh\nfor arg in \"$@\"; do case \"$arg\" in -signed-files-dir=*) out=\"${arg#-signed-files-dir=}\";; -*) ;; *) file=\"$arg\";; esac; done\n\
         { cat \"$file\"; printf ' signed'; } > \"$out/$(basename \"$file\")\"\n",
    )
    .unwrap();
    testkit::set_mode(&client, 0o755);
    let zeros = "0".repeat(64);
    std::fs::write(
        dir.path().join("options.txt"),
        format!(
            "client-version=1\nmac-content-type=application/x-mac-app-bin\nmac-certificate={zeros}\nmac-certificate-property=mac\n\
             windows-content-type=application/x-exe\nwindows-certificate={zeros}\nwindows-certificate-property=windows\n"
        ),
    )
    .unwrap();
    std::fs::write(dir.path().join("credentials"), "SERVICE_ACCOUNT_NAME=a\nSERVICE_ACCOUNT_TOKEN=b\n").unwrap();
    let output = run(
        &binary,
        dir.path(),
        &[
            "--library=jna-5.14.0.jar",
            "--native-lib=jna",
            "--platform=darwin_aarch64",
            "--archive=native.tar",
            "--sign-client=client.sh",
            "--sign-options=options.txt",
            "--sign-credentials=credentials",
            "--signed-files=signed.txt",
        ],
    );
    assert!(output.status.success(), "{output:?}");
    let mut archive = tar::Archive::new(File::open(dir.path().join("native.tar")).unwrap());
    let mut entry = archive.entries().unwrap().next().unwrap().unwrap();
    let mut data = Vec::new();
    std::io::Read::read_to_end(&mut entry, &mut data).unwrap();
    library.extend(b" signed");
    assert_eq!(data, library);
    assert_eq!(
        std::fs::read_to_string(dir.path().join("signed.txt")).unwrap(),
        "aarch64/libjnidispatch.jnilib\n"
    );
}
