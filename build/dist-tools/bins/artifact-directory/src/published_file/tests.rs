// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{Run, TempDir, read_text, run_tool, write_file};

use crate::run;

const SHA256_ABC: &str = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
const SHA512_ABC: &str = "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a\
                          2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f";

fn write_checksums(temp: &TempDir, name: &str, build_number: &str, version: &str) -> Run {
    let path = |file: &str| temp.path().join(file);
    write_file(path("archive"), "abc");
    write_file(path("build-number.txt"), format!("{build_number}\n"));
    write_file(
        path("info.xml"),
        format!(
            r#"<component><version major="2027" minor="1.2" {version}/><company name="JetBrains s.r.o."/>
               <build number="EX-__BUILD__" date="__BUILD_DATE__"/><names product="Example"/></component>"#
        ),
    );
    let mut arguments = vec!["checksums".to_owned(), format!("--name={name}")];
    for (option, file) in [
        ("--file", "archive"),
        ("--build-number", "build-number.txt"),
        ("--application-info", "info.xml"),
        ("--out", "out.json"),
        ("--sha256", "out.sha256"),
        ("--sha512", "out.sha512"),
    ] {
        arguments.push(format!("{option}={}", path(file).display()));
    }
    run_tool(run, &arguments)
}

#[test]
fn the_checksums_have_the_published_name() {
    let temp = TempDir::new();
    write_checksums(&temp, "ideaIU-@BUILD_NUMBER@-aarch64.tar.gz", "271.4694", "").assert_success();
    let name = "ideaIU-271.4694-aarch64.tar.gz";
    assert_eq!(read_text(temp.path().join("out.sha256")), format!("{SHA256_ABC} *{name}"));
    assert_eq!(read_text(temp.path().join("out.sha512")), format!("{SHA512_ABC} *{name}"));
    assert_eq!(
        read_text(temp.path().join("out.json")),
        format!(
            "{{\n  \"archiveName\": \"{name}\",\n  \"sha256\": \"{SHA256_ABC}\",\n  \"sha1\": \"a9993e364706816aba3e25717850c26c9cd0d89d\"\n}}\n"
        )
    );
}

#[test]
fn a_name_takes_the_build_number_and_the_version() {
    let eap = r#"eap="true" suffix="EAP 1 D""#;
    let release = r#"eap="false""#;
    for (template, build_number, version, name) in [
        ("example-@build_number@.exe", "271.SNAPSHOT", eap, "example-271.snapshot.exe"),
        ("Example-@BUILD_NUMBER@.exe", "271.SNAPSHOT", eap, "Example-271.SNAPSHOT.exe"),
        (
            "Example-@VERSION@-@BUILD_NUMBER@.Checked.exe",
            "271.4694",
            eap,
            "Example-2027.1.2-EAP1D-271.4694.Checked.exe",
        ),
        ("Example-@VERSION@.exe", "271.4694", release, "Example-2027.1.2.exe"),
        (
            "example_@SNAP_VERSION@_amd64.snap",
            "271.4694",
            eap,
            "example_2027.1.2-EAP-1-D_amd64.snap",
        ),
        (
            "example_@SNAP_VERSION@_amd64.snap",
            "271.4694",
            release,
            "example_2027.1.2_amd64.snap",
        ),
        // An EAP without a suffix has the suffix `EAP`.
        (
            "example_@SNAP_VERSION@_arm64.snap",
            "271.4694",
            r#"eap="true""#,
            "example_2027.1.2-EAP_arm64.snap",
        ),
    ] {
        let temp = TempDir::new();
        write_checksums(&temp, template, build_number, version).assert_success();
        let text = read_text(temp.path().join("out.sha256"));
        assert_eq!(text, format!("{SHA256_ABC} *{name}"), "{template}");
    }
}

#[test]
fn an_unknown_placeholder_and_a_directory_fail() {
    for (template, name) in [
        ("idea-@VERSON@.exe", "idea-@VERSON@.exe"),
        ("dir/@BUILD_NUMBER@.exe", "dir/271.1.exe"),
    ] {
        write_checksums(&TempDir::new(), template, "271.1", "").assert_error(&format!(
            "the name {template:?} gives {name:?}, which is not the name of a published file"
        ));
    }
}
