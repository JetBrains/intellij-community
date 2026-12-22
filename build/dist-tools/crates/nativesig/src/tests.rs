// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::borrow::Cow;

use testkit::native::{
    MAC_FINGERPRINT, MH_DYLIB, MH_EXECUTE, MH_OBJECT, MachOSignature, WINDOWS_FINGERPRINT, mac_signature, mach_o, pe, powershell_script,
    universal, windows_signature,
};

use crate::{
    HEAD_LENGTH, Kind, State, candidate_kind, home_kind, is_in_framework, kind, may_have_home_kind, may_have_kind, signer_fingerprint,
    state,
};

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
    assert_eq!(
        state(Kind::Mac, &signed).unwrap(),
        State::Signed(vec![Cow::Borrowed(cms.as_slice())])
    );

    for unsigned in [MachOSignature::None, MachOSignature::AdHoc] {
        assert_eq!(state(Kind::Mac, &mach_o(MH_EXECUTE, &unsigned)).unwrap(), State::Unsigned);
    }

    // An executable requires hardened runtime (`CS_RUNTIME`), while a dynamic library does not.
    let exec_signed = mach_o(MH_EXECUTE, &MachOSignature::Cms(&cms));
    assert_eq!(
        state(Kind::Mac, &exec_signed).unwrap(),
        State::Signed(vec![Cow::Borrowed(cms.as_slice())])
    );
    let exec_no_runtime = mach_o(MH_EXECUTE, &MachOSignature::CmsWithoutHardenedRuntime(&cms));
    assert_eq!(state(Kind::Mac, &exec_no_runtime).unwrap(), State::Unsigned);
    let dylib_no_runtime = mach_o(MH_DYLIB, &MachOSignature::CmsWithoutHardenedRuntime(&cms));
    assert_eq!(
        state(Kind::Mac, &dylib_no_runtime).unwrap(),
        State::Signed(vec![Cow::Borrowed(cms.as_slice())])
    );

    let fat = universal(&[signed.clone(), signed.clone()]);
    assert_eq!(kind("libskiko.dylib", &fat).unwrap(), Some(Kind::Mac));
    assert_eq!(
        state(Kind::Mac, &fat).unwrap(),
        State::Signed(vec![Cow::Borrowed(cms.as_slice()), Cow::Borrowed(cms.as_slice())])
    );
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
    // Plain `kind` ignores `.ps1`; `home_kind` selects only `bin/*.ps1`, and `candidate_kind` accepts `.ps1`.
    assert_eq!(kind("defender-exclusions.ps1", b"Write-Host ok").unwrap(), None);
    assert_eq!(
        home_kind("bin/defender-exclusions.ps1", b"Write-Host ok").unwrap(),
        Some(Kind::PowerShell)
    );
    assert_eq!(home_kind("plugins/python/Activate.ps1", b"Write-Host ok").unwrap(), None);
    assert_eq!(
        candidate_kind("defender-exclusions.ps1", b"Write-Host ok").unwrap(),
        Some(Kind::PowerShell)
    );
}

#[test]
fn a_framework_holds_no_windows_file() {
    let framework = "bin/lldb/mac/aarch64/Python.framework";
    for file in [
        "lib/python3.12/venv/scripts/common/Activate.ps1",
        "lib/t64.exe",
        "lib/tool.dll",
        "tool.exe",
    ] {
        let path = format!("{framework}/{file}");
        assert_eq!(home_kind(&path, &pe(None)).unwrap(), None, "{path}");
        assert!(!may_have_home_kind(&path, b"MZ\x90\0"), "{path}");
    }

    // Apple refuses an unsigned Mach-O binary, so a framework keeps its Mach-O candidates. The content decides them.
    let binary = mach_o(MH_DYLIB, &MachOSignature::None);
    for file in ["Python", "lib/tool.dll"] {
        let path = format!("{framework}/{file}");
        assert_eq!(home_kind(&path, &binary).unwrap(), Some(Kind::Mac), "{path}");
        assert!(may_have_home_kind(&path, &binary[..HEAD_LENGTH]), "{path}");
    }

    // Only a directory whose name ends with `.framework` is a framework.
    for path in [
        "bin/defender-exclusions.ps1",
        "bin/framework/a.ps1",
        "bin/a.framework.d/a.ps1",
        "bin/a.framework.ps1",
    ] {
        assert_eq!(home_kind(path, b"Write-Host ok").unwrap(), Some(Kind::PowerShell), "{path}");
        assert!(may_have_home_kind(path, b"Writ"), "{path}");
    }
    assert!(is_in_framework("Python.framework/tool.exe"));
    assert!(!is_in_framework("lib/Python.framework"));
}

#[test]
fn a_pe_file_is_signed_when_it_has_a_certificate_table() {
    let cms = windows_signature();
    assert_eq!(
        state(Kind::Windows, &pe(Some(&cms))).unwrap(),
        State::Signed(vec![Cow::Borrowed(cms.as_slice())])
    );
    assert_eq!(state(Kind::Windows, &pe(None)).unwrap(), State::Unsigned);
}

#[test]
fn a_powershell_script_is_signed_when_it_has_a_signature_block() {
    let cms = windows_signature();
    let unsigned = powershell_script("Write-Host ok\n", None);
    assert_eq!(state(Kind::PowerShell, &unsigned).unwrap(), State::Unsigned);

    let signed = powershell_script("Write-Host ok\n", Some(&cms));
    let State::Signed(signatures) = state(Kind::PowerShell, &signed).unwrap() else {
        panic!("expected signed PowerShell script");
    };
    assert_eq!(signatures.len(), 1);
    assert_eq!(signatures[0].as_ref(), cms.as_slice());
    assert_eq!(signer_fingerprint(&signatures[0]).unwrap(), WINDOWS_FINGERPRINT);

    // UTF-16LE with BOM is also accepted.
    let text = String::from_utf8(signed).unwrap();
    let mut utf16 = vec![0xff, 0xfe];
    for unit in text.encode_utf16() {
        utf16.extend(unit.to_le_bytes());
    }
    assert_eq!(state(Kind::PowerShell, &utf16).unwrap(), State::Signed(vec![Cow::Owned(cms)]));

    testkit::require_error(
        state(Kind::PowerShell, b"# SIG # Begin signature block\n# AAAA\n"),
        "has no end marker",
    );
    testkit::require_error(
        state(
            Kind::PowerShell,
            b"# SIG # Begin signature block\n# !!!\n# SIG # End signature block\n",
        ),
        "not valid base64",
    );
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
    assert!(!may_have_kind("defender-exclusions.ps1", b"<#"));
    assert!(may_have_home_kind("bin/defender-exclusions.ps1", b"<#"));
    assert!(!may_have_home_kind("plugins/python/Activate.ps1", b"<#"));
}
