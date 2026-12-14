// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The fakes of the signing tests: Mach-O and PE files around a CMS signature, the signing options, and a signing
//! client that records its arguments.
//!
//! `testdata/mac-signature.p7` is the CMS blob of `libjnidispatch.jnilib` of a JetBrains Light build for macOS, and
//! `testdata/windows-signature.p7` the PKCS #7 signature of `jnidispatch.dll` of its Windows build.
//! `testdata/windows-other-signature.p7` is the signature of `symsrv.dll` of async-profiler, of Microsoft.

use std::fs;
use std::path::Path;
#[cfg(unix)]
use std::path::PathBuf;

/// The SHA-256 fingerprint of the signer of `testdata/mac-signature.p7`: "Developer ID Application: JetBrains s.r.o.
/// (2ZEFAR8TH3)".
pub(crate) const MAC_FINGERPRINT: &str = "238ddc99a672b22d0515371724ca5fdc4affb1d454e0b443952c691db4f69a24";

/// The SHA-256 fingerprint of the signer of `testdata/windows-signature.p7`: "JetBrains s.r.o." of DigiCert.
pub(crate) const WINDOWS_FINGERPRINT: &str = "3c57cf8eb54c412bc5e0543348c0e4b3a95338496e2908938c8a450a59e859c7";

pub(crate) const MH_EXECUTE: u32 = 2;
pub(crate) const MH_OBJECT: u32 = 1;
pub(crate) const MH_DYLIB: u32 = 6;

pub(crate) fn mac_signature() -> Vec<u8> {
    fs::read(testkit::testdata("mac-signature.p7")).expect("the macOS signature")
}

pub(crate) fn windows_signature() -> Vec<u8> {
    fs::read(testkit::testdata("windows-signature.p7")).expect("the Windows signature")
}

pub(crate) fn windows_other_signature() -> Vec<u8> {
    fs::read(testkit::testdata("windows-other-signature.p7")).expect("the Windows signature of another signer")
}

/// The signature of a thin Mach-O binary: none, an ad hoc one without a CMS blob, or a CMS blob.
pub(crate) enum MachOSignature<'a> {
    None,
    AdHoc,
    Cms(&'a [u8]),
}

/// A little-endian 64-bit Mach-O binary of `file_type` with one load command at most, `LC_CODE_SIGNATURE`.
pub(crate) fn mach_o(file_type: u32, signature: &MachOSignature<'_>) -> Vec<u8> {
    let superblob = match signature {
        MachOSignature::None => None,
        MachOSignature::AdHoc => Some(superblob(&[])),
        MachOSignature::Cms(cms) => Some(superblob(cms)),
    };
    let mut data = Vec::new();
    for word in [0xfeed_facf_u32, 0x0100_000c, 0, file_type, u32::from(superblob.is_some()), 16, 0, 0] {
        data.extend(word.to_le_bytes());
    }
    if let Some(superblob) = superblob {
        let offset = u32::try_from(data.len() + 16).unwrap();
        for word in [0x1d_u32, 16, offset, u32::try_from(superblob.len()).unwrap()] {
            data.extend(word.to_le_bytes());
        }
        data.extend(superblob);
    }
    data
}

/// A code signature superblob with the signature slot. An empty `cms` gives the empty blob wrapper of an ad hoc signature.
fn superblob(cms: &[u8]) -> Vec<u8> {
    let wrapper_length = u32::try_from(8 + cms.len()).unwrap();
    let mut data = Vec::new();
    for word in [0xfade_0cc0_u32, 20 + wrapper_length, 1, 0x10000, 20, 0xfade_0b01, wrapper_length] {
        data.extend(word.to_be_bytes());
    }
    data.extend(cms);
    data
}

