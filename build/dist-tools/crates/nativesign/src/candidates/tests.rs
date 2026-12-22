// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;

use nativesig::Kind;
use testkit::TempDir;
use testkit::native::{MH_DYLIB, MachOSignature, mach_o, pe, powershell_script};

use super::{LooseKindMode, scan_loose_file, unsigned_files};
use crate::signing::KindFilter;

const FRAMEWORK: &str = "bin/lldb/mac/aarch64/Python.framework";

/// The path of an unsigned file, its bytes and its kind outside a framework.
fn unsigned_natives() -> [(&'static str, Vec<u8>, Kind); 4] {
    [
        ("scripts/Activate.ps1", powershell_script("Write-Host ok\n", None), Kind::PowerShell),
        ("tool.exe", pe(None), Kind::Windows),
        ("tool.dll", pe(None), Kind::Windows),
        ("Python", mach_o(MH_DYLIB, &MachOSignature::AdHoc), Kind::Mac),
    ]
}

#[test]
fn unsigned_files_selects_only_mach_o_binaries_in_a_framework() {
    let dir = TempDir::new();
    let file = dir.path().join("file");
    for (name, data, kind) in unsigned_natives() {
        fs::write(&file, &data).unwrap();
        for (mode, selects_scripts) in [(LooseKindMode::Home, true), (LooseKindMode::Pool, false)] {
            let selects = |path: &str| !unsigned_files(path, &file, mode).unwrap().is_empty();
            assert_eq!(selects(&format!("{FRAMEWORK}/{name}")), kind == Kind::Mac, "{name}");
            assert_eq!(
                selects(&format!("bin/{name}")),
                selects_scripts || kind != Kind::PowerShell,
                "{name}"
            );
        }
    }
}

#[test]
fn scan_loose_file_skips_the_windows_files_of_a_framework_without_force() {
    let dir = TempDir::new();
    let file = dir.path().join("file");
    for (name, data, kind) in unsigned_natives() {
        fs::write(&file, &data).unwrap();
        for kinds in [KindFilter::All, KindFilter::Windows, KindFilter::Mac] {
            let scan = |path: &str, force| scan_loose_file(path, &file, kinds, force).unwrap().map(|(kind, _)| kind);
            let matching = kinds.matches(kind).then_some(kind);
            let in_framework = format!("{FRAMEWORK}/{name}");
            assert_eq!(scan(&format!("bin/{name}"), false), matching, "{name}");
            assert_eq!(scan(&in_framework, false), matching.filter(|kind| *kind == Kind::Mac), "{name}");
            // A forced path is an explicit request to sign.
            assert_eq!(scan(&in_framework, true), matching, "{name}");
        }
    }
}
