// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::BTreeMap;
use std::fs::File;
use std::io::{Read as _, Write as _};

use testkit::TempDir;
use zip::{ZipArchive, ZipWriter};

use crate::coordinates::Coordinates;
use crate::run;

const VERSION: &str = "271.1";

/// A build with the lines of a manifest, whose paths start at `{dir}`.
struct Build {
    dir: TempDir,
}

impl Build {
    fn new() -> Self {
        Self { dir: TempDir::new() }
    }

    fn jar(&self, name: &str, entries: &[&str]) {
        let mut zip = ZipWriter::new(File::create(self.dir.join(name)).unwrap());
        for entry in entries {
            zip.start_file(*entry, zip::write::SimpleFileOptions::default()).unwrap();
            zip.write_all(name.as_bytes()).unwrap();
        }
        zip.finish().unwrap();
    }

    fn file(&self, path: &str, text: &str) {
        testkit::write_file(self.dir.join(path), text);
    }

    fn run(&self, manifest: &str) -> testkit::Run {
        let root = self.dir.root().replace('\\', "/");
        self.file("manifest.txt", &manifest.replace("{dir}", &root));
        self.file("build.txt", &format!("{VERSION}\n"));
        testkit::run_tool(
            run,
            &[
                format!("--manifest={root}/manifest.txt"),
                format!("--build-number={root}/build.txt"),
                "--mtime=315532800".to_owned(),
                format!("--out={root}/out"),
            ],
        )
    }

    fn pom(&self, path: &str) -> String {
        testkit::read_text(self.dir.join(&format!("out/{path}")))
    }

    /// The names of the files of a jar with their texts.
    fn entries(&self, path: &str) -> BTreeMap<String, String> {
        let mut zip = ZipArchive::new(File::open(self.dir.join(&format!("out/{path}"))).unwrap()).unwrap();
        (0..zip.len())
            .map(|index| {
                let mut entry = zip.by_index(index).unwrap();
                let mut text = String::new();
                entry.read_to_string(&mut text).unwrap();
                (entry.name().unwrap().into_owned(), text)
            })
            .collect()
    }
}

/// The dependencies of a POM, each as `artifact` with its classifier, and with `*` for the scope `compile`.
fn dependencies(pom: &str) -> Vec<String> {
    let value = |text: &str, name: &str| {
        let (_, rest) = text.split_once(&format!("<{name}>"))?;
        Some(rest.split_once('<')?.0.to_owned())
    };
    pom.split("<dependency>")
        .skip(1)
        .map(|text| {
            let own = text.split("<exclusions>").next().unwrap();
            let classifier = value(own, "classifier").map_or_else(String::new, |classifier| format!(":{classifier}"));
            let scope = if own.contains("<scope>runtime</scope>") { "" } else { "*" };
            format!("{}{classifier}{scope}", value(own, "artifactId").unwrap())
        })
        .collect()
}

