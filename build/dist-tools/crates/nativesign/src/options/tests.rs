// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::Path;

use testkit::native::{MAC_FINGERPRINT, WINDOWS_FINGERPRINT};

use crate::options::SignOptions;
use crate::test_support::options_text;

#[test]
fn the_options_give_a_profile_for_each_kind() {
    let options = SignOptions::parse(&options_text(Path::new("entitlements.xml"))).unwrap();
    assert_eq!(options.mac.content_type, "application/x-mac-app-bin");
    assert_eq!(
        options.mac.extensions,
        [
            ("mac_codesign_options".to_owned(), "runtime".to_owned()),
            (
                "mac_codesign_identity".to_owned(),
                "Developer ID Application: JetBrains s.r.o. (2ZEFAR8TH3)".to_owned()
            ),
            ("mac_codesign_force".to_owned(), "true".to_owned()),
        ]
    );
    assert_eq!(options.mac.entitlements.as_deref(), Some(Path::new("entitlements.xml")));
    assert_eq!(options.mac.certificate.fingerprint, MAC_FINGERPRINT);
    assert_eq!(options.mac.certificate.property, "codesignMacCertificate");
    assert_eq!(options.windows.content_type, "application/x-exe");
    assert_eq!(options.windows.extensions, [("jsign_replace".to_owned(), "true".to_owned())]);
    assert_eq!(options.windows.entitlements, None);
    assert_eq!(options.windows.certificate.fingerprint, WINDOWS_FINGERPRINT);
}

#[test]
fn the_options_refuse_what_the_tool_cannot_pass() {
    let valid = options_text(Path::new("entitlements.xml"));
    for (case, text, message) in [
        (
            "no client version",
            valid.replace("client-version=2026.12.12\n", ""),
            "client-version is required",
        ),
        (
            "an unknown key",
            format!("{valid}linux-content-type=x\n"),
            "line 14: unknown key linux-content-type",
        ),
        (
            "a key twice",
            format!("{valid}mac-content-type=x\n"),
            "line 14: mac-content-type is stated twice",
        ),
        ("a line without =", format!("{valid}mac\n"), "line 14: expected key=value"),
        (
            "an empty value",
            format!("{valid}mac-content-type=\n"),
            "line 14: mac-content-type has no value",
        ),
        (
            "an extension with a comma",
            format!("{valid}windows-extension=flavor=a,b\n"),
            "the value of flavor holds a comma",
        ),
        (
            "the entitlements as an extension",
            format!("{valid}mac-extension=mac_codesign_entitlements=abc\n"),
            "is not an extension of name=value",
        ),
        (
            "entitlements of Windows",
            format!("{valid}windows-entitlements=x.xml\n"),
            "unknown key windows-entitlements",
        ),
        (
            "an upper-case fingerprint",
            valid.replace(MAC_FINGERPRINT, &MAC_FINGERPRINT.to_uppercase()),
            "is not a SHA-256 fingerprint in lowercase hex",
        ),
        (
            "no pin of Windows",
            valid.replace(&format!("windows-certificate={WINDOWS_FINGERPRINT}\n"), ""),
            "windows-certificate is required",
        ),
    ] {
        testkit::require_case_error(case, SignOptions::parse(&text), message);
    }
}
