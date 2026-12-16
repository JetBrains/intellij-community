// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The signing step through `run`, with a signing client that records its arguments and appends ` signed` to a file.

use std::fs;
use std::path::PathBuf;

use testkit::TempDir;
use testkit::native::{MH_DYLIB, MachOSignature, mac_signature, mach_o, pe, windows_other_signature, windows_signature};

use super::{archive_entries_bytes, tree_files, write_jar};

use crate::run;
use crate::signing::base64;
use crate::test_support::{fake_client, options_text};

struct Fixture {
    dir: TempDir,
    unsigned: Vec<u8>,
    presigned: Vec<u8>,
    windows: WindowsFiles,
}

/// The Windows files of the jar: without a signature, with a signature of the pinned certificate, and with a signature of
/// another signer.
struct WindowsFiles {
    unsigned: Vec<u8>,
    presigned: Vec<u8>,
    other: Vec<u8>,
}

impl Fixture {
    fn new(failing_client: bool) -> Self {
        let dir = TempDir::new();
        let unsigned = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
        let presigned = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
        let windows = WindowsFiles {
            unsigned: pe(None),
            presigned: pe(Some(&windows_signature())),
            other: pe(Some(&windows_other_signature())),
        };
        write_jar(
            &dir.path().join("jna-5.14.0.jar"),
            &[
                ("com/sun/jna/Native.class", b"not really a class"),
                ("com/sun/jna/darwin-aarch64/libjnidispatch.jnilib", &unsigned),
                ("com/sun/jna/darwin-aarch64/libpresigned.dylib", &presigned),
                ("com/sun/jna/linux-x86-64/libjnidispatch.so", b"linux dispatch"),
                ("com/sun/jna/win32-x86-64/jnidispatch.dll", &windows.unsigned),
                ("com/sun/jna/win32-x86-64/presigned.dll", &windows.presigned),
                ("com/sun/jna/win32-x86-64/symsrv.dll", &windows.other),
            ],
        );
        fs::write(dir.path().join("entitlements.xml"), "<plist/>\n").unwrap();
        fs::write(dir.path().join("options.txt"), options_text(&dir.path().join("entitlements.xml"))).unwrap();
        fs::write(
            dir.path().join("credentials"),
            "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\n",
        )
        .unwrap();
        fake_client(dir.path(), failing_client);
        Self {
            dir,
            unsigned,
            presigned,
            windows,
        }
    }

    fn path(&self, relative: &str) -> PathBuf {
        self.dir.path().join(relative)
    }

    fn sign_args(&self) -> Vec<String> {
        vec![
            format!("--sign-client={}", self.dir.join("codesign-client")),
            format!("--sign-options={}", self.dir.join("options.txt")),
            format!("--sign-credentials={}", self.dir.join("credentials")),
            format!("--signed-files={}", self.dir.join("signed.txt")),
        ]
    }

    /// The list of the signed files that the last run wrote.
    fn signed_files(&self) -> String {
        fs::read_to_string(self.path("signed.txt")).unwrap()
    }

    fn run(&self, platform: &str, extra: &[String]) -> testkit::Run {
        let mut args = vec![
            format!("--library={}", self.dir.join("jna-5.14.0.jar")),
            "--native-lib=jna".to_owned(),
            format!("--platform={platform}"),
            format!("--tree={}", self.dir.join(&format!("{platform}/native"))),
            format!("--metadata-file={}", self.dir.join(&format!("{platform}.metadata.json"))),
            format!("--archive={}", self.dir.join(&format!("{platform}.tar"))),
        ];
        args.extend_from_slice(extra);
        testkit::run_tool(run, &args)
    }

    /// Each line of the client log: the account name, the flags and the name of the file.
    fn client_runs(&self) -> Vec<String> {
        let log = fs::read_to_string(self.path("client.log")).unwrap_or_default();
        log.lines().map(str::to_owned).collect()
    }
}

