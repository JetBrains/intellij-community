// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::io::Read as _;
use std::path::Path;

use super::*;

fn write(path: &Path, text: &str) -> String {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, text).unwrap();
    path.to_str().unwrap().replace('\\', "/")
}

fn source_jar(path: &Path, entries: &[(&str, &str)]) -> String {
    let mut zip = zip::ZipWriter::new(File::create(path).unwrap());
    for (name, text) in entries {
        zip.start_file(*name, zip::write::SimpleFileOptions::default()).unwrap();
        zip.write_all(text.as_bytes()).unwrap();
    }
    zip.finish().unwrap();
    path.to_str().unwrap().replace('\\', "/")
}

fn read_archive(path: &Path) -> BTreeMap<String, String> {
    let mut zip = ZipArchive::new(File::open(path).unwrap()).unwrap();
    (0..zip.len())
        .map(|index| {
            let mut entry = zip.by_index(index).unwrap();
            let mut text = String::new();
            entry.read_to_string(&mut text).unwrap();
            (entry.name().unwrap().into_owned(), text)
        })
        .collect()
}

#[test]
fn the_archive_holds_the_sources_of_the_modules_of_the_layouts() {
    let dir = tempfile::tempdir().unwrap();
    let at = |path: &str| dir.path().join(path);
    let layout = write(
        &at("layout.json"),
        r#"{"plugins": [
          {"descriptorModule": "core", "entries": [
            {"kind": "module", "name": "sample", "path": "lib/a.jar"},
            {"kind": "module", "name": "closed", "path": "lib/a.jar"},
            {"kind": "projectLibrary", "name": "other", "path": "lib/a.jar"}]},
          {"descriptorModule": "frontend", "additionalFrontendOnlyPlugin": true, "entries": [
            {"kind": "module", "name": "frontend", "path": "plugins/f/lib/f.jar"}]}]}"#,
    );
    let sources = [
        format!("source={}", write(&at("module/src/A.kt"), "package com.sample")),
        format!("source={}", write(&at("module/src/gen/org/B.java"), "package org;")),
        format!("resources={}:", at("module/resources").to_str().unwrap().replace('\\', "/")),
        format!("resource={}", write(&at("module/resources/C.form"), "c")),
        format!("resource={}", write(&at("module/resources/sample.xml"), "<xml/>")),
    ];
    let library = source_jar(
        &at("library-sources.jar"),
        &[
            ("lib/L.java", "l"),
            ("lib/L.txt", "text"),
            ("module-info.java", "module"),
            ("com/sample/A.kt", "library"),
        ],
    );
    let other = write(&at("other/src/Other.kt"), "other");
    let modules = write(
        &at("modules.txt"),
        &format!(
            "module=sample\n{}\nlibrary={library}\nmodule=other\nsource={other}\nmodule=frontend\n",
            sources.join("\n")
        ),
    );
    let out = at("out/sources.zip");

    let result = testkit::run_tool(
        run,
        &[
            format!("--layout={layout}"),
            format!("--modules={modules}"),
            "--mtime=315532800".to_owned(),
            format!("--out={}", out.display()),
        ],
    );

    result.assert_success();
    let expected = [
        ("C.form", "c"),
        ("com/sample/A.kt", "package com.sample"),
        ("lib/L.java", "l"),
        ("org/B.java", "package org;"),
    ];
    assert_eq!(
        read_archive(&out),
        expected
            .into_iter()
            .map(|(name, text)| (name.to_owned(), text.to_owned()))
            .collect()
    );
}
