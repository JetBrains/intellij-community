// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::{self, Cursor, Read as _};
use std::path::Path;

use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use testkit::{TempDir, write_file};

use super::{HelpPlugin, help_plugin_xml, write_help_plugin};

fn write_sample_jar(path: &Path, entries: &[(&str, &[u8])]) {
    let file = File::create(path).unwrap();
    let mut zip = ZipWriter::new(file);
    let options = SimpleFileOptions::default().compression_method(zip::CompressionMethod::Stored);
    for (name, bytes) in entries {
        zip.start_file(*name, options).unwrap();
        io::Write::write_all(&mut zip, bytes).unwrap();
    }
    zip.finish().unwrap();
}

#[test]
fn help_plugin_xml_matches_kotlin_template() {
    let version = "263.7307.150.1";
    let build_number = "263.7307.150";
    let product_name = "IntelliJ IDEA";
    let xml = help_plugin_xml(version, build_number, product_name);

    let kt_path = std::env::var_os("BUILT_IN_HELP_PLUGIN_KT").map_or_else(
        || {
            let manifest_dir = std::env::var_os("CARGO_MANIFEST_DIR").expect("BUILT_IN_HELP_PLUGIN_KT or CARGO_MANIFEST_DIR must be set");
            Path::new(&manifest_dir).join("../../../../platform/build-scripts/src/org/jetbrains/intellij/build/impl/BuiltInHelpPlugin.kt")
        },
        std::path::PathBuf::from,
    );
    let kt_source = fs::read_to_string(&kt_path).unwrap_or_else(|err| panic!("cannot read {}: {err}", kt_path.display()));
    let fn_start = kt_source
        .find("internal fun helpPluginXml(")
        .expect("BuiltInHelpPlugin.kt must define helpPluginXml");
    let template_start = kt_source[fn_start..]
        .find("return \"\"\"")
        .map(|offset| fn_start + offset + "return \"\"\"".len())
        .expect("helpPluginXml must return a triple-quoted template");
    let template_end = kt_source[template_start..]
        .find("\"\"\"")
        .map(|offset| template_start + offset)
        .expect("helpPluginXml template must be closed");
    let kt_rendered = kt_source[template_start..template_end]
        .replace("$pluginName", "IntelliJ IDEA Help")
        .replace("$pluginId", "bundled-intellij-idea-help")
        .replace("$version", version)
        .replace("$buildNumber", build_number)
        .replace("$productName", product_name)
        .replace("$productModuleDep", "com.intellij.modules.idea");

    assert_eq!(xml, kt_rendered);
}

