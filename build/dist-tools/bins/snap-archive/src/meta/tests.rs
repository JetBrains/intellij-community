// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::Path;

use appinfo::ApplicationInfo;
use testkit::{TempDir, require_error, write_file};

use super::SnapMetadata;

const DESKTOP_ENTRY: &str = "[Desktop Entry]\nName=$NAME$\nIcon=$ICON$\nExec=$SCRIPT$ %f\nComment=$COMMENT$\nStartupWMClass=$WM_CLASS$\n";

const RIDER: SnapMetadata<'_> = SnapMetadata {
    name: "rider",
    description: "A \"fast\" IDE: .NET\nand more",
    architecture: "amd64",
    base_file_name: "rider64",
};

fn application_info(directory: &Path, version: &str) -> ApplicationInfo {
    let file = directory.join("RiderApplicationInfo.xml");
    write_file(
        &file,
        format!(
            r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version {version}/>
  <company name="JetBrains s.r.o."/>
  <build number="RD-__BUILD__"/>
  <names product="Rider" fullname="JetBrains Rider" motto="An IDE for .NET &amp; games"/>
</component>"#
        ),
    );
    ApplicationInfo::load(&file, &[], None, 0).unwrap()
}

#[test]
fn a_release_is_stable() {
    let temporary = TempDir::new();
    let info = application_info(temporary.path(), r#"major="2026" minor="3.2.1""#);
    let files = RIDER.files(&info, DESKTOP_ENTRY).unwrap();
    assert_eq!(
        files,
        [
            (
                "meta/snap.yaml".to_owned(),
                r#"name: rider
version: "2026.3.2.1"
summary: "JetBrains Rider"
description: "A \"fast\" IDE: .NET\nand more"
architectures:
- amd64
base: core22
apps:
  rider:
    command: bin/rider64
confinement: classic
grade: stable
"#
                .to_owned()
            ),
            (
                "meta/gui/rider.desktop".to_owned(),
                "[Desktop Entry]\nName=JetBrains Rider\nIcon=${SNAP}/bin/rider64.png\nExec=rider %f\n\
                 Comment=An IDE for .NET & games\nStartupWMClass=jetbrains-rider\n"
                    .to_owned()
            ),
        ]
    );
}

/// The suffix of an EAP version is a part of the version, and the store takes the grade `devel` only on `edge` and `beta`.
#[test]
fn an_eap_has_its_suffix_and_the_grade_devel() {
    let temporary = TempDir::new();
    let info = application_info(temporary.path(), r#"major="2026" minor="4" eap="true" suffix="EAP 6 D""#);
    let yaml = &RIDER.files(&info, DESKTOP_ENTRY).unwrap()[0].1;
    assert!(yaml.contains("\nversion: \"2026.4-EAP-6-D\"\n"), "{yaml}");
    assert!(yaml.ends_with("\ngrade: devel\n"), "{yaml}");
}

#[test]
fn a_value_that_the_store_refuses_is_an_error() {
    let temporary = TempDir::new();
    let info = application_info(temporary.path(), r#"major="2026" minor="4""#);
    for name in [
        "Rider",
        "-rider",
        "rider--eap",
        "2026",
        "a-name-that-is-longer-than-forty-characters",
    ] {
        require_error(
            SnapMetadata { name, ..RIDER }.files(&info, DESKTOP_ENTRY),
            "is not a name of a snap",
        );
    }
    require_error(
        SnapMetadata {
            architecture: "x86_64",
            ..RIDER
        }
        .files(&info, DESKTOP_ENTRY),
        "amd64 or arm64",
    );
    require_error(RIDER.files(&info, "Name=$NAME$"), "has no $ICON$");
    let info = application_info(temporary.path(), r#"major="2026" minor="4" suffix="EAP/6""#);
    require_error(RIDER.files(&info, DESKTOP_ENTRY), "is not a version of a snap");
}
