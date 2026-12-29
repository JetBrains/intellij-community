// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::Write as _;
use std::path::{Path, PathBuf};

use appinfo::plugin_stamps::CompatibleBuildRange;
use jarpack::Jar;
use testkit::{TempDir, require_error, write_file};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use super::{HomeInput, Request, run};

const APP_INFO_MODULE: &str = "intellij.product.customization";
const PLUGIN_MODULE: &str = "intellij.my.plugin";
const PLUGIN_ID: &str = "my.plugin";
const CONTENT_MODULE: &str = "intellij.my.plugin.optional";
const STAMPED_DESCRIPTOR: &str = "<idea-plugin>\n  <id>my.plugin</id>\n  <version>271.12.0-IJ</version>\n  <idea-version since-build=\"271.12\" until-build=\"271.12\" />\n</idea-plugin>";
const HELP_MODULE: &str = "intellij.platform.builtInHelp";

pub(crate) fn write_jar(path: &Path, entries: &[(&str, &[u8])]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    let mut writer = ZipWriter::new(File::create(path).unwrap());
    let options = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
    for (name, data) in entries {
        writer.start_file(*name, options).unwrap();
        writer.write_all(data).unwrap();
    }
    writer.finish().unwrap();
}

pub(crate) fn read_jar_entries(path: &Path) -> BTreeMap<String, Vec<u8>> {
    let jar = Jar::open(path).unwrap();
    jar.entries()
        .map(|entry| (entry.name.to_owned(), jar.data(&entry).unwrap().into_owned()))
        .collect()
}

pub(crate) fn has_index_entry(path: &Path) -> bool {
    let mut archive = zip::ZipArchive::new(File::open(path).unwrap()).unwrap();
    archive.by_name("__index__").is_ok()
}

fn sample_layout() -> String {
    format!(
        r#"{{"plugins": [
  {{"descriptorModule": "{APP_INFO_MODULE}", "additionalFrontendOnlyPlugin": false, "entries": [
    {{"kind": "module", "name": "{APP_INFO_MODULE}", "path": "lib/product.jar", "relativeOutputFile": "product.jar"}},
    {{"kind": "module", "name": "intellij.platform.util", "path": "lib/util.jar", "relativeOutputFile": "util.jar"}}
  ]}},
  {{"descriptorModule": "{PLUGIN_MODULE}", "additionalFrontendOnlyPlugin": false, "entries": [
    {{"kind": "module", "name": "{PLUGIN_MODULE}", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar"}},
    {{"kind": "moduleLibrary", "name": "{PLUGIN_MODULE}", "path": "plugins/my/lib/my.jar", "relativeOutputFile": "my.jar"}},
    {{"kind": "module", "name": "{CONTENT_MODULE}", "path": "plugins/my/lib/modules/optional.jar", "relativeOutputFile": "modules/optional.jar"}}
  ]}},
  {{"descriptorModule": "{HELP_MODULE}", "additionalFrontendOnlyPlugin": false, "entries": [
    {{"kind": "module", "name": "{HELP_MODULE}", "path": "plugins/help/lib/help.jar", "relativeOutputFile": "help.jar"}}
  ]}},
  {{"descriptorModule": "intellij.frontend.customization", "additionalFrontendOnlyPlugin": true, "entries": [
    {{"kind": "module", "name": "intellij.frontend.customization", "relativeOutputFile": "frontend.jar"}}
  ]}}
]}}"#
    )
}

/// The request of the sample layout, for the plugin with the suffix `-IJ` and the build 271.12.
fn request(root: &Path, home: HomeInput, options: Option<PathBuf>, bases: Vec<PathBuf>) -> Request {
    let layout = root.join("layout.json");
    write_file(&layout, sample_layout());
    let plugin_stamps = root.join("plugin-stamps.txt");
    write_file(&plugin_stamps, format!("{PLUGIN_MODULE}\t-IJ\t\n"));
    Request {
        options,
        layout,
        application_info_module: APP_INFO_MODULE.to_owned(),
        home,
        bases,
        plugin_stamps,
        build_number: "271.12".to_owned(),
        compatible_build_range: CompatibleBuildRange::Exact,
        out: root.join("out"),
    }
}

fn write_options(dir: &Path) {
    let files = [
        ("com.intellij", "p-com.intellij-searchableOptions.json"),
        (PLUGIN_ID, "p-my.plugin-searchableOptions.json"),
        (CONTENT_MODULE, "m-intellij.my.plugin.optional-searchableOptions.json"),
        ("help", "p-help-searchableOptions.json"),
    ];
    let mut index = serde_json::Map::new();
    for (key, file) in files {
        write_file(dir.join(file), file);
        index.insert(key.to_owned(), serde_json::json!([{"file": file, "size": file.len(), "hash": 1}]));
    }
    write_file(dir.join("content.json"), serde_json::to_string(&index).unwrap());
}

