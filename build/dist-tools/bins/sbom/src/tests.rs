// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use serde_json::{Value, json};
use testkit::{Run, TempDir, read_text, run_tool, testdata, write_file};

use crate::run;

const UPDATE_GOLDENS_ENV: &str = "SBOM_UPDATE_GOLDENS";
const SHA256_ABC: &str = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
const SHA1_ABC: &str = "a9993e364706816aba3e25717850c26c9cd0d89d";
const URL: &str = "https://cache-redirector.jetbrains.com";

/// The input files of one run in a temporary directory, and the options that name them.
struct Fixture {
    temp: TempDir,
    metadata: Value,
    layout: Value,
    options: Vec<String>,
}

fn runtime_archive(version: &str) -> String {
    json!({
        "archiveName": "jbr.tar.gz", "sha256": sha256('4'), "sha1": "4".repeat(40),
        "url": "https://example.com/jbr.tar.gz", "version": version,
    })
    .to_string()
}

fn application_info(eap: bool) -> String {
    format!(
        r#"<component><version major="2027" minor="1" eap="{eap}"/><company name="JetBrains s.r.o."/>
           <build number="IU-__BUILD__" date="__BUILD_DATE__"/><names product="IDEA"/></component>"#
    )
}

fn sha256(digit: char) -> String {
    String::from(digit).repeat(64)
}

fn library(label: &str, jars: &[Value]) -> Value {
    json!({"label": label, "jars": jars})
}

fn maven_jar(repository: &str, coordinates: &str, digit: char) -> Value {
    let parts: Vec<&str> = coordinates.split(':').collect();
    let (group, name, version) = (parts[0].replace('.', "/"), parts[1], parts[2]);
    let file = format!("{name}-{version}.jar");
    json!({"file": file, "coordinates": coordinates, "sha256": sha256(digit), "url": format!("{repository}/{group}/{name}/{version}/{file}")})
}

/// A `library_license` entry with `fields` over the values of an entry that states no optional value.
fn license(name: &str, libraries: &[&str], fields: &Value) -> Value {
    let mut entry = json!({
        "name": name, "url": null, "license": "Apache 2.0", "licenseUrl": "https://example.com/LICENSE", "spdxIdentifier": "Apache-2.0",
        "supplier": null, "copyrightText": null, "attachedTo": null, "products": [], "transitive": false, "forkedFrom": null,
        "version": "1.0", "libraries": libraries,
    });
    for (key, value) in fields.as_object().unwrap() {
        entry[key] = value.clone();
    }
    entry
}

fn entry(path: &str, label: &str, file: &str) -> Value {
    json!({"kind": "projectLibrary", "name": "lib", "path": path, "libraryFile": file, "label": label})
}