#[test]
fn write_help_plugin_excludes_indexer_and_packs_assets_and_libs() {
    let temp = TempDir::new();
    let app_info = temp.path().join("GoLandApplicationInfo.xml");
    write_file(
        &app_info,
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="true"/>
  <company name="JetBrains s.r.o."/>
  <build number="GO-__BUILD__" date="__BUILD_DATE__"/>
  <names product="GoLand" script="goland"/>
</component>"#,
    );
    let main_jar = temp.path().join("built-in-help.jar");
    write_sample_jar(
        &main_jar,
        &[
            ("com/jetbrains/builtInHelp/BuiltInHelpManager.class", b"mgr"),
            ("com/jetbrains/builtInHelp/indexer/HelpIndexer.class", b"idx"),
            ("messages/BuiltInHelpBundle.properties", b"title=Help"),
            ("META-INF/plugin.xml", b"<idea-plugin/>"),
        ],
    );
    let lib_jar = temp.path().join("lucene-codecs-10.6.1.jar");
    write_sample_jar(&lib_jar, &[("org/apache/lucene/Marker.class", b"lib")]);

    let topics = temp.path().join("topics");
    write_file(topics.join("app.js"), "console.log('help');");
    write_file(topics.join("intro.html"), "<html><body>intro</body></html>");
    let images = temp.path().join("images");
    write_file(images.join("logo.png"), "png-bytes");
    let search = temp.path().join("search");
    write_file(search.join("rlist"), "_0.cfe\n");
    write_file(search.join("_0.cfe"), "index");
    let zh_topics = temp.path().join("zh-cn/topics");
    write_file(zh_topics.join("intro.html"), "<html><body>zh</body></html>");
    let zh_search = temp.path().join("zh-cn/search");
    write_file(zh_search.join("rlist"), "_0.cfe\n");

    let out = temp.path().join("GoLandHelp.zip");
    write_help_plugin(&HelpPlugin {
        application_info: &app_info,
        build_number: "271.4694",
        expected_directory: Some("GoLandHelp"),
        main_jar: &main_jar,
        lib_jars: &[lib_jar],
        topics: &topics,
        images: Some(&images),
        search: &search,
        zh_cn_topics: Some(&zh_topics),
        zh_cn_search: Some(&zh_search),
        out: &out,
    })
    .unwrap();

    let mut archive = zip::ZipArchive::new(File::open(&out).unwrap()).unwrap();
    let names: Vec<String> = (0..archive.len()).map(|i| archive.by_index(i).unwrap().name().to_owned()).collect();
    assert_eq!(
        names,
        vec![
            "GoLandHelp/lib/goland-help.jar",
            "GoLandHelp/lib/help-goland-assets.jar",
            "GoLandHelp/lib/lucene-codecs-10.6.1.jar",
        ]
    );

    // Check main jar: indexer excluded, stamped plugin.xml present, bundle kept.
    let mut main_bytes = Vec::new();
    archive
        .by_name("GoLandHelp/lib/goland-help.jar")
        .unwrap()
        .read_to_end(&mut main_bytes)
        .unwrap();
    let mut main_archive = zip::ZipArchive::new(Cursor::new(main_bytes)).unwrap();
    main_archive
        .by_name("com/jetbrains/builtInHelp/indexer/HelpIndexer.class")
        .unwrap_err();
    main_archive.by_name("com/jetbrains/builtInHelp/BuiltInHelpManager.class").unwrap();
    main_archive.by_name("messages/BuiltInHelpBundle.properties").unwrap();
    let mut xml = String::new();
    main_archive
        .by_name("META-INF/plugin.xml")
        .unwrap()
        .read_to_string(&mut xml)
        .unwrap();
    assert_eq!(xml, help_plugin_xml("271.4694.0", "271.4694", "GoLand"));

    // Check assets jar: topics, images, search, zh-cn/topics, zh-cn/search, no __index__.
    let mut assets_bytes = Vec::new();
    archive
        .by_name("GoLandHelp/lib/help-goland-assets.jar")
        .unwrap()
        .read_to_end(&mut assets_bytes)
        .unwrap();
    let mut assets_archive = zip::ZipArchive::new(Cursor::new(assets_bytes)).unwrap();
    let asset_names: Vec<String> = (0..assets_archive.len())
        .map(|i| assets_archive.by_index(i).unwrap().name().to_owned())
        .collect();
    assert_eq!(
        asset_names,
        vec![
            "images/logo.png",
            "search/_0.cfe",
            "search/rlist",
            "topics/app.js",
            "topics/intro.html",
            "zh-cn/search/rlist",
            "zh-cn/topics/intro.html",
        ]
    );
    assets_archive.by_name("__index__").unwrap_err();

    // Deterministic output on a second run.
    let out_second = temp.path().join("GoLandHelp-second.zip");
    write_help_plugin(&HelpPlugin {
        application_info: &app_info,
        build_number: "271.4694",
        expected_directory: Some("GoLandHelp"),
        main_jar: &main_jar,
        lib_jars: &[temp.path().join("lucene-codecs-10.6.1.jar")],
        topics: &topics,
        images: Some(&images),
        search: &search,
        zh_cn_topics: Some(&zh_topics),
        zh_cn_search: Some(&zh_search),
        out: &out_second,
    })
    .unwrap();
    assert_eq!(fs::read(&out).unwrap(), fs::read(&out_second).unwrap());
}

#[test]
fn write_help_plugin_fails_on_expected_directory_mismatch() {
    let temp = TempDir::new();
    let app_info = temp.path().join("LightApplicationInfo.xml");
    write_file(
        &app_info,
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="true"/>
  <company name="JetBrains s.r.o."/>
  <build number="JB-__BUILD__" date="__BUILD_DATE__"/>
  <names product="JetBrains" fullname="JetBrains IDE" script="jetbrains"/>
</component>"#,
    );
    let main_jar = temp.path().join("built-in-help.jar");
    write_sample_jar(&main_jar, &[]);
    let topics = temp.path().join("topics");
    write_file(topics.join("app.js"), "");
    let search = temp.path().join("search");
    write_file(search.join("rlist"), "");

    let error = write_help_plugin(&HelpPlugin {
        application_info: &app_info,
        build_number: "271.4694",
        expected_directory: Some("WrongHelp"),
        main_jar: &main_jar,
        lib_jars: &[],
        topics: &topics,
        images: None,
        search: &search,
        zh_cn_topics: None,
        zh_cn_search: None,
        out: &temp.path().join("out.zip"),
    })
    .unwrap_err();
    assert!(
        format!("{error:#}").contains("--expected-directory=WrongHelp does not match JetBrainsIDEHelp"),
        "unexpected error: {error:#}"
    );
}