#[test]
fn the_tool_signs_the_unsigned_macos_files_and_writes_the_signed_bytes() {
    let fixture = Fixture::new(false);
    fixture.run("darwin_aarch64", &fixture.sign_args()).assert_success();

    let mut signed = fixture.unsigned.clone();
    signed.extend(b" signed");
    let tree = fixture.path("darwin_aarch64/native");
    assert_eq!(fs::read(tree.join("aarch64/libjnidispatch.jnilib")).unwrap(), signed);
    // A file with a CMS signature stays as it is, as `recursivelySignMacBinaries` keeps it.
    assert_eq!(fs::read(tree.join("aarch64/libpresigned.dylib")).unwrap(), fixture.presigned);
    assert_eq!(fixture.signed_files(), "aarch64/libjnidispatch.jnilib\n");
    assert_eq!(
        archive_entries_bytes(&fixture.path("darwin_aarch64.tar")),
        [
            ("aarch64/libjnidispatch.jnilib".to_owned(), signed.clone()),
            ("aarch64/libpresigned.dylib".to_owned(), fixture.presigned.clone()),
        ]
    );
    let inventory = filemeta::read(&fixture.path("darwin_aarch64.metadata.json")).unwrap();
    let library = inventory
        .iter()
        .find(|item| item.relative_path == "native/aarch64/libjnidispatch.jnilib")
        .unwrap();
    assert_eq!(
        *library,
        filemeta::inspect(&tree.join("aarch64/libjnidispatch.jnilib"), &library.relative_path).unwrap()
    );

    let entitlements = {
        use std::io::Write as _;
        let mut encoder = flate2::write::GzEncoder::new(Vec::new(), flate2::Compression::default());
        encoder.write_all(b"<plist/>\n").unwrap();
        base64(&encoder.finish().unwrap())
    };
    assert_eq!(
        fixture.client_runs(),
        [format!(
            "intellij -log-format=text -denoted-content-type=application/x-mac-app-bin \
             -extensions=mac_codesign_options=runtime,mac_codesign_identity=Developer ID Application: JetBrains s.r.o. (2ZEFAR8TH3),\
             mac_codesign_force=true,mac_codesign_entitlements={entitlements} libjnidispatch.jnilib"
        )]
    );
}

#[test]
fn the_tool_signs_each_windows_file_without_a_signature_and_no_linux_file() {
    let fixture = Fixture::new(false);
    fixture.run("windows_x64", &fixture.sign_args()).assert_success();
    let tree = fixture.path("windows_x64/native/amd64");
    assert_eq!(
        fs::read(tree.join("jnidispatch.dll")).unwrap(),
        [fixture.windows.unsigned.as_slice(), b" signed"].concat()
    );
    // A signature of any signer keeps the file, as `signWindowsBinaries` keeps it.
    assert_eq!(fs::read(tree.join("presigned.dll")).unwrap(), fixture.windows.presigned);
    assert_eq!(fs::read(tree.join("symsrv.dll")).unwrap(), fixture.windows.other);
    assert_eq!(
        fixture.client_runs(),
        ["intellij -log-format=text -denoted-content-type=application/x-exe -extensions=jsign_replace=true jnidispatch.dll"]
    );
    assert_eq!(fixture.signed_files(), "amd64/jnidispatch.dll\n");

    fixture.run("linux_x64", &fixture.sign_args()).assert_success();
    assert_eq!(
        tree_files(&fixture.path("linux_x64/native")).into_keys().collect::<Vec<_>>(),
        ["amd64/libjnidispatch.so"]
    );
    assert_eq!(
        fs::read(fixture.path("linux_x64/native/amd64/libjnidispatch.so")).unwrap(),
        b"linux dispatch"
    );
    assert_eq!(fixture.client_runs().len(), 1, "the Linux run signed a file");
    assert_eq!(fixture.signed_files(), "");
}

#[test]
fn the_tool_refuses_to_sign_without_credentials_and_writes_no_output() {
    let fixture = Fixture::new(false);
    fs::remove_file(fixture.path("credentials")).unwrap();
    fixture.run("darwin_aarch64", &fixture.sign_args()).assert_error(&format!(
        "cannot read the signing credentials {}, which must state SERVICE_ACCOUNT_NAME and SERVICE_ACCOUNT_TOKEN",
        fixture.path("credentials").display()
    ));
    fs::write(fixture.path("credentials"), "SERVICE_ACCOUNT_NAME=intellij\n").unwrap();
    fixture
        .run("darwin_aarch64", &fixture.sign_args())
        .assert_error("do not state SERVICE_ACCOUNT_TOKEN");
    assert!(!fixture.path("darwin_aarch64.tar").exists(), "a refused run wrote the archive");
    assert!(!fixture.path("darwin_aarch64.metadata.json").exists());
    assert_eq!(fixture.client_runs(), Vec::<String>::new());
}

