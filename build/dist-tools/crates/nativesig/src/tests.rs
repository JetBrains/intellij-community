// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::native::{
    MAC_FINGERPRINT, MH_DYLIB, MH_EXECUTE, MH_OBJECT, MachOSignature, WINDOWS_FINGERPRINT, mac_signature, mach_o, pe, universal,
    windows_signature,
};

use crate::{HEAD_LENGTH, Kind, State, kind, may_have_kind, signer_fingerprint, state};

#[test]
fn the_fingerprint_is_the_one_of_the_signer_certificate() {
    // The macOS signature is BER with indefinite lengths, and its certificate set holds the two Apple CA certificates
    // before the signer. The Windows signature is DER, and the intermediate CA comes first.
    assert_eq!(signer_fingerprint(&mac_signature()).unwrap(), MAC_FINGERPRINT);
    assert_eq!(signer_fingerprint(&windows_signature()).unwrap(), WINDOWS_FINGERPRINT);
}

#[test]
fn a_mach_o_binary_is_signed_when_each_architecture_carries_a_cms_signature() {
    let cms = mac_signature();
    let signed = mach_o(MH_DYLIB, &MachOSignature::Cms(&cms));
    assert_eq!(kind("libjnidispatch.jnilib", &signed).unwrap(), Some(Kind::Mac));
    assert_eq!(state(Kind::Mac, &signed).unwrap(), State::Signed(vec![cms.as_slice()]));

    for unsigned in [MachOSignature::None, MachOSignature::AdHoc] {
        assert_eq!(state(Kind::Mac, &mach_o(MH_EXECUTE, &unsigned)).unwrap(), State::Unsigned);
    }

    let fat = universal(&[signed.clone(), signed.clone()]);
    assert_eq!(kind("libskiko.dylib", &fat).unwrap(), Some(Kind::Mac));
    assert_eq!(state(Kind::Mac, &fat).unwrap(), State::Signed(vec![cms.as_slice(), cms.as_slice()]));
    let half = universal(&[signed, mach_o(MH_DYLIB, &MachOSignature::AdHoc)]);
    assert_eq!(state(Kind::Mac, &half).unwrap(), State::Unsigned);
}

#[test]
fn the_content_decides_a_macos_file_and_the_name_a_windows_file() {
    // An object file carries no code signature, so no client signs it.
    assert_eq!(kind("libfoo.o", &mach_o(MH_OBJECT, &MachOSignature::None)).unwrap(), None);
    assert_eq!(
        kind("pty4j-unix-spawn-helper", &mach_o(MH_EXECUTE, &MachOSignature::None)).unwrap(),
        Some(Kind::Mac)
    );
    // A Java class file starts with the magic of a universal binary.
    let class = [0xca, 0xfe, 0xba, 0xbe, 0, 0, 0, 52, 1, 2, 3];
    assert_eq!(kind("Native.class", &class).unwrap(), None);
    assert_eq!(kind("libjnidispatch.so", b"\x7fELF").unwrap(), None);
    assert_eq!(kind("jnidispatch.dll", b"anything").unwrap(), Some(Kind::Windows));
    assert_eq!(kind("winpty-agent.exe", b"anything").unwrap(), Some(Kind::Windows));
}

#[test]
fn a_pe_file_is_signed_when_it_has_a_certificate_table() {
    let cms = windows_signature();
    assert_eq!(state(Kind::Windows, &pe(Some(&cms))).unwrap(), State::Signed(vec![cms.as_slice()]));
    assert_eq!(state(Kind::Windows, &pe(None)).unwrap(), State::Unsigned);
}

#[test]
fn a_file_that_is_not_of_its_kind_is_refused() {
    testkit::require_error(state(Kind::Windows, b"windows dispatch"), "the file is not a PE file");
    let mut truncated = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    truncated.truncate(100);
    testkit::require_error(state(Kind::Mac, &truncated), "the code signature lies outside the file");
    testkit::require_error(signer_fingerprint(b"\x30\x03\x02\x01\x01"), "cannot read the CMS signature");
}

#[test]
fn the_head_selects_each_file_that_kind_can_accept() {
    let thin = mach_o(MH_DYLIB, &MachOSignature::None);
    let fat = universal(std::slice::from_ref(&thin));
    for data in [&thin, &fat] {
        assert!(may_have_kind("libfoo.dylib", &data[..HEAD_LENGTH]));
    }
    assert!(may_have_kind("jnidispatch.dll", b""));
    assert!(may_have_kind("winpty-agent.exe", b"MZ"));
    assert!(!may_have_kind("libjnidispatch.so", b"\x7fELF"));
    assert!(!may_have_kind("readme.txt", b"ab"));
}
