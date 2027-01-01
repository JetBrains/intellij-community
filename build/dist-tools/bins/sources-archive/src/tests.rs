// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::io::Read as _;
use std::path::Path;

use super::*;
use crate::iml::SourceRoot;

const IML: &str = r#"<?xml version="1.0" encoding="UTF-8"?>
<module type="JAVA_MODULE" version="4">
  <component name="NewModuleRootManager">
    <content url="file://$MODULE_DIR$">
      <sourceFolder url="file://$MODULE_DIR$/src" isTestSource="false" packagePrefix="com.sample" />
      <sourceFolder url="file://$MODULE_DIR$/src/gen" isTestSource="false" />
      <sourceFolder url="file://$MODULE_DIR$/testSrc" isTestSource="true" />
      <sourceFolder url="file://$MODULE_DIR$/resources" type="java-resource" />
      <sourceFolder url="file://$MODULE_DIR$/testResources" type="java-test-resource" />
      <sourceFolder url="file://$MODULE_DIR$/../shared/src" isTestSource="false" />
    </content>
  </component>
</module>
"#;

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
fn production_roots_have_their_prefix_and_no_parent_segment() {
    let root = |path: &str, prefix: &str| SourceRoot {
        path: path.to_owned(),
        prefix: prefix.to_owned(),
    };
    assert_eq!(
        iml::source_roots(IML, "external/community+/module").unwrap(),
        [
            root("external/community+/module/src", "com/sample"),
            root("external/community+/module/src/gen", ""),
            root("external/community+/module/resources", ""),
            root("external/community+/shared/src", ""),
        ]
    );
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
    let iml = write(&at("module/sample.iml"), IML);
    let sources = [
        write(&at("module/src/A.kt"), "a"),
        write(&at("module/src/gen/org/B.java"), "b"),
        write(&at("module/resources/C.form"), "c"),
        write(&at("module/resources/sample.xml"), "<xml/>"),
        write(&at("shared/src/D.groovy"), "d"),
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
            "module=sample\niml={iml}\n{}library={library}\nmodule=other\niml={iml}\nsource={other}\nmodule=frontend\niml={iml}\n",
            sources.iter().map(|source| format!("source={source}\n")).collect::<String>()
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
        ("D.groovy", "d"),
        ("com/sample/A.kt", "a"),
        ("lib/L.java", "l"),
        ("org/B.java", "b"),
    ];
    assert_eq!(
        read_archive(&out),
        expected
            .into_iter()
            .map(|(name, text)| (name.to_owned(), text.to_owned()))
            .collect()
    );
}

#[test]
fn a_source_file_outside_the_roots_fails() {
    let dir = tempfile::tempdir().unwrap();
    let at = |path: &str| dir.path().join(path);
    let layout = write(
        &at("layout.json"),
        r#"{"plugins": [{"entries": [{"kind": "module", "name": "sample"}]}]}"#,
    );
    let iml = write(&at("module/sample.iml"), IML);
    let source = write(&at("module/build/A.kt"), "a");
    let modules = write(&at("modules.txt"), &format!("module=sample\niml={iml}\nsource={source}\n"));

    let result = testkit::run_tool(
        run,
        &[
            format!("--layout={layout}"),
            format!("--modules={modules}"),
            "--mtime=0".to_owned(),
            format!("--out={}", at("sources.zip").display()),
        ],
    );

    result.assert_error(&format!("{source} of the module sample is below no source root of {iml}"));
}