/// `MavenArtifactsBuilderTest` checks the same names, as the build scripts give the coordinates to some products.
#[test]
fn a_module_name_gives_the_coordinates() {
    for (name, expected) in [
        ("intellij.xml.impl", "com.jetbrains.intellij.xml:xml-impl"),
        ("intellij.java.debugger", "com.jetbrains.intellij.java:java-debugger"),
        ("intellij.platform.util", "com.jetbrains.intellij.platform:util"),
        ("intellij.platform.testFramework", "com.jetbrains.intellij.platform:test-framework"),
        (
            "intellij.platform.testFramework.common",
            "com.jetbrains.intellij.platform:test-framework-common",
        ),
        (
            "intellij.platform.testFramework.teamCity",
            "com.jetbrains.intellij.platform:test-framework-team-city",
        ),
        (
            "intellij.platform.testFramework.structureView",
            "com.jetbrains.intellij.platform:test-framework-structure-view",
        ),
        (
            "intellij.platform.testFramework.buildView",
            "com.jetbrains.intellij.platform:test-framework-build-view",
        ),
        (
            "intellij.java.compiler.antTasks",
            "com.jetbrains.intellij.java:java-compiler-ant-tasks",
        ),
        ("intellij.platform.vcs.log", "com.jetbrains.intellij.platform:vcs-log"),
        ("intellij.spring", "com.jetbrains.intellij.spring:spring"),
        ("intellij.spring.boot", "com.jetbrains.intellij.spring:spring-boot"),
        ("intellij.junit.v5.rt", "com.jetbrains.intellij.junit:junit-v5-rt"),
        (
            "intellij.standaloneAnalysis.platform",
            "com.jetbrains.intellij.standaloneAnalysis:platform",
        ),
        (
            "intellij.standaloneAnalysis.java.impl",
            "com.jetbrains.intellij.standaloneAnalysis:java-impl",
        ),
        ("intellij.platform.util.base", "com.jetbrains.intellij.platform:util-base"),
        ("intellij.java.rt", "com.jetbrains.intellij.java:java-rt"),
        ("intellij.platform", "com.jetbrains.intellij.platform:platform"),
        (
            "intellij.platform.testFramework.junit5",
            "com.jetbrains.intellij.platform:test-framework-junit5",
        ),
        ("intellij.platform.util.jdom2Xml", "com.jetbrains.intellij.platform:util-jdom2-xml"),
        ("intellij.tools.ide.JVMTest", "com.jetbrains.intellij.tools:ide-jvm-test"),
        ("intellij.rt_java8.a-b", "com.jetbrains.intellij.rt_java8:rt-java8-a---b"),
        ("fleet.util.logging.slf4j", "com.jetbrains.intellij.fleet:util-logging-slf4-j"),
    ] {
        let coordinates = Coordinates::of_module(name, VERSION).unwrap();
        assert_eq!(format!("{}:{}", coordinates.group, coordinates.artifact), expected, "{name}");
    }
    testkit::require_error(
        Coordinates::of_module("intellij", VERSION),
        "the module name intellij has one word, so it gives no Maven coordinates",
    );
}

#[test]
fn a_published_module_has_its_files_and_so_has_each_module_that_it_needs() {
    let build = Build::new();
    build.jar(
        "app.jar",
        &["com/sample/App.class", "module-info.class", "META-INF/icon-robots.txt"],
    );
    build.jar("core.jar", &["com/sample/Core.class"]);
    build.file("src/App.kt", "package com.sample");
    build.file("core/Core.kt", "package com.sample");
    build
        .run(
            "public=intellij.platform.app
module=intellij.platform.core
community=false
publishes_sources=false
jar={dir}/core.jar
source={dir}/core/Core.kt
module=intellij.platform.app
community=true
publishes_sources=true
runtime=module intellij.platform.core
compile=library org.sample:lib:1.0 org.sample:lib-native:1.0:linux
jar={dir}/app.jar
source={dir}/src/App.kt",
        )
        .assert_success();

    let app = "maven-artifacts/com/jetbrains/intellij/platform/app/271.1/app-271.1";
    assert_eq!(
        build.pom(&format!("{app}.pom")),
        r#"<?xml version="1.0" encoding="UTF-8"?>
<project xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd" xmlns="http://maven.apache.org/POM/4.0.0"
    xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
  <modelVersion>4.0.0</modelVersion>
  <groupId>com.jetbrains.intellij.platform</groupId>
  <artifactId>app</artifactId>
  <version>271.1</version>
  <name>com.jetbrains.intellij.platform:app</name>
  <url>https://github.com/JetBrains/intellij-community</url>
  <organization>
    <name>JetBrains</name>
    <url>https://www.jetbrains.com</url>
  </organization>
  <developers>
    <developer>
      <id>JetBrains</id>
      <name>JetBrains Team</name>
      <organization>JetBrains</organization>
      <organizationUrl>https://www.jetbrains.com</organizationUrl>
    </developer>
  </developers>
  <scm>
    <connection>scm:git:https://github.com/JetBrains/intellij-community.git</connection>
    <developerConnection>scm:git:https://github.com/JetBrains/intellij-community.git</developerConnection>
    <url>https://github.com/JetBrains/intellij-community</url>
  </scm>
  <dependencies>
    <dependency>
      <groupId>com.jetbrains.intellij.platform</groupId>
      <artifactId>core</artifactId>
      <version>271.1</version>
      <scope>runtime</scope>
    </dependency>
    <dependency>
      <groupId>org.sample</groupId>
      <artifactId>lib</artifactId>
      <version>1.0</version>
      <exclusions>
        <exclusion>
          <groupId>*</groupId>
          <artifactId>*</artifactId>
        </exclusion>
      </exclusions>
    </dependency>
    <dependency>
      <groupId>org.sample</groupId>
      <artifactId>lib-native</artifactId>
      <version>1.0</version>
      <classifier>linux</classifier>
      <exclusions>
        <exclusion>
          <groupId>*</groupId>
          <artifactId>*</artifactId>
        </exclusion>
      </exclusions>
    </dependency>
  </dependencies>
</project>
"#
    );
    assert_eq!(
        build.entries(&format!("{app}.jar")),
        BTreeMap::from([("com/sample/App.class".to_owned(), "app.jar".to_owned())])
    );
    assert_eq!(
        build.entries(&format!("{app}-sources.jar")),
        BTreeMap::from([("com/sample/App.kt".to_owned(), "package com.sample".to_owned())])
    );

    let core = "maven-artifacts/com/jetbrains/intellij/platform/core/271.1/core-271.1";
    let pom = build.pom(&format!("{core}.pom"));
    assert!(!pom.contains("<scm>") && !pom.contains("<dependencies>"), "{pom}");
    assert_eq!(build.entries(&format!("{core}.jar")).len(), 1);
    testkit::require_absent(build.dir.join(&format!("out/{core}-sources.jar")));
}