#[test]
fn the_error_of_a_failed_client_holds_its_output() {
    let fixture = Fixture::new(true);
    fixture.run("darwin_aarch64", &fixture.sign_args()).assert_error(
        "cannot sign aarch64/libjnidispatch.jnilib: the signing client exited with exit status: 3:\nthe service refused the file",
    );
    assert!(!fixture.path("darwin_aarch64.tar").exists());
}

#[test]
fn the_signing_options_come_together() {
    let fixture = Fixture::new(false);
    let args = fixture.sign_args();
    for partial in [&args[..1], &args[1..]] {
        fixture
            .run("darwin_aarch64", partial)
            .assert_error("--sign-client, --sign-options, --sign-credentials and --signed-files are required together");
    }
    let mut args = fixture.sign_args();
    args[2] = format!("--sign-credentials={}", fixture.dir.join("darwin_aarch64.tar"));
    fixture.run("darwin_aarch64", &args).assert_error("is an input");
    let mut args = fixture.sign_args();
    args[3] = format!("--signed-files={}", fixture.dir.join("darwin_aarch64.tar"));
    fixture.run("darwin_aarch64", &args).assert_error("is named twice");
}

/// The overlay holds the signed native entries of the jar under their names in the jar, and no other entry: no class, no
/// Linux file, and no file with a signature of any signer.
#[test]
fn the_overlay_holds_the_signed_entries_of_the_jar() {
    let fixture = Fixture::new(false);
    let mut args = vec![
        format!("--library={}", fixture.dir.join("jna-5.14.0.jar")),
        format!("--overlay={}", fixture.dir.join("jna.overlay.zip")),
    ];
    args.extend(fixture.sign_args());
    testkit::run_tool(run, &args).assert_success();

    let with_suffix = |data: &[u8]| {
        let mut signed = data.to_vec();
        signed.extend(b" signed");
        signed
    };
    let overlay = jarpack::Jar::open(&fixture.path("jna.overlay.zip")).unwrap();
    let entries: Vec<(String, Vec<u8>)> = overlay
        .entries()
        .map(|entry| (entry.name.to_owned(), overlay.data(&entry).unwrap().into_owned()))
        .collect();
    assert_eq!(
        entries,
        [
            (
                "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib".to_owned(),
                with_suffix(&fixture.unsigned)
            ),
            (
                "com/sun/jna/win32-x86-64/jnidispatch.dll".to_owned(),
                with_suffix(&fixture.windows.unsigned)
            ),
        ]
    );
    assert_eq!(
        fixture.signed_files(),
        "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib\ncom/sun/jna/win32-x86-64/jnidispatch.dll\n"
    );
    assert_eq!(fixture.client_runs().len(), 2);
}

/// A jar without a native entry to sign gives an empty overlay and an empty list, and the client does not run.
#[test]
fn a_jar_without_an_unsigned_native_entry_gives_an_empty_overlay() {
    let fixture = Fixture::new(false);
    write_jar(&fixture.path("plain-1.0.jar"), &[("org/plain/Plain.class", b"class")]);
    let mut args = vec![
        format!("--library={}", fixture.dir.join("plain-1.0.jar")),
        format!("--overlay={}", fixture.dir.join("plain.overlay.zip")),
    ];
    args.extend(fixture.sign_args());
    testkit::run_tool(run, &args).assert_success();
    assert_eq!(jarpack::Jar::open(&fixture.path("plain.overlay.zip")).unwrap().entries().len(), 0);
    assert_eq!(fixture.signed_files(), "");
    assert_eq!(fixture.client_runs(), Vec::<String>::new());

    let args = [
        format!("--library={}", fixture.dir.join("plain-1.0.jar")),
        format!("--overlay={}", fixture.dir.join("plain.overlay.zip")),
    ];
    testkit::run_tool(run, &args).assert_error("--sign-client");
}