impl Fixture {
    fn new() -> Self {
        let temp = TempDir::new();
        let central = format!("{URL}/maven-central");
        let public = format!("{URL}/maven/ultimate-public");
        let metadata = json!({
            "libraries": [
                library("@@lib+//:guava", &[maven_jar(&central, "com.google.guava:guava:33.0", 'a'), maven_jar(&central, "com.google.guava:failureaccess:1.0", 'b')]),
                library("@@lib+//:asm", &[maven_jar(&public, "org.jetbrains.intellij.deps:asm-all:9.6.1", 'c')]),
                library("@@lib+//:ktor", &[maven_jar(&central, "io.ktor:ktor-io:3.0", 'd')]),
                library("@@ultimate_lib+//:secret", &[maven_jar(&format!("{URL}/maven/ultimate-private"), "com.jetbrains:secret:1", 'e')]),
                library("@@//plugins/x/lib:trang", &[json!({"file": "trang.jar"})]),
            ],
            "licenses": [
                license("Guava", &["@@lib+//:guava"], &json!({"url": "https://github.com/google/guava", "copyrightText": "Copyright (C) Guava"})),
                license("Guava inside", &["@@lib+//:guava"], &json!({"transitive": true})),
                license("ASM", &["@@lib+//:asm"], &json!({
                    "url": "https://github.com/JetBrains/asm", "spdxIdentifier": "BSD-3-Clause",
                    "forkedFrom": {
                        "groupId": "org.ow2.asm", "artifactId": "asm", "version": "9.5", "revision": null,
                        "mavenRepositoryUrl": "https://repo1.maven.org/maven2/", "sourceCodeUrl": null, "supplier": "Person: Eric Bruneton",
                    },
                })),
                license("jetbrains", &["@@ultimate_lib+//:secret"], &json!({"license": "JetBrains", "licenseUrl": null, "spdxIdentifier": null})),
                license("Trang", &["@@//plugins/x/lib:trang"], &json!({"version": "custom revision", "supplier": "Person: James Clark"})),
            ],
        });
        let layout = json!({"plugins": [
            {"descriptorModule": "core", "entries": [
                {"kind": "module", "name": "intellij.platform.util", "path": "lib/util.jar"},
                entry("lib/util.jar", "@lib//:guava", "guava-33.0.jar"),
                entry("lib/util.jar", "@lib//:guava", "failureaccess-1.0.jar"),
                entry("lib/util.jar", "@lib//:asm", "asm-all-9.6.1.jar"),
                {"kind": "module", "name": "intellij.modules.only", "path": "lib/modules.jar"},
            ]},
            {"descriptorModule": "x", "entries": [
                entry("plugins/x/lib/x.jar", "//plugins/x/lib:trang", "trang.jar"),
                entry("plugins/x/lib/x.jar", "@lib//:guava", "guava-33.0.jar"),
                entry("plugins/x/lib/x.jar", "@lib//:ktor", "ktor-io-3.0.jar"),
                entry("plugins/x/lib/x.jar", "@ultimate_lib//:secret", "secret-1.jar"),
            ]},
            {"descriptorModule": "frontend", "additionalFrontendOnlyPlugin": true, "entries": [{"kind": "moduleLibrary", "name": "absent"}]},
        ]});
        let checksum = |digit: char| json!({"sha256": sha256(digit), "sha1": String::from(digit).repeat(40)});
        write_file(
            temp.path().join("jars.json"),
            json!({"version": 1, "jars": {"lib/util.jar": checksum('1'), "plugins/x/lib/x.jar": checksum('2'), "lib/modules.jar": checksum('3')}}).to_string(),
        );
        write_file(temp.path().join("jbr.json"), runtime_archive("25.0.5.1b773.43"));
        write_file(
            temp.path().join("eua.html"),
            "<h1>User Agreement</h1><p>Read <strong>it</strong>.</p>",
        );
        write_file(
            temp.path().join("eap.html"),
            "<h1>Preview Agreement</h1><p>Test <strong>it</strong>.</p>",
        );
        write_file(temp.path().join("build-number.txt"), "1\n");
        write_file(temp.path().join("info.xml"), application_info(false));
        write_file(
            temp.path().join("artifact.json"),
            json!({"archiveName": "ideaIU-1.tar.gz", "sha256": SHA256_ABC, "sha1": SHA1_ABC}).to_string(),
        );
        let options = [
            "--artifact-checksums=artifact.json",
            "--product-code=IU",
            "--build-number=build-number.txt",
            "--download-url=https://download.jetbrains.com/idea",
            "--namespace=https://download.jetbrains.com/idea",
            "--creator=Organization: JetBrains s.r.o.",
            "--build-date=1798429879",
            "--application-info=info.xml",
            "--eula=eua.html",
            "--eap-eula=eap.html",
            "--library-metadata=metadata.json",
            "--content=layout.json",
            "--jar-checksums=jars.json",
            "--runtime-checksums=jbr.json",
            "--output=out.json",
        ];
        Self {
            temp,
            metadata,
            layout,
            options: options.map(str::to_owned).to_vec(),
        }
    }

