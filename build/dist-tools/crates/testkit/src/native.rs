// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The native files of the signing tests: Mach-O and PE files around a CMS signature, and three real CMS signatures.
//!
//! `signatures/mac-signature.p7` is the CMS blob of `libjnidispatch.jnilib` of a JetBrains Focus build for macOS, and
//! `signatures/windows-signature.p7` the PKCS #7 signature of `jnidispatch.dll` of its Windows build.
//! `signatures/windows-other-signature.p7` is the signature of `symsrv.dll` of async-profiler, of Microsoft.

/// The SHA-256 fingerprint of the signer of `signatures/mac-signature.p7`: "Developer ID Application: JetBrains s.r.o.
/// (2ZEFAR8TH3)".
pub const MAC_FINGERPRINT: &str = "238ddc99a672b22d0515371724ca5fdc4affb1d454e0b443952c691db4f69a24";

/// The SHA-256 fingerprint of the signer of `signatures/windows-signature.p7`: "JetBrains s.r.o." of DigiCert.
pub const WINDOWS_FINGERPRINT: &str = "3c57cf8eb54c412bc5e0543348c0e4b3a95338496e2908938c8a450a59e859c7";

pub const MH_EXECUTE: u32 = 2;
pub const MH_OBJECT: u32 = 1;
pub const MH_DYLIB: u32 = 6;

pub fn mac_signature() -> Vec<u8> {
    include_bytes!("../signatures/mac-signature.p7").to_vec()
}

pub fn windows_signature() -> Vec<u8> {
    include_bytes!("../signatures/windows-signature.p7").to_vec()
}

pub fn windows_other_signature() -> Vec<u8> {
    include_bytes!("../signatures/windows-other-signature.p7").to_vec()
}

/// The signature of a thin Mach-O binary: none, an ad hoc one without a CMS blob, a CMS blob with hardened runtime, or
/// a CMS blob without hardened runtime.
pub enum MachOSignature<'a> {
    None,
    AdHoc,
    Cms(&'a [u8]),
    CmsWithoutHardenedRuntime(&'a [u8]),
}

/// A little-endian 64-bit Mach-O binary of `file_type` with one load command at most, `LC_CODE_SIGNATURE`.
pub fn mach_o(file_type: u32, signature: &MachOSignature<'_>) -> Vec<u8> {
    let superblob = match signature {
        MachOSignature::None => None,
        MachOSignature::AdHoc => Some(superblob(&[], false)),
        MachOSignature::Cms(cms) => Some(superblob(cms, true)),
        MachOSignature::CmsWithoutHardenedRuntime(cms) => Some(superblob(cms, false)),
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

/// A code signature superblob with a code directory slot and a signature slot. An empty `cms` gives the empty blob
/// wrapper of an ad hoc signature.
fn superblob(cms: &[u8], hardened_runtime: bool) -> Vec<u8> {
    let code_directory_length = 16_u32;
    let wrapper_length = u32::try_from(8 + cms.len()).unwrap();
    let header_length = 12 + 2 * 8;
    let flags = if hardened_runtime { 0x10000_u32 } else { 0_u32 };
    let mut data = Vec::new();
    for word in [
        0xfade_0cc0_u32,
        header_length + code_directory_length + wrapper_length,
        2,
        0,
        header_length,
        0x10000,
        header_length + code_directory_length,
        0xfade_0c02,
        code_directory_length,
        0x20400,
        flags,
        0xfade_0b01,
        wrapper_length,
    ] {
        data.extend(word.to_be_bytes());
    }
    data.extend(cms);
    data
}

/// A universal binary of the thin binaries `slices`.
pub fn universal(slices: &[Vec<u8>]) -> Vec<u8> {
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
pub fn pe(signature: Option<&[u8]>) -> Vec<u8> {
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

/// A UTF-8 PowerShell script with an optional Authenticode signature block carrying the PKCS #7 `signature`.
pub fn powershell_script(body: &str, signature: Option<&[u8]>) -> Vec<u8> {
    let mut text = body.to_owned();
    if let Some(signature) = signature {
        if !text.ends_with('\n') {
            text.push('\n');
        }
        text.push_str("\n# SIG # Begin signature block\n");
        let encoded = base64(signature);
        for chunk in encoded.as_bytes().chunks(64) {
            text.push_str("# ");
            text.push_str(std::str::from_utf8(chunk).expect("base64 is ASCII"));
            text.push('\n');
        }
        text.push_str("# SIG # End signature block\n");
    }
    text.into_bytes()
}

fn base64(bytes: &[u8]) -> String {
    const ALPHABET: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    let mut text = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for chunk in bytes.chunks(3) {
        let group = chunk
            .iter()
            .enumerate()
            .fold(0_u32, |group, (index, byte)| group | u32::from(*byte) << (16 - 8 * index));
        for position in 0..4 {
            if position <= chunk.len() {
                text.push(char::from(ALPHABET[(group >> (18 - 6 * position) & 0x3f) as usize]));
            } else {
                text.push('=');
            }
        }
    }
    text
}
