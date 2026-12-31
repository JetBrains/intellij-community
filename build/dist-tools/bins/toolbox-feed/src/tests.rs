//! The runs of the whole tool with a shell script in place of Java.

#![cfg(unix)]

use std::fs::File;

use testkit::{Run, TempDir, read_text, require_absent, run_tool, set_mode, write_file};
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use super::*;

/// Records the arguments and the directory, and writes a feed.
const JAVA: &str = r#"#!/bin/sh
printf '%s\n' "$@" > arguments.txt
mkdir -p feeds
echo feed > feeds/CLion_271.6438.feed.xz.signed
"#;

const APPLICATION_INFO: &str = r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="true"/>
  <company name="JetBrains s.r.o."/>
  <build number="CL-__BUILD__" date="__BUILD_DATE__"/>
  <names product="CLion" fullname="CLion"/>
</component>"#;

struct Fixture {
    directory: TempDir,
}

impl Fixture {
    fn new(java: &str) -> Self {
        let directory = TempDir::new();
        let mut generator = ZipWriter::new(File::create(directory.join("generator.zip")).unwrap());
        for name in ["lib/b.jar", "lib/a.jar", "build/7z-linux/7z-x64"] {
            generator.start_file(name, SimpleFileOptions::default()).unwrap();
            generator.write_all(b"content").unwrap();
        }
        generator.finish().unwrap();
        write_file(directory.join("java"), java);
        set_mode(directory.join("java"), 0o755);
        write_file(directory.join("artifacts/CLion-271.6438.exe"), "installer");
        write_file(directory.join("info.xml"), APPLICATION_INFO);
        Self { directory }
    }

    fn run(&self, more: &[&str]) -> Run {
        let mut args = vec![
            "--product-code=CL".to_owned(),
            "--build-number=271.6438".to_owned(),
            format!("--application-info={}", self.directory.join("info.xml")),
            format!("--artifacts={}", self.directory.join("artifacts")),
            format!("--java={}", self.directory.join("java")),
            format!("--generator={}", self.directory.join("generator.zip")),
        ];
        args.extend(more.iter().map(|&option| option.to_owned()));
        run_tool(run, &args)
    }

    fn artifact(&self, name: &str) -> String {
        self.directory.join(&format!("artifacts/{name}"))
    }
}

#[test]
fn creates_the_feed_of_a_product() {
    let fixture = Fixture::new(JAVA);
    fixture
        .run(&["--kind=product", "--artifacts-url=https://server/1:id"])
        .assert_success();

    let arguments = read_text(fixture.artifact("feed/arguments.txt"));
    let lines: Vec<&str> = arguments.lines().collect();
    let class_path = lines[lines.iter().position(|&line| line == "-cp").unwrap() + 1];
    let jars: Vec<_> = std::env::split_paths(class_path)
        .map(|jar| jar.file_name().unwrap().to_owned())
        .collect();
    assert_eq!(jars, ["a.jar", "b.jar"]);
    assert_eq!(
        *lines.last().unwrap(),
        "com.jetbrains.toolbox.feedgen.jbclient.Single_product_feed_generatorKt"
    );
    assert!(read_text(fixture.artifact("feed_link.txt")).ends_with("%2Ffeed%2Ffeeds%2FCLion_271.6438.feed.xz.signed"));
}

#[test]
fn writes_no_link_without_the_url_of_the_artifacts() {
    let fixture = Fixture::new(JAVA);
    fixture.run(&["--kind=product"]).assert_success();
    require_absent(fixture.artifact("feed_link.txt"));
    require_absent(fixture.artifact("toolbox.feedjet.html"));
}

#[test]
fn creates_the_feed_of_jetbrains_client() {
    let fixture = Fixture::new(JAVA);
    fixture.run(&["--kind=jetbrains-client"]).assert_success();
    let arguments = read_text(fixture.artifact("feed/arguments.txt"));
    assert!(arguments.ends_with("Jb_client_feed_generatorKt\n"), "{arguments}");
}

#[test]
fn fails_when_the_generator_wrote_no_feed() {
    let fixture = Fixture::new("#!/bin/sh\nexit 0\n");
    // the feed of an earlier run
    write_file(fixture.artifact("feed/feeds/CLion_271.1.feed.xz.signed"), "feed");
    let run = fixture.run(&["--kind=product", "--artifacts-url=https://server/1:id"]);
    run.assert_error("the feed generator wrote no feed");
    require_absent(fixture.artifact("feed_link.txt"));
}

#[test]
fn fails_when_the_generator_fails() {
    let fixture = Fixture::new("#!/bin/sh\nexit 3\n");
    fixture
        .run(&["--kind=product"])
        .assert_error("the feed generator failed: exit status: 3");
}

#[test]
fn fails_without_the_artifacts() {
    let fixture = Fixture::new(JAVA);
    std::fs::remove_dir_all(fixture.artifact("")).unwrap();
    fixture
        .run(&["--kind=product"])
        .assert_error("the artifact directory does not exist");
}