#[test]
fn injects_options_into_home_and_base_jars_with_index() {
    let temp = TempDir::new();
    let home = temp.path().join("home");
    write_jar(&home.join("lib/product.jar"), &[("a.txt", b"product")]);
    write_jar(&home.join("lib/util.jar"), &[("b.txt", b"util")]);
    write_jar(
        &home.join("plugins/my/lib/my.jar"),
        &[(
            "META-INF/plugin.xml",
            b"<idea-plugin><name>My</name><id>my.plugin</id></idea-plugin>",
        )],
    );
    write_jar(
        &home.join("plugins/my/lib/modules/optional.jar"),
        &[("intellij.my.plugin.optional.xml", b"<idea-plugin/>")],
    );
    write_jar(
        &home.join("plugins/help/lib/help.jar"),
        &[("META-INF/plugin.xml", b"<idea-plugin><id>help</id></idea-plugin>")],
    );

    let base = temp.path().join("base");
    write_jar(
        &base.join("plugins/my/lib/my.jar"),
        &[
            ("META-INF/plugin.xml", b"<idea-plugin><id>my.plugin</id></idea-plugin>"),
            ("scrambled.txt", b"zkm"),
        ],
    );
    write_jar(&base.join("lib/cs.jar"), &[("c.txt", b"zkm")]);

    let options = temp.path().join("options");
    write_options(&options);
    let out = temp.path().join("out");

    let report = run(&request(temp.path(), HomeInput::Directory(home), Some(options), vec![base])).unwrap();
    assert_eq!(report.injected_jars, 3);
    assert_eq!(report.stamped_plugins, 1);

    // Core jar got com.intellij options + __index__.
    assert!(has_index_entry(&out.join("lib/product.jar")));
    assert_eq!(
        read_jar_entries(&out.join("lib/product.jar")),
        BTreeMap::from([
            ("a.txt".to_owned(), b"product".to_vec()),
            (
                "p-com.intellij-searchableOptions.json".to_owned(),
                b"p-com.intellij-searchableOptions.json".to_vec()
            ),
        ])
    );

    // Untouched jars are absent from output tree.
    assert!(!out.join("lib/util.jar").exists());
    assert!(!out.join("plugins/help/lib/help.jar").exists());

    // Base-only jar stays intact.
    assert_eq!(
        read_jar_entries(&out.join("lib/cs.jar")),
        BTreeMap::from([("c.txt".to_owned(), b"zkm".to_vec())])
    );

    // Base jar got options injected on top of scrambled bytes.
    assert!(has_index_entry(&out.join("plugins/my/lib/my.jar")));
    assert_eq!(
        read_jar_entries(&out.join("plugins/my/lib/my.jar")),
        BTreeMap::from([
            ("META-INF/plugin.xml".to_owned(), STAMPED_DESCRIPTOR.as_bytes().to_vec()),
            (
                "p-my.plugin-searchableOptions.json".to_owned(),
                b"p-my.plugin-searchableOptions.json".to_vec()
            ),
            ("scrambled.txt".to_owned(), b"zkm".to_vec()),
        ])
    );

    // Content module jar got its module options.
    assert!(has_index_entry(&out.join("plugins/my/lib/modules/optional.jar")));
    assert_eq!(
        read_jar_entries(&out.join("plugins/my/lib/modules/optional.jar")),
        BTreeMap::from([
            ("intellij.my.plugin.optional.xml".to_owned(), b"<idea-plugin/>".to_vec()),
            (
                "m-intellij.my.plugin.optional-searchableOptions.json".to_owned(),
                b"m-intellij.my.plugin.optional-searchableOptions.json".to_vec()
            ),
        ])
    );
}

#[test]
fn resolves_jars_from_home_spec_including_directory_runfiles() {
    let temp = TempDir::new();
    let product_jar = temp.path().join("artifacts/product.jar");
    write_jar(&product_jar, &[("a.txt", b"product")]);
    let plugin_tree = temp.path().join("artifacts/my-tree");
    write_jar(
        &plugin_tree.join("lib/my.jar"),
        &[(
            "META-INF/plugin.xml",
            b"<idea-plugin><vendor><name>JetBrains</name></vendor><name>my.plugin</name></idea-plugin>",
        )],
    );
    write_jar(
        &plugin_tree.join("lib/modules/optional.jar"),
        &[("intellij.my.plugin.optional.xml", b"<idea-plugin/>")],
    );

    let local_layout = temp.path().join("local-layout.json");
    write_file(
        &local_layout,
        serde_json::json!({
            "version": 1,
            "files": [
                {"path": "lib/product.jar", "runfile": "_main/product.jar", "symlinkTarget": null, "executable": false, "mode": null},
                {"path": "plugins/my/lib/my.jar", "runfile": "_main/my-tree/lib/my.jar", "symlinkTarget": null, "executable": false, "mode": null},
                {"path": "plugins/my/lib/modules/optional.jar", "runfile": "_main/my-tree/lib/modules/optional.jar", "symlinkTarget": null, "executable": false, "mode": null}
            ],
            "metadata": []
        })
        .to_string(),
    );

    let home_spec = temp.path().join("home-spec.json");
    write_file(
        &home_spec,
        serde_json::json!({
            "layout": local_layout,
            "runfiles": {"_main/product.jar": product_jar},
            "directoryRunfiles": {"_main/my-tree": plugin_tree}
        })
        .to_string(),
    );

    let options = temp.path().join("options");
    write_options(&options);
    let out = temp.path().join("out");

    let report = run(&request(temp.path(), HomeInput::Spec(home_spec), Some(options), Vec::new())).unwrap();
    assert_eq!(report.injected_jars, 3);
    assert!(read_jar_entries(&out.join("lib/product.jar")).contains_key("p-com.intellij-searchableOptions.json"));
    assert!(read_jar_entries(&out.join("plugins/my/lib/my.jar")).contains_key("p-my.plugin-searchableOptions.json"));
    assert!(
        read_jar_entries(&out.join("plugins/my/lib/modules/optional.jar"))
            .contains_key("m-intellij.my.plugin.optional-searchableOptions.json")
    );
}

