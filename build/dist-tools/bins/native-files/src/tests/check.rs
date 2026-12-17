// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;

use testkit::TempDir;
use testkit::native::{
    MAC_FINGERPRINT, MH_DYLIB, MachOSignature, WINDOWS_FINGERPRINT, mac_signature, mach_o, pe, windows_other_signature, windows_signature,
};

use crate::run;
use crate::test_support::options_text;

struct Fixture {
    dir: TempDir,
}

impl Fixture {
    fn new() -> Self {
        let fixture = Self { dir: TempDir::new() };
        fs::write(fixture.dir.path().join("entitlements.xml"), "<plist/>").unwrap();
        fs::write(
            fixture.dir.path().join("options.txt"),
            options_text(&fixture.dir.path().join("entitlements.xml")),
        )
        .unwrap();
        fixture
    }

    fn write(&self, relative: &str, data: &[u8]) {
        let path = self.dir.path().join(relative);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, data).unwrap();
    }

    /// Checks each output of `signed` with a list file that holds its signed files.
    fn check(&self, signed: &[(&str, &[&str])]) -> testkit::Run {
        let mut args = vec![
            format!("--check-signatures={}", self.dir.join("stamp.txt")),
            format!("--sign-options={}", self.dir.join("options.txt")),
        ];
        for (index, (relative, listed)) in signed.iter().enumerate() {
            let list = format!("signed-{index}.txt");
            self.write(&list, listed.iter().map(|path| format!("{path}\n")).collect::<String>().as_bytes());
            args.push(format!("--signed={}", self.dir.join(relative)));
            args.push(format!("--signed-files={}", self.dir.join(&list)));
        }
        testkit::run_tool(run, &args)
    }
}

#[test]
fn the_check_accepts_files_signed_with_the_pinned_certificates() {
    let fixture = Fixture::new();
    fixture.write(
        "darwin/native/aarch64/libjnidispatch.jnilib",
        &mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature())),
    );
    fixture.write("darwin/native/aarch64/libjnidispatch.so", b"\x7fELF, not checked");
    fixture.write("windows/native/amd64/jnidispatch.dll", &pe(Some(&windows_signature())));
    // The run kept a file of Microsoft, because it came with a signature, so the pin does not apply to it.
    fixture.write("windows/native/amd64/symsrv.dll", &pe(Some(&windows_other_signature())));
    fixture
        .check(&[
            ("darwin/native", &["aarch64/libjnidispatch.jnilib"]),
            ("windows/native", &["amd64/jnidispatch.dll"]),
        ])
        .assert_success();
    let darwin = fixture.dir.join("darwin/native");
    let windows = fixture.dir.join("windows/native");
    assert_eq!(
        fs::read_to_string(fixture.dir.path().join("stamp.txt")).unwrap(),
        format!(
            "{darwin}/aarch64/libjnidispatch.jnilib {MAC_FINGERPRINT}\n\
             {windows}/amd64/jnidispatch.dll {WINDOWS_FINGERPRINT}\n\
             {windows}/amd64/symsrv.dll kept\n"
        )
    );
}

#[test]
fn the_check_names_the_pin_of_a_file_with_another_certificate() {
    let fixture = Fixture::new();
    // The Windows certificate signs a macOS file, so its fingerprint differs from the macOS pin.
    fixture.write(
        "tree/aarch64/libjnidispatch.jnilib",
        &mach_o(MH_DYLIB, &MachOSignature::Cms(&windows_signature())),
    );
    fixture.write("tree/amd64/jnidispatch.dll", &pe(None));
    let tree = fixture.dir.join("tree");
    let list = fixture.dir.join("signed-0.txt");
    fixture
        .check(&[("tree", &["aarch64/libjnidispatch.jnilib", "amd64/gone.dll"])])
        .assert_error(&format!(
            "the signatures of the native files differ from the pins:\n\
             {tree}/aarch64/libjnidispatch.jnilib: the signer certificate is {WINDOWS_FINGERPRINT}, and codesignMacCertificate pins {MAC_FINGERPRINT}\n\
             {tree}/amd64/jnidispatch.dll: no signature\n\
             {tree}/amd64/gone.dll: listed in {list}, but the output holds no signable file of the path\n\
             When the signing service signs with a new certificate, set codesignMacCertificate to the fingerprint of the new certificate."
        ));
    assert!(!fixture.dir.path().join("stamp.txt").exists());
}

#[test]
fn the_check_reads_an_archive_and_needs_an_output() {
    let fixture = Fixture::new();
    let mut builder = tar::Builder::new(Vec::new());
    let data = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    let mut header = tar::Header::new_ustar();
    header.set_size(data.len() as u64);
    header.set_mode(0o644);
    header.set_cksum();
    builder.append_data(&mut header, "darwin/libpty.dylib", data.as_slice()).unwrap();
    fs::write(fixture.dir.path().join("native.tar"), builder.into_inner().unwrap()).unwrap();
    fixture
        .check(&[("native.tar", &[])])
        .assert_error(&format!("{}/darwin/libpty.dylib: no signature", fixture.dir.join("native.tar")));
    fixture
        .check(&[])
        .assert_error("--check-signatures needs at least one --signed output");
    let args = [
        format!("--check-signatures={}", fixture.dir.join("stamp.txt")),
        format!("--sign-options={}", fixture.dir.join("options.txt")),
        format!("--signed={}", fixture.dir.join("native.tar")),
    ];
    testkit::run_tool(run, &args).assert_error("one --signed-files list for each --signed output");
}

#[test]
fn the_check_reads_an_overlay() {
    let fixture = Fixture::new();
    let overlay = fixture.dir.path().join("sqlite.overlay.zip");
    let mut writer = jarpack::Writer::new(fs::File::create(&overlay).unwrap());
    let signed = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    writer
        .add(
            "org/sqlite/Mac/aarch64/libsqlitejdbc.dylib",
            &signed,
            crc32fast::hash(&signed),
            false,
        )
        .unwrap();
    let unsigned = pe(None);
    writer
        .add(
            "org/sqlite/Windows/x86_64/sqlitejdbc.dll",
            &unsigned,
            crc32fast::hash(&unsigned),
            false,
        )
        .unwrap();
    writer.close().unwrap();
    fixture
        .check(&[("sqlite.overlay.zip", &["org/sqlite/Mac/aarch64/libsqlitejdbc.dylib"])])
        .assert_error(&format!(
            "{}/org/sqlite/Windows/x86_64/sqlitejdbc.dll: no signature",
            fixture.dir.join("sqlite.overlay.zip")
        ));
}