    /// Replaces the options with the prefix `prefix` with `options`.
    fn replace(&mut self, prefix: &str, options: &[&str]) {
        self.options.retain(|option| !option.starts_with(prefix));
        self.options.extend(options.iter().map(|&option| option.to_owned()));
    }

    fn run(&self) -> Run {
        write_file(self.temp.path().join("metadata.json"), self.metadata.to_string());
        write_file(self.temp.path().join("layout.json"), self.layout.to_string());
        let options: Vec<String> = self.options.iter().map(|option| self.absolute(option)).collect();
        run_tool(run, &options)
    }

    /// Resolves the value of an option that names a file.
    fn absolute(&self, option: &str) -> String {
        const FILES: [&str; 11] = [
            "--application-info",
            "--artifact",
            "--artifact-checksums",
            "--build-number",
            "--content",
            "--eap-eula",
            "--eula",
            "--jar-checksums",
            "--library-metadata",
            "--output",
            "--runtime-checksums",
        ];
        match option.split_once('=') {
            Some((name, value)) if FILES.contains(&name) => format!("{name}={}", self.temp.path().join(value).display()),
            _ => option.to_owned(),
        }
    }

    fn text(&self) -> String {
        self.run().assert_success();
        read_text(self.temp.path().join("out.json"))
    }

    fn document(&self) -> Document {
        Document(serde_json::from_str(&self.text()).unwrap())
    }
}

struct Document(Value);

impl Document {
    fn names(&self) -> Vec<&str> {
        self.0["packages"]
            .as_array()
            .unwrap()
            .iter()
            .map(|package| package["name"].as_str().unwrap())
            .collect()
    }

    fn package(&self, name: &str) -> &Value {
        let packages: Vec<&Value> = self.0["packages"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|package| package["name"] == name)
            .collect();
        assert_eq!(packages.len(), 1, "{name} of {:?}", self.names());
        packages[0]
    }

    /// The names of the packages that `name` has a relationship to.
    fn related(&self, name: &str, relationship_type: &str) -> Vec<&str> {
        let id = &self.package(name)["SPDXID"];
        let targets: Vec<&Value> = self.0["relationships"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|relationship| relationship["spdxElementId"] == *id && relationship["relationshipType"] == relationship_type)
            .map(|relationship| &relationship["relatedSpdxElement"])
            .collect();
        self.0["packages"]
            .as_array()
            .unwrap()
            .iter()
            .filter(|package| targets.contains(&&package["SPDXID"]))
            .map(|package| package["name"].as_str().unwrap())
            .collect()
    }
}

fn purl(package: &Value) -> &str {
    package["externalRefs"][0]["referenceLocator"].as_str().unwrap()
}

#[test]
fn an_installer_has_the_golden_document() {
    let text = Fixture::new().text();
    let golden = testdata("installer.spdx.json");
    if std::env::var_os(UPDATE_GOLDENS_ENV).is_some() {
        write_file(&golden, &text);
    }
    assert_eq!(text, read_text(&golden), "set {UPDATE_GOLDENS_ENV} to rewrite the golden");
}

#[test]
fn a_jar_has_the_libraries_of_the_content() {
    let document = Fixture::new().document();
    assert_eq!(
        document.related("./lib/util.jar", "DEPENDS_ON"),
        ["org.jetbrains.intellij.deps:asm-all", "com.google.guava:guava"]
    );
    // Two jars share the package of Guava. A jar of modules has no package.
    assert_eq!(
        document.related("./plugins/x/lib/x.jar", "DEPENDS_ON"),
        ["com.google.guava:guava", "Trang", "io.ktor:ktor-io", "com.jetbrains:secret"]
    );
    assert!(!document.names().contains(&"./lib/modules.jar"));
}