#[test]
fn rejects_existing_searchable_options_entry_and_conflicting_base_trees() {
    let temp = TempDir::new();
    let home = temp.path().join("home");
    write_jar(
        &home.join("lib/product.jar"),
        &[("p-com.intellij-searchableOptions.json", b"existing")],
    );
    let options = temp.path().join("options");
    write_options(&options);
    write_jar(
        &home.join("plugins/my/lib/my.jar"),
        &[("META-INF/plugin.xml", b"<idea-plugin><id>my.plugin</id></idea-plugin>")],
    );
    write_jar(&home.join("plugins/my/lib/modules/optional.jar"), &[("a.txt", b"a")]);
    let err = run(&request(
        temp.path(),
        HomeInput::Directory(home.clone()),
        Some(options.clone()),
        Vec::new(),
    ))
    .unwrap_err();
    assert!(format!("{err:#}").contains("is already present in"), "{err:#}");

    let base_a = temp.path().join("base-a");
    let base_b = temp.path().join("base-b");
    write_jar(&base_a.join("lib/cs.jar"), &[("a.txt", b"a")]);
    write_jar(&base_b.join("lib/cs.jar"), &[("b.txt", b"b")]);
    let mut conflict = request(temp.path(), HomeInput::Directory(home), Some(options), vec![base_a, base_b]);
    conflict.out = temp.path().join("out-conflict");
    let err = run(&conflict).unwrap_err();
    assert!(format!("{err:#}").contains("two base trees both provide"), "{err:#}");
}

/// Without options, the step still stamps each plugin. The other jars and the other entries stay as they are.
#[test]
fn stamps_a_plugin_without_searchable_options() {
    let temp = TempDir::new();
    let home = temp.path().join("home");
    write_jar(
        &home.join("plugins/my/lib/my.jar"),
        &[
            ("a/A.class", b"a"),
            (
                "META-INF/plugin.xml",
                b"<idea-plugin>\n  <version>@snapshot@</version>\n  <id>my.plugin</id>\n  <description><![CDATA[<b>text</b>]]></description>\n</idea-plugin>",
            ),
        ],
    );
    let report = run(&request(temp.path(), HomeInput::Directory(home), None, Vec::new())).unwrap();
    assert_eq!((report.injected_jars, report.stamped_plugins), (0, 1));

    let out = temp.path().join("out");
    let jar = out.join("plugins/my/lib/my.jar");
    assert!(has_index_entry(&jar));
    let entries = read_jar_entries(&jar);
    assert_eq!(entries["a/A.class"], b"a");
    assert_eq!(
        String::from_utf8(entries["META-INF/plugin.xml"].clone()).unwrap(),
        "<idea-plugin>\n  <version>271.12.0-IJ</version>\n  <idea-version since-build=\"271.12\" until-build=\"271.12\" />\n  <id>my.plugin</id>\n  <description><![CDATA[<b>text</b>]]></description>\n</idea-plugin>"
    );
    assert!(!out.join("lib").exists());
    assert!(!out.join("plugins/help").exists());
    assert!(!out.join("plugins/my/lib/modules").exists());
}

#[test]
fn rejects_a_plugin_without_a_row_or_a_main_jar() {
    let temp = TempDir::new();
    let home = temp.path().join("home");
    write_jar(
        &home.join("plugins/my/lib/my.jar"),
        &[("META-INF/plugin.xml", b"<idea-plugin><id>my.plugin</id></idea-plugin>")],
    );
    let without_row = request(temp.path(), HomeInput::Directory(home), None, Vec::new());
    write_file(&without_row.plugin_stamps, "intellij.other\t\t\n");
    require_error(run(&without_row), &format!("has no line of the bundled plugin {PLUGIN_MODULE}"));

    let without_jar = request(temp.path(), HomeInput::Directory(temp.path().join("home")), None, Vec::new());
    write_file(
        &without_jar.layout,
        sample_layout().replace(
            &format!(r#""kind": "module", "name": "{PLUGIN_MODULE}""#),
            r#""kind": "module", "name": "intellij.renamed""#,
        ),
    );
    require_error(run(&without_jar), &format!("the plugin {PLUGIN_MODULE} has 0 main jars"));
}
