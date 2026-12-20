// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::File;
use std::io::Write as _;
use std::path::Path;

use testkit::{TempDir, run_tool, write_file};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

use crate::run;

fn write_jar(path: &Path, entries: &[(&str, &[u8])]) {
    let file = File::create(path).unwrap();
    let mut zip = ZipWriter::new(file);
    let options = SimpleFileOptions::default().compression_method(CompressionMethod::Stored);
    for (name, bytes) in entries {
        zip.start_file(*name, options).unwrap();
        zip.write_all(bytes).unwrap();
    }
    zip.finish().unwrap();
}

#[test]
fn cli_writes_help_plugin_zip() {
    let temporary = TempDir::new();
    let app_info = temporary.path().join("GoLandApplicationInfo.xml");
    write_file(
        &app_info,
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="true"/>
  <company name="JetBrains s.r.o."/>
  <build number="GO-__BUILD__" date="__BUILD_DATE__"/>
  <names product="GoLand" script="goland"/>
</component>"#,
    );
    let build_number = temporary.path().join("build-number.txt");
    write_file(&build_number, "271.4694\n");
    let main_jar = temporary.path().join("built-in-help.jar");
    write_jar(&main_jar, &[("com/jetbrains/builtInHelp/BuiltInHelpManager.class", b"mgr")]);
    let lib_jar = temporary.path().join("lucene-codecs.jar");
    write_jar(&lib_jar, &[("org/apache/lucene/Marker.class", b"lib")]);
    let topics = temporary.path().join("topics");
    write_file(topics.join("intro.html"), "<html>intro</html>");
    let images = temporary.path().join("images");
    write_file(images.join("logo.png"), "png");
    let search = temporary.path().join("search");
    write_file(search.join("rlist"), "_0.cfe\n");
    let out = temporary.path().join("GoLandHelp.zip");

    run_tool(
        run,
        &[
            format!("--application-info={}", app_info.display()),
            format!("--build-number={}", build_number.display()),
            format!("--main-jar={}", main_jar.display()),
            format!("--lib-jar={}", lib_jar.display()),
            format!("--topics={}", topics.display()),
            format!("--images={}", images.display()),
            format!("--search={}", search.display()),
            "--expected-directory=GoLandHelp".to_owned(),
            format!("--out={}", out.display()),
        ],
    )
    .assert_success();

    let mut archive = ZipArchive::new(File::open(&out).unwrap()).unwrap();
    let names: Vec<String> = (0..archive.len())
        .map(|index| archive.by_index(index).unwrap().name().unwrap().into_owned())
        .collect();
    assert!(names.iter().any(|name| name == "GoLandHelp/lib/goland-help.jar"), "{names:?}");
    assert!(
        names.iter().any(|name| name == "GoLandHelp/lib/help-goland-assets.jar"),
        "{names:?}"
    );
    assert!(names.iter().any(|name| name == "GoLandHelp/lib/lucene-codecs.jar"), "{names:?}");

    let out_dir = temporary.path().join("help-dir");
    run_tool(
        run,
        &[
            format!("--application-info={}", app_info.display()),
            format!("--build-number={}", build_number.display()),
            format!("--main-jar={}", main_jar.display()),
            format!("--lib-jar={}", lib_jar.display()),
            format!("--topics={}", topics.display()),
            format!("--images={}", images.display()),
            format!("--search={}", search.display()),
            format!("--out-dir={}", out_dir.display()),
        ],
    )
    .assert_success();
    assert_eq!(std::fs::read(out_dir.join("GoLandHelp.zip")).unwrap(), std::fs::read(&out).unwrap());
}

#[test]
fn cli_refuses_missing_or_conflicting_out_options() {
    let temporary = TempDir::new();
    let app_info = temporary.path().join("app.xml");
    write_file(&app_info, "");
    let build_number = temporary.path().join("build-number.txt");
    write_file(&build_number, "271.4694\n");
    let main_jar = temporary.path().join("main.jar");
    write_file(&main_jar, "");
    let topics = temporary.path().join("topics");
    write_file(topics.join("a.html"), "");
    let search = temporary.path().join("search");
    write_file(search.join("rlist"), "");
    let out = temporary.path().join("out.zip");
    let out_dir = temporary.path().join("out-dir");

    let base = [
        format!("--application-info={}", app_info.display()),
        format!("--build-number={}", build_number.display()),
        format!("--main-jar={}", main_jar.display()),
        format!("--topics={}", topics.display()),
        format!("--search={}", search.display()),
    ];
    run_tool(run, &base).assert_error("--out or --out-dir is required");

    let mut both = base.to_vec();
    both.push(format!("--out={}", out.display()));
    both.push(format!("--out-dir={}", out_dir.display()));
    run_tool(run, &both).assert_error("--out and --out-dir are mutually exclusive");
}

#[test]
fn cli_handles_help_and_refuses_missing_or_empty_options() {
    run_tool(run, &["--help"]).assert_success();

    let temporary = TempDir::new();
    let empty_build_number = temporary.path().join("empty.txt");
    write_file(&empty_build_number, "   \n");
    let app_info = temporary.path().join("app.xml");
    write_file(&app_info, "");
    let main_jar = temporary.path().join("main.jar");
    write_file(&main_jar, "");
    let topics = temporary.path().join("topics");
    write_file(topics.join("a.html"), "");
    let search = temporary.path().join("search");
    write_file(search.join("rlist"), "");
    let out = temporary.path().join("out.zip");

    run_tool(run, &[format!("--application-info={}", app_info.display())]).assert_error("--build-number is required");

    run_tool(
        run,
        &[
            format!("--application-info={}", app_info.display()),
            format!("--build-number={}", empty_build_number.display()),
            format!("--main-jar={}", main_jar.display()),
            format!("--topics={}", topics.display()),
            "--images=".to_owned(),
            format!("--search={}", search.display()),
            format!("--out={}", out.display()),
        ],
    )
    .assert_error("--images must not be empty");

    run_tool(
        run,
        &[
            format!("--application-info={}", app_info.display()),
            format!("--build-number={}", empty_build_number.display()),
            format!("--main-jar={}", main_jar.display()),
            format!("--topics={}", topics.display()),
            format!("--search={}", search.display()),
            format!("--out={}", out.display()),
        ],
    )
    .assert_error("is empty");
}