#[test]
fn the_libraries_take_the_place_of_a_library_module() {
    let build = Build::new();
    build
        .run(
            "public=intellij.sample.app
module=intellij.sample.app
runtime=module intellij.libraries.one
runtime=library org.sample:one:1 org.sample:two:2
module=intellij.libraries.one
compile=library org.sample:one:1
runtime=module intellij.libraries.three
module=intellij.libraries.three
runtime=library org.sample:three:3",
        )
        .assert_success();

    let app = "maven-artifacts/com/jetbrains/intellij/sample/sample-app/271.1/sample-app-271.1";
    assert_eq!(dependencies(&build.pom(&format!("{app}.pom"))), ["one*", "three", "two"]);
    assert!(build.entries(&format!("{app}.jar")).is_empty());
    testkit::require_absent(build.dir.join("out/maven-artifacts/com/jetbrains/intellij/libraries"));
}

#[test]
fn a_squashed_artifact_holds_the_modules_and_keeps_the_libraries() {
    let build = Build::new();
    build.jar("base.jar", &["Base.class", "same.txt"]);
    build.jar("rt.jar", &["Rt.class", "same.txt"]);
    build.file("Base.java", "");
    build.file("Rt.java", "");
    build
        .run(
            "squashed=intellij.platform.base
module=intellij.platform.base
community=true
publishes_sources=true
compile=module intellij.platform.rt
runtime=library org.sample:lib:1
jar={dir}/base.jar
source={dir}/Base.java
module=intellij.platform.rt
community=true
publishes_sources=true
compile=library org.sample:lib:1
jar={dir}/rt.jar
source={dir}/Rt.java",
        )
        .assert_success();

    let base = "maven-artifacts/com/jetbrains/intellij/platform/base-squashed/271.1/base-squashed-271.1";
    assert_eq!(dependencies(&build.pom(&format!("{base}.pom"))), ["lib*"]);
    let entry = |name: &str, jar: &str| (name.to_owned(), jar.to_owned());
    assert_eq!(
        build.entries(&format!("{base}.jar")),
        BTreeMap::from([
            entry("Base.class", "base.jar"),
            entry("same.txt", "base.jar"),
            entry("Rt.class", "rt.jar")
        ])
    );
    assert_eq!(build.entries(&format!("{base}-sources.jar")).len(), 2);
    testkit::require_absent(build.dir.join("out/maven-artifacts/com/jetbrains/intellij/platform/rt"));
}