#[test]
fn a_library_states_its_repository() {
    let document = Fixture::new().document();

    let central = document.package("com.google.guava:guava");
    assert_eq!(purl(central), "pkg:maven/com.google.guava/guava@33.0");
    assert_eq!(
        central["downloadLocation"],
        "https://repo1.maven.org/maven2/com/google/guava/guava/33.0/guava-33.0.jar"
    );

    let alias = document.package("org.jetbrains.intellij.deps:asm-all");
    let repository = format!("{URL}/maven/ultimate-public");
    assert_eq!(
        purl(alias),
        format!("pkg:maven/org.jetbrains.intellij.deps/asm-all@9.6.1?repository_url={repository}")
    );

    let private = document.package("com.jetbrains:secret");
    assert_eq!(purl(private), "pkg:maven/com.jetbrains/secret@1");
    assert_eq!(private["downloadLocation"], "NOASSERTION");
    assert!(!document.0.to_string().contains("ultimate-private"));
}

#[test]
fn a_repository_below_its_host_name_loses_the_redirector() {
    let mut fixture = Fixture::new();
    fixture.metadata["libraries"][0]["jars"][0] = maven_jar(
        &format!("{URL}/dl.google.com/dl/android/maven2"),
        "com.google.guava:guava:33.0",
        'a',
    );
    let document = fixture.document();
    assert_eq!(
        purl(document.package("com.google.guava:guava")),
        "pkg:maven/com.google.guava/guava@33.0?repository_url=https://dl.google.com/dl/android/maven2"
    );
}

#[test]
fn a_supplier_comes_from_the_entry_or_the_site() {
    let own_copyright = "Copyright 2000-2026 JetBrains s.r.o. and contributors";
    let document = Fixture::new().document();
    for (name, supplier, copyright, license) in [
        (
            "com.google.guava:guava",
            "Organization: Google LLC",
            "Copyright (C) Guava",
            "Apache-2.0",
        ),
        (
            "org.jetbrains.intellij.deps:asm-all",
            "Organization: JetBrains s.r.o.",
            own_copyright,
            "BSD-3-Clause",
        ),
        // The metadata has no license for it, because its group is one of JetBrains.
        ("io.ktor:ktor-io", "Organization: JetBrains s.r.o.", own_copyright, "NOASSERTION"),
        (
            "com.jetbrains:secret",
            "Organization: JetBrains s.r.o.",
            own_copyright,
            "LicenseRef-JetBrains-User-Agreement",
        ),
        ("Trang", "Person: James Clark", "NOASSERTION", "Apache-2.0"),
    ] {
        let package = document.package(name);
        assert_eq!(package["supplier"], supplier, "{name}");
        assert_eq!(package["copyrightText"], copyright, "{name}");
        assert_eq!(package["licenseDeclared"], license, "{name}");
    }

    let mut fixture = Fixture::new();
    fixture.metadata["licenses"][0]["url"] = json!("https://github.com/apache/guava");
    fixture.metadata["licenses"][0]["copyrightText"] = Value::Null;
    let document = fixture.document();
    let apache = document.package("com.google.guava:guava");
    assert_eq!(apache["supplier"], "Organization: The Apache Software Foundation");
    assert_eq!(apache["copyrightText"], "Copyright (C) The Apache Software Foundation");
}

#[test]
fn a_fork_names_its_origin() {
    let mut fixture = Fixture::new();
    let document = fixture.document();
    let fork = "org.jetbrains.intellij.deps:asm-all";
    assert_eq!(document.related(fork, "VARIANT_OF"), ["org.ow2.asm:asm"]);
    assert_eq!(document.package(fork)["originator"], "Person: Eric Bruneton");
    assert_eq!(purl(document.package("org.ow2.asm:asm")), "pkg:maven/org.ow2.asm/asm@9.5");

    for (revision, source_info) in [
        (json!("f00"), "Forked from a revision f00 of https://example.com/asm"),
        (Value::Null, "Forked from https://example.com/asm, exact revision is not available"),
    ] {
        fixture.metadata["licenses"][2]["forkedFrom"] = json!({
            "groupId": "org.ow2.asm", "artifactId": "asm", "version": null, "revision": revision,
            "mavenRepositoryUrl": null, "sourceCodeUrl": "https://example.com/asm", "supplier": null,
        });
        let document = fixture.document();
        assert_eq!(document.package(fork)["sourceInfo"], source_info);
        assert_eq!(document.related(fork, "VARIANT_OF"), [] as [&str; 0]);
    }
}