#[test]
fn rejects_non_directory_resource_input() {
    let temp = TempDir::new();
    let app_info = temp.path().join("LightApplicationInfo.xml");
    write_file(
        &app_info,
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="true"/>
  <company name="JetBrains s.r.o."/>
  <build number="JB-__BUILD__" date="__BUILD_DATE__"/>
  <names product="JetBrains IDE" script="jetbrains-ide"/>
</component>"#,
    );
    let main_jar = temp.path().join("built-in-help.jar");
    write_sample_jar(&main_jar, &[("com/jetbrains/builtInHelp/A.class", b"a")]);
    let topics_file = temp.path().join("not-a-dir");
    write_file(&topics_file, "file");
    let search = temp.path().join("search");
    fs::create_dir_all(&search).unwrap();

    let error = write_help_plugin(&HelpPlugin {
        application_info: &app_info,
        build_number: "271.100",
        expected_directory: None,
        main_jar: &main_jar,
        lib_jars: &[],
        topics: &topics_file,
        images: None,
        search: &search,
        zh_cn_topics: None,
        zh_cn_search: None,
        out: &temp.path().join("out.zip"),
    })
    .unwrap_err();
    assert!(format!("{error:#}").contains("is not a directory"), "unexpected error: {error:#}");
}

#[test]
fn help_plugin_zip_publishes_into_both_plugins_xml_files() {
    use appinfo::plugin_stamps::CompatibleBuildRange;
    use pluginrepo::published_plugins::{PublishedPlugins, write_published_plugins};
    use std::collections::BTreeMap;
    use testkit::{read_text, require_absent};

    let temp = TempDir::new();
    let app_info = temp.path().join("GoLandApplicationInfo.xml");
    write_file(
        &app_info,
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="true"/>
  <company name="JetBrains s.r.o."/>
  <build number="GO-__BUILD__" date="__BUILD_DATE__"/>
  <names product="GoLand" script="goland"/>
</component>"#,
    );
    let main_jar = temp.path().join("built-in-help.jar");
    write_sample_jar(
        &main_jar,
        &[
            ("com/jetbrains/builtInHelp/BuiltInHelpManager.class", b"mgr"),
            ("com/jetbrains/builtInHelp/indexer/HelpIndexer.class", b"idx"),
        ],
    );
    let topics = temp.path().join("topics");
    write_file(topics.join("app.js"), "console.log('help');");
    let search = temp.path().join("search");
    write_file(search.join("rlist"), "_0.cfe\n");
    let help_zip = temp.path().join("GoLandHelp.zip");

    write_help_plugin(&HelpPlugin {
        application_info: &app_info,
        build_number: "271.4694",
        expected_directory: Some("GoLandHelp"),
        main_jar: &main_jar,
        lib_jars: &[],
        topics: &topics,
        images: None,
        search: &search,
        zh_cn_topics: None,
        zh_cn_search: None,
        out: &help_zip,
    })
    .unwrap();

    let index = temp.path().join("index.tsv");
    write_file(&index, "");
    let root = temp.path().join("root");
    fs::create_dir_all(&root).unwrap();
    let keymaps = temp.path().join("keymaps");
    fs::create_dir_all(&keymaps).unwrap();
    for file in [
        "Mac OS X.xml",
        "Mac OS X 10.5+.xml",
        "Default for GNOME.xml",
        "Default for KDE.xml",
        "Default for XWin.xml",
        "Emacs.xml",
        "Sublime Text.xml",
        "Sublime Text (Mac OS X).xml",
    ] {
        write_file(keymaps.join(file), "<keymap/>");
    }
    let out = temp.path().join("repository");
    let manifest = temp.path().join("plugins.tsv");
    let native_overlays = BTreeMap::new();
    let mut extras = BTreeMap::new();
    extras.insert("auto-uploading/GoLandHelp.zip".to_owned(), help_zip.clone());
    write_published_plugins(&PublishedPlugins {
        index: &index,
        root: &root,
        build_number: "271.4694",
        compatible_build_range: CompatibleBuildRange::Exact,
        product_code: "GO",
        autoupload: "",
        keymaps: &keymaps,
        bundles: &[],
        out: &out,
        manifest: &manifest,
        native_overlays: &native_overlays,
        additions: &[],
        extras: &extras,
    })
    .unwrap();

    let published_zip = out.join("auto-uploading/GoLandHelp.zip");
    assert_eq!(fs::read(&published_zip).unwrap(), fs::read(&help_zip).unwrap());
    require_absent(out.join("auto-uploading/GoLandHelp.zip.blockmap.zip"));
    require_absent(out.join("auto-uploading/GoLandHelp.zip.hash.json"));

    let root_xml = read_text(out.join("plugins.xml"));
    assert!(root_xml.contains("<id>bundled-goland-help</id>"), "{root_xml}");
    assert!(root_xml.contains("<name>GoLand Help</name>"), "{root_xml}");
    assert!(root_xml.contains("<version>271.4694.0</version>"), "{root_xml}");
    assert!(
        root_xml.contains("<download-url>auto-uploading/GoLandHelp.zip</download-url>"),
        "{root_xml}"
    );

    let auto_xml = read_text(out.join("auto-uploading/plugins.xml"));
    assert!(auto_xml.contains("<id>bundled-goland-help</id>"), "{auto_xml}");
    assert!(auto_xml.contains("<download-url>GoLandHelp.zip</download-url>"), "{auto_xml}");
}