#[test]
fn a_proprietary_module_is_apart_and_shares_the_public_artifacts() {
    let build = Build::new();
    build
        .run(
            "public=intellij.sample.core
proprietary=intellij.sample.closed
module=intellij.sample.core
module=intellij.sample.closed
runtime=module intellij.sample.core",
        )
        .assert_success();

    let pom = |repository: &str, name: &str| {
        build
            .dir
            .path()
            .join(format!(
                "out/{repository}/com/jetbrains/intellij/sample/{name}/271.1/{name}-271.1.pom"
            ))
            .exists()
    };
    assert!(pom("maven-artifacts", "sample-core"));
    assert!(pom("proprietary-maven-artifacts", "sample-closed"));
    assert!(!pom("proprietary-maven-artifacts", "sample-core"));
}

#[test]
fn a_module_without_an_artifact_fails_the_build() {
    let chain = "cannot publish the module intellij.sample.app: intellij.sample.app depends on ";
    for (dependency, lines, message) in [
        (
            "module intellij.license",
            "module=intellij.license\nscrambled=intellij.license",
            "intellij.license: the build scrambles intellij.license, and a Maven artifact would publish its classes",
        ),
        (
            "module fleet.closed",
            "module=fleet.closed",
            "fleet.closed: fleet.closed is no module of IntelliJ, and the list of the published Fleet modules does not hold it",
        ),
        (
            "local_library @lib//:local",
            "",
            "the library @lib//:local, and no Maven repository has its jar",
        ),
        (
            "module intellij.platform.metrics",
            "module=intellij.platform.metrics\nruntime=module intellij.codeowners.runtime.resolver\nmodule=intellij.codeowners.runtime.resolver",
            "intellij.platform.metrics: intellij.platform.metrics depends on intellij.codeowners.runtime.resolver: \
             intellij.codeowners.runtime.resolver works only inside JetBrains",
        ),
        (
            "library org.sample:lib:1 org.jetbrains.diogen:diogen-sdk:1",
            "",
            "diogen-sdk, and the library works only inside JetBrains",
        ),
    ] {
        let run = Build::new().run(&format!(
            "public=intellij.sample.app\nmodule=intellij.sample.app\nruntime={dependency}\n{lines}"
        ));
        run.assert_error(&format!("{chain}{message}"));
    }
}

#[test]
fn a_check_reads_the_manifest_alone() {
    let build = Build::new();
    build.file(
        "manifest.txt",
        "public=intellij.sample.app\nmodule=intellij.sample.app\njar=absent.jar\nsource=Absent.kt",
    );
    let path = |name: &str| build.dir.join(name);
    let check = || {
        testkit::run_tool(
            run,
            &[
                format!("--manifest={}", path("manifest.txt")),
                format!("--check={}", path("checked")),
            ],
        )
    };
    check().assert_success();
    assert_eq!(testkit::read_text(path("checked")), "");

    build.file("manifest.txt", "public=intellij.codeowners\nmodule=intellij.codeowners");
    check().assert_error("cannot publish the module intellij.codeowners: intellij.codeowners works only inside JetBrains");
}

#[test]
fn the_first_of_two_versions_of_a_library_stays_with_the_wider_scope() {
    let build = Build::new();
    build
        .run(
            "public=intellij.sample.app
module=intellij.sample.app
runtime=library org.sample:lib:1
compile=library org.sample:lib:2",
        )
        .assert_success();

    let pom = build.pom("maven-artifacts/com/jetbrains/intellij/sample/sample-app/271.1/sample-app-271.1.pom");
    assert_eq!(dependencies(&pom), ["lib*"]);
    assert!(
        pom.contains("<version>1</version>") && !pom.contains("<version>2</version>"),
        "{pom}"
    );
}

#[test]
fn a_wrong_line_of_the_manifest_fails() {
    for (line, message) in [
        ("module", "the line has no '='"),
        ("jar=a.jar", "the line is above the first module"),
        ("module=a.b\nmodule=a.b", "two targets have the module name a.b"),
        ("module=a.b\nruntime=module", "the dependency has no kind"),
        ("module=a.b\nruntime=library a", "'a' is not 'group:artifact:version[:classifier]'"),
        ("module=a.b\nother=1", "the key is unknown"),
    ] {
        Build::new().run(line).assert_error(message);
    }
}