#[test]
fn local_jars_have_a_name_and_no_coordinates() {
    let mut fixture = Fixture::new();
    // Two jars of one entry are one package, and a jar of JetBrains has the name of its file.
    fixture.metadata["libraries"].as_array_mut().unwrap().extend([
        library("@@//plugins/x/lib:trang-core", &[json!({"file": "trang-core.jar"})]),
        library("@@//plugins/x/lib:own", &[json!({"file": "own.jar"})]),
    ]);
    fixture.metadata["licenses"][4]["libraries"] = json!(["@@//plugins/x/lib:trang", "@@//plugins/x/lib:trang-core"]);
    fixture.metadata["licenses"][3]["libraries"] = json!(["@@ultimate_lib+//:secret", "@@//plugins/x/lib:own"]);
    fixture.layout["plugins"][1]["entries"].as_array_mut().unwrap().extend([
        entry("plugins/x/lib/x.jar", "//plugins/x/lib:trang-core", "trang-core.jar"),
        entry("plugins/x/lib/x.jar", "//plugins/x/lib:own", "own.jar"),
    ]);
    let document = fixture.document();
    let local = document.package("Trang");
    assert_eq!(local["versionInfo"], "custom revision");
    assert_eq!(local.get("externalRefs"), None);
    assert_eq!(local.get("checksums"), None);
    assert_eq!(document.package("own.jar")["versionInfo"], "IU-1");
}

#[test]
fn a_jar_that_a_plugin_names_by_file_is_found_by_the_file() {
    let mut fixture = Fixture::new();
    let jar = maven_jar(&format!("{URL}/maven-central"), "org.apache.maven:maven-model:3.9", 'f');
    let label = "@@lib+//:org.apache.maven/maven-model-3.9.jar";
    fixture.metadata["libraries"]
        .as_array_mut()
        .unwrap()
        .push(library(label, std::slice::from_ref(&jar)));
    fixture.metadata["licenses"]
        .as_array_mut()
        .unwrap()
        .push(license("Maven", &[label], &json!({})));
    fixture.layout["plugins"][1]["entries"].as_array_mut().unwrap().push(entry(
        "plugins/x/lib/x.jar",
        "@lib//:maven",
        "maven-model-3.9.jar",
    ));
    assert_eq!(
        fixture.document().package("org.apache.maven:maven-model")["licenseDeclared"],
        "Apache-2.0"
    );

    let other = "@@lib+//:other/maven-model-3.9.jar";
    fixture.metadata["libraries"].as_array_mut().unwrap().push(library(other, &[jar]));
    fixture
        .run()
        .assert_error("the distribution has the library @lib//:maven, and the library metadata does not");
}

#[test]
fn a_file_gives_the_document_of_its_checksums() {
    let mut fixture = Fixture::new();
    let expected = fixture.text();
    write_file(fixture.temp.path().join("ideaIU-1.tar.gz"), "abc");
    fixture.replace("--artifact-checksums", &["--artifact=ideaIU-1.tar.gz"]);
    assert_eq!(fixture.text(), expected);
}

#[test]
fn an_eap_has_the_agreement_of_an_eap() {
    let fixture = Fixture::new();
    let text = |fixture: &Fixture| fixture.document().0["hasExtractedLicensingInfos"][0]["extractedText"].clone();
    assert!(text(&fixture).as_str().unwrap().contains("User Agreement"));
    write_file(fixture.temp.path().join("info.xml"), application_info(true));
    assert!(text(&fixture).as_str().unwrap().contains("Preview Agreement"));
}