/// A universal binary of the thin binaries `slices`.
pub(crate) fn universal(slices: &[Vec<u8>]) -> Vec<u8> {
    let mut data = Vec::new();
    data.extend(0xcafe_babe_u32.to_be_bytes());
    data.extend(u32::try_from(slices.len()).unwrap().to_be_bytes());
    let mut offset = 8 + 20 * slices.len();
    for slice in slices {
        for word in [
            0x0100_000c_u32,
            0,
            u32::try_from(offset).unwrap(),
            u32::try_from(slice.len()).unwrap(),
            0,
        ] {
            data.extend(word.to_be_bytes());
        }
        offset += slice.len();
    }
    for slice in slices {
        data.extend(slice);
    }
    data
}

/// A PE32+ file with the PKCS #7 `signature` in its certificate table, or without a certificate table.
pub(crate) fn pe(signature: Option<&[u8]>) -> Vec<u8> {
    let mut data = vec![0_u8; 0x40];
    data[..2].copy_from_slice(b"MZ");
    data[0x3c..0x40].copy_from_slice(&0x40_u32.to_le_bytes());
    data.extend(b"PE\0\0");
    data.extend([0_u8; 20]);
    let optional = data.len();
    data.extend(vec![0_u8; 112 + 16 * 8]);
    data[optional..optional + 2].copy_from_slice(&0x20b_u16.to_le_bytes());
    if let Some(signature) = signature {
        let table = data.len().next_multiple_of(8);
        data.resize(table, 0);
        let length = u32::try_from(8 + signature.len()).unwrap();
        data.extend(length.to_le_bytes());
        data.extend(0x200_u16.to_le_bytes());
        data.extend(2_u16.to_le_bytes());
        data.extend(signature);
        data.resize(data.len().next_multiple_of(8), 0);
        let size = u32::try_from(data.len() - table).unwrap();
        let entry = optional + 112 + 4 * 8;
        data[entry..entry + 4].copy_from_slice(&u32::try_from(table).unwrap().to_le_bytes());
        data[entry + 4..entry + 8].copy_from_slice(&size.to_le_bytes());
    }
    data
}

/// The signing options of the tests, with `entitlements` as the entitlements file.
pub(crate) fn options_text(entitlements: &Path) -> String {
    format!(
        "client-version=2026.12.12\n\
         mac-content-type=application/x-mac-app-bin\n\
         mac-extension=mac_codesign_options=runtime\n\
         mac-extension=mac_codesign_identity=Developer ID Application: JetBrains s.r.o. (2ZEFAR8TH3)\n\
         mac-extension=mac_codesign_force=true\n\
         mac-entitlements={}\n\
         mac-certificate={MAC_FINGERPRINT}\n\
         mac-certificate-property=codesignMacCertificate\n\
         \n\
         windows-content-type=application/x-exe\n\
         windows-extension=jsign_replace=true\n\
         windows-certificate={WINDOWS_FINGERPRINT}\n\
         windows-certificate-property=codesignWindowsCertificate\n",
        entitlements.display()
    )
}

/// Writes a signing client into `dir` and returns its path. The client appends a line to `client.log` beside it for each
/// run: the account name, each flag but `-signed-files-dir`, and the name of the file. It writes the file with ` signed`
/// appended into the directory of `-signed-files-dir`. With `fail`, it prints a line and exits with 3.
#[cfg(unix)]
pub(crate) fn fake_client(dir: &Path, fail: bool) -> PathBuf {
    let client = dir.join("codesign-client");
    let body = if fail {
        "echo 'the service refused the file'; exit 3"
    } else {
        "{ cat \"$file\"; printf ' signed'; } > \"$out/$(basename \"$file\")\""
    };
    fs::write(
        &client,
        format!(
            "#!/bin/sh\n\
             line=\"$SERVICE_ACCOUNT_NAME\"\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) line=\"$line $arg\" ;;\n\
                 *) file=\"$arg\"; line=\"$line $(basename \"$arg\")\" ;;\n\
               esac\n\
             done\n\
             printf '%s\\n' \"$line\" >> \"$(dirname \"$0\")/client.log\"\n\
             {body}\n"
        ),
    )
    .unwrap();
    testkit::set_mode(&client, 0o755);
    client
}
