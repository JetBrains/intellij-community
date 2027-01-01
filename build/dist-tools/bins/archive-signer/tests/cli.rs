//! The tests that run the binary as a build action does, with a script in place of the signing client.
//!
//! The tests read the path of the binary from `CARGO_BIN_EXE_archive-signer` at run time. Where the variable is absent,
//! each test skips with a message.

#![cfg(unix)]
#![expect(clippy::tests_outside_test_module, reason = "a Cargo integration test has no #[cfg(test)] module")]

use std::fs::File;
use std::path::Path;
use std::process::{Command, Output};

use zip::ZipWriter;
use zip::write::SimpleFileOptions;

/// The client gets the options in this order: the log format, the output directory, the content type, the extensions
/// and the file.
const SIGN: &str = r#"#!/bin/sh
dir=$(dirname "$0")
[ "$SERVICE_ACCOUNT_NAME:$SERVICE_ACCOUNT_TOKEN" = "robot:account-secret" ] || exit 3
echo "$3 $4 $(basename "$5")" > "$dir/call"
{ cat "$5"; printf ' signed'; } > "${2#-signed-files-dir=}/$(basename "$5")"
"#;
/// A client whose service returns the archive without a file.
const DAMAGE: &str = r#"#!/bin/sh
cp "$(dirname "$0")/damaged.zip" "${2#-signed-files-dir=}/$(basename "$5")"
"#;
const FAIL: &str = "#!/bin/sh\necho 'cannot upload the file: status 403 Forbidden' >&2\nexit 1\n";

fn write_zip(path: &Path, files: &[&str]) {
    let mut zip = ZipWriter::new(File::create(path).unwrap());
    for file in files {
        zip.start_file(*file, SimpleFileOptions::default()).unwrap();
    }
    zip.finish().unwrap();
}

fn sign(dir: &Path, client: &str) -> Option<Output> {
    let Some(binary) = std::env::var_os("CARGO_BIN_EXE_archive-signer") else {
        eprintln!("CARGO_BIN_EXE_archive-signer is not set; run `cargo test` to include the binary");
        return None;
    };
    let binary = std::path::absolute(binary).unwrap();
    testkit::write_file(dir.join("client"), client);
    testkit::set_mode(dir.join("client"), 0o755);
    testkit::write_file(
        dir.join("credentials"),
        "SERVICE_ACCOUNT_NAME=robot\nSERVICE_ACCOUNT_TOKEN=account-secret\n",
    );
    write_zip(&dir.join("mac_zip.zip"), &["A.app/a", "A.app/b"]);
    write_zip(&dir.join("damaged.zip"), &["A.app/a"]);
    std::fs::create_dir(dir.join("out")).unwrap();
    // The paths are relative, as the ones of a Bazel action are.
    let output = Command::new(binary)
        .current_dir(dir)
        .args([
            "--client=client",
            "--credentials=credentials",
            "--content-type=application/x-mac-app-zip",
        ])
        .args(["--extension=mac_codesign_force=true", "--out=out/ide.sit", "mac_zip.zip"])
        .output()
        .unwrap();
    Some(output)
}

fn outputs(dir: &Path) -> Vec<String> {
    let entries = std::fs::read_dir(dir.join("out")).unwrap();
    entries.map(|entry| entry.unwrap().file_name().into_string().unwrap()).collect()
}

#[test]
fn a_signed_archive_gets_the_name_of_the_output() {
    let dir = testkit::TempDir::new();
    let Some(output) = sign(dir.path(), SIGN) else { return };
    assert!(output.status.success(), "{output:?}");
    assert!(output.stdout.is_empty() && output.stderr.is_empty(), "{output:?}");
    assert_eq!(outputs(dir.path()), ["ide.sit"]);
    let archive = std::fs::read(dir.path().join("mac_zip.zip")).unwrap();
    assert!(!archive.ends_with(b" signed"), "the tool changed its input");
    assert_eq!(
        std::fs::read(dir.path().join("out/ide.sit")).unwrap(),
        [archive.as_slice(), b" signed"].concat()
    );
    assert_eq!(
        testkit::read_text(dir.path().join("call")),
        "-denoted-content-type=application/x-mac-app-zip -extensions=mac_codesign_force=true ide.sit\n"
    );
}

#[test]
fn a_failed_signing_leaves_no_output() {
    let dir = testkit::TempDir::new();
    let Some(output) = sign(dir.path(), FAIL) else { return };
    assert_eq!(output.status.code(), Some(1));
    let text = String::from_utf8(output.stderr).unwrap();
    assert!(text.starts_with("ERROR: mac_zip.zip: the signing client exited with "), "{text}");
    assert!(text.contains("status 403 Forbidden"), "{text}");
    assert!(!text.contains("account-secret"), "{text}");
    assert_eq!(outputs(dir.path()), Vec::<String>::new());
}

#[test]
fn a_damaged_archive_leaves_no_output() {
    let dir = testkit::TempDir::new();
    let Some(output) = sign(dir.path(), DAMAGE) else { return };
    assert_eq!(output.status.code(), Some(1));
    assert_eq!(
        String::from_utf8(output.stderr).unwrap(),
        "ERROR: mac_zip.zip: the signing service damaged 1 files of the archive:\nA.app/b is missing\n"
    );
    assert_eq!(outputs(dir.path()), Vec::<String>::new());
}