#[test]
fn the_runtime_names_its_openjdk() {
    let fixture = Fixture::new();
    let document = fixture.document();
    assert_eq!(document.related("jbr.tar.gz", "VARIANT_OF"), ["OpenJDK"]);
    let openjdk = document.package("OpenJDK");
    assert_eq!(openjdk["versionInfo"], "25.0.5.1");
    assert_eq!(openjdk["sourceInfo"], "Version 25.0.5.1 of https://github.com/openjdk/jdk25u");

    for version in ["25.0.5", "25..5b1", "jdk-25b1"] {
        write_file(fixture.temp.path().join("jbr.json"), runtime_archive(version));
        fixture
            .run()
            .assert_error(&format!("the version of the runtime is not <Java version>b<build>: {version:?}"));
    }
}

#[test]
fn a_distribution_without_a_runtime_has_no_runtime_package() {
    let mut fixture = Fixture::new();
    fixture.replace("--runtime-checksums", &[]);
    let document = fixture.document();
    assert_eq!(
        document.related("ideaIU-1.tar.gz", "CONTAINS"),
        ["./lib/util.jar", "./plugins/x/lib/x.jar"]
    );
    assert!(!document.names().iter().any(|name| name.contains("jbr") || *name == "OpenJDK"));
}

#[test]
fn invalid_input_fails() {
    let label = "the library @lib//:guava";
    type Case = (&'static str, fn(&mut Fixture), String);
    let cases: [Case; 7] = [
        (
            "a library without metadata",
            |fixture| {
                fixture.metadata["libraries"].as_array_mut().unwrap().remove(0);
            },
            "the distribution has the library @lib//:guava, and the library metadata does not".to_owned(),
        ),
        (
            "a local library without a license",
            |fixture| {
                fixture.metadata["licenses"].as_array_mut().unwrap().remove(4);
            },
            "the library //plugins/x/lib:trang has no license. Add a library_license for it".to_owned(),
        ),
        (
            "a library with two licenses",
            |fixture| fixture.metadata["licenses"][1]["transitive"] = json!(false),
            "the library @@lib+//:guava has two licenses".to_owned(),
        ),
        (
            "an unknown SPDX identifier",
            |fixture| fixture.metadata["licenses"][0]["spdxIdentifier"] = json!("Apache-2"),
            format!("{label}: \"Apache-2\" is not an SPDX license expression"),
        ),
        (
            "a URL of another artifact",
            |fixture| fixture.metadata["libraries"][0]["jars"][0]["url"] = json!("https://example.com/guava.jar"),
            format!("{label}: the URL https://example.com/guava.jar is not the URL of com.google.guava:guava:33.0"),
        ),
        (
            "a library without a label",
            |fixture| fixture.layout["plugins"][1]["entries"][0]["label"] = Value::Null,
            "a library of lib has no path or no label".to_owned(),
        ),
        (
            "a content without a library",
            |fixture| fixture.layout["plugins"] = json!([]),
            "names no library".to_owned(),
        ),
    ];
    for (name, change, message) in cases {
        let mut fixture = Fixture::new();
        change(&mut fixture);
        let result = fixture.run();
        assert_eq!(result.code, 1, "{name}");
        assert!(result.errors.contains(&message), "{name}: {}", result.errors);
    }
}

#[test]
fn an_invalid_command_line_is_a_usage_error() {
    for (removed, added, message) in [
        ("--artifact-checksums", "", "state either --artifact or --artifact-checksums"),
        ("", "--artifact=x", "state either --artifact or --artifact-checksums"),
        (
            "--build-date",
            "--build-date=2026-12-28",
            "--build-date is not a number of seconds: \"2026-12-28\"",
        ),
        ("--jar-checksums", "", "--jar-checksums is required"),
        ("", "--unknown=1", "--unknown"),
    ] {
        let mut fixture = Fixture::new();
        if !removed.is_empty() {
            fixture.replace(removed, &[]);
        }
        if !added.is_empty() {
            fixture.options.push(added.to_owned());
        }
        let result = fixture.run();
        assert_eq!(result.code, 2, "{removed} {added}");
        assert!(result.errors.contains(message), "{removed} {added}: {}", result.errors);
    }
}
