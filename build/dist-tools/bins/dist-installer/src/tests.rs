// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;
use std::fs::{self, File};
use std::io::{Cursor, Read as _, Write as _};
use std::path::Path;

#[cfg(unix)]
use nativesig::{Kind, State};
use serde_json::Value;
use testkit::native::pe;
#[cfg(unix)]
use testkit::native::{MH_DYLIB, MachOSignature, mac_signature, mach_o, windows_signature};
use testkit::{TempDir, write_file};
use zip::CompressionMethod;
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};

use crate::{run, run_with_output};

mod archive;
mod cross_platform_zip;
mod signing;

fn args(values: &[&str]) -> Vec<OsString> {
    values.iter().map(OsString::from).collect()
}

fn run_json(arguments: &[String]) -> (u8, Value, String) {
    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output(arguments.iter().map(OsString::from), &mut stdout, &mut stderr);
    let stderr = String::from_utf8(stderr).unwrap();
    let report: Value = serde_json::from_slice(&stdout).unwrap_or_else(|error| {
        panic!(
            "invalid JSON stdout: {error}\nstdout={:?}\nstderr={stderr:?}",
            String::from_utf8_lossy(&stdout)
        )
    });
    (code, report, stderr)
}

fn write_jar(path: &Path, entries: &[(&str, &[u8])]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    let mut writer = ZipWriter::new(File::create(path).unwrap());
    for (name, data) in entries {
        writer.start_file(*name, SimpleFileOptions::default()).unwrap();
        writer.write_all(data).unwrap();
    }
    writer.finish().unwrap();
}

#[test]
fn an_unknown_command_is_refused() {
    let mut errors = Vec::new();
    assert_eq!(run(args(&["unknown"]), &mut errors), 1);
    assert!(String::from_utf8(errors).unwrap().contains("unknown command 'unknown'"));
}

#[test]
fn a_missing_command_is_refused() {
    let mut errors = Vec::new();
    assert_eq!(run(Vec::<OsString>::new(), &mut errors), 1);
    assert!(String::from_utf8(errors).unwrap().contains("usage: dist-installer"));
}

#[test]
fn unsupported_format_and_empty_out_are_refused() {
    let temporary = TempDir::new();
    let home = temporary.path().join("home");
    fs::create_dir_all(&home).unwrap();

    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output(
        [
            OsString::from("junk-files"),
            OsString::from(format!("--dir={}", home.display())),
            OsString::from("--format=xml"),
        ],
        &mut stdout,
        &mut stderr,
    );
    assert_eq!(code, 1);
    assert_eq!(stdout, b"");
    assert!(String::from_utf8(stderr).unwrap().contains("unsupported --format value"));

    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output(
        [
            OsString::from("junk-files"),
            OsString::from(format!("--dir={}", home.display())),
            OsString::from("--out="),
        ],
        &mut stdout,
        &mut stderr,
    );
    assert_eq!(code, 1);
    assert_eq!(stdout, b"");
    assert!(String::from_utf8(stderr).unwrap().contains("--out must not be empty"));
}

#[test]
fn out_is_optional_in_text_mode() {
    let temporary = TempDir::new();
    let home = temporary.path().join("home");
    write_file(home.join("lib/app.jar"), "jar");
    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output(
        [OsString::from("junk-files"), OsString::from(format!("--dir={}", home.display()))],
        &mut stdout,
        &mut stderr,
    );
    assert_eq!(code, 0);
    assert_eq!(stdout, b"");
    assert_eq!(stderr, b"");
}

#[test]
fn junk_files_json_report_schema() {
    let temporary = TempDir::new();
    let home = temporary.path().join("home");
    write_file(home.join("lib/app.jar"), "jar");
    let arguments = vec![
        "junk-files".to_owned(),
        format!("--dir={}", home.display()),
        "--format=json".to_owned(),
    ];

    let (code, report, stderr) = run_json(&arguments);
    assert_eq!(code, 0);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("junk-files".to_owned()));
    assert!(report.get("error").is_none());
    assert_eq!(report["problems"], serde_json::json!([]));

    let junk = home.join("lib/.DS_Store");
    write_file(&junk, "");
    let (code, report, stderr) = run_json(&arguments);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert_eq!(report["command"], Value::String("junk-files".to_owned()));
    assert!(report["error"].as_str().unwrap().contains("has 1 junk file(s)"));
    assert_eq!(report["problems"], serde_json::json!([junk.display().to_string()]));
}

#[test]
fn native_signatures_json_report_schema() {
    let temporary = TempDir::new();
    let home = temporary.path().join("home");
    write_jar(&home.join("lib/clean.jar"), &[("a/A.txt", b"text")]);
    let arguments = vec![
        "native-signatures".to_owned(),
        format!("--dir={}", home.display()),
        "--format=json".to_owned(),
    ];

    let (code, report, stderr) = run_json(&arguments);
    assert_eq!(code, 0);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("native-signatures".to_owned()));
    assert!(report.get("error").is_none());
    assert_eq!(report["problems"], serde_json::json!([]));

    write_jar(&home.join("lib/unsigned.jar"), &[("a.dll", &pe(None))]);
    let (code, report, stderr) = run_json(&arguments);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert_eq!(report["command"], Value::String("native-signatures".to_owned()));
    assert!(report["error"].as_str().unwrap().contains("unsigned native file(s)"));
    assert_eq!(report["problems"], serde_json::json!(["lib/unsigned.jar!/a.dll"]));

    let missing = temporary.path().join("missing");
    let (code, report, stderr) = run_json(&[
        "native-signatures".to_owned(),
        format!("--dir={}", missing.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert!(report["error"].as_str().unwrap().contains("is not a directory"));
    assert_eq!(report["problems"], serde_json::json!([]));
}

#[test]
fn check_class_files_json_report_schema() {
    let temporary = TempDir::new();
    let rules = temporary.path().join("rules.json");
    write_file(&rules, r#"{"versions": {"": "1.8"}}"#);
    let dist = temporary.path().join("dist");
    write_file(dist.join("Ok.class"), [0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, 52]);
    let arguments = vec![
        "check-class-files".to_owned(),
        format!("--dir={}", dist.display()),
        format!("--rules={}", rules.display()),
        "--format=json".to_owned(),
    ];

    let (code, report, stderr) = run_json(&arguments);
    assert_eq!(code, 0);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("check-class-files".to_owned()));
    assert!(report.get("error").is_none());
    assert_eq!(report["problems"], serde_json::json!([]));

    write_file(dist.join("TooNew.class"), [0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, 53]);
    let (code, report, stderr) = run_json(&arguments);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert_eq!(report["command"], Value::String("check-class-files".to_owned()));
    assert!(report["error"].as_str().unwrap().contains("1 problems in the class files under"));
    assert_eq!(
        report["problems"],
        serde_json::json!(["TooNew.class: .class file version 53 exceeds expected 52"])
    );

    let unused_rules = temporary.path().join("unused.json");
    write_file(&unused_rules, r#"{"versions": {"": "25", "lib/missing.jar": "1.8"}}"#);
    let (code, report, stderr) = run_json(&[
        "check-class-files".to_owned(),
        format!("--dir={}", dist.display()),
        format!("--rules={}", unused_rules.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert_eq!(report["command"], Value::String("check-class-files".to_owned()));
    assert!(report["error"].as_str().unwrap().contains("match no class file"));
    assert_eq!(report["problems"], serde_json::json!([]));
}

#[test]
fn help_flag_works_for_all_new_commands() {
    for command in ["plugin-repository-xml", "blockmap", "help-plugin", "sign-native-jar"] {
        let mut stdout = Vec::new();
        let mut stderr = Vec::new();
        let code = run_with_output(args(&[command, "--help"]), &mut stdout, &mut stderr);
        assert_eq!(code, 0, "command={command}");
        assert_eq!(stderr, b"", "command={command}");
        assert!(
            String::from_utf8(stdout)
                .unwrap()
                .contains(&format!("usage: dist-installer {command}")),
            "command={command}"
        );
    }
}

#[test]
fn plugin_repository_xml_writes_xml_and_bundles_with_json_report() {
    let temporary = TempDir::new();
    let repo = temporary.path().join("repo");
    let first_zip = repo.join("alpha.zip");
    let second_zip = repo.join("sub/beta.zip");
    write_jar(&first_zip, &[("a.txt", b"alpha")]);
    write_jar(&second_zip, &[("b.txt", b"beta-payload")]);

    let second_xml_file = temporary.path().join("beta-plugin.xml");
    write_file(
        &second_xml_file,
        "<idea-plugin><id>com.example.beta</id><name>Beta</name><vendor>JetBrains</vendor><version>1.0</version></idea-plugin>",
    );
    let icon = temporary.path().join("bundle.svg");
    write_file(&icon, "<svg/>");

    let spec = temporary.path().join("spec.json");
    write_file(
        &spec,
        serde_json::json!({
            "buildNumber": "263.100.5",
            "plugins": [
                {
                    "zip": first_zip,
                    "pluginXml": "<idea-plugin><id>com.example.alpha</id><name>Alpha</name><vendor>JetBrains</vendor><category>Tools</category></idea-plugin>"
                },
                {
                    "zip": "sub/beta.zip",
                    "pluginXmlFile": second_xml_file
                }
            ],
            "bundles": [
                {
                    "id": "demo-bundle",
                    "name": "Demo Bundle",
                    "vendor": "JetBrains",
                    "description": "Demo description",
                    "included": ["com.example.alpha"],
                    "recommended": ["com.example.beta"],
                    "iconSvg": icon,
                    "productCode": "IU"
                }
            ]
        })
        .to_string(),
    );

    let (code, report, stderr) = run_json(&[
        "plugin-repository-xml".to_owned(),
        format!("--spec={}", spec.display()),
        format!("--dir={}", repo.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("plugin-repository-xml".to_owned()));
    assert_eq!(report["pluginCount"], serde_json::json!(2));
    assert_eq!(report["bundleCount"], serde_json::json!(1));

    let plugins_xml = fs::read_to_string(repo.join("plugins.xml")).unwrap();
    assert!(plugins_xml.contains("<id>com.example.alpha</id>"));
    assert!(plugins_xml.contains("<id>com.example.beta</id>"));
    assert!(plugins_xml.contains("<download-url>sub/beta.zip</download-url>"));
    assert!(plugins_xml.contains("<bundle id=\"demo-bundle\""));

    let bundle_json: Value = serde_json::from_str(&fs::read_to_string(repo.join("bundles/demo-bundle.json")).unwrap()).unwrap();
    assert_eq!(bundle_json["id"], "demo-bundle");
    assert_eq!(bundle_json["version"], "263.100.5");
    assert!(bundle_json["icon"].as_str().unwrap().starts_with("data:image/svg+xml;base64,"));

    let bad_spec = temporary.path().join("bad-spec.json");
    write_file(&bad_spec, r#"{"buildNumber":"","plugins":[]}"#);
    let (code, report, stderr) = run_json(&[
        "plugin-repository-xml".to_owned(),
        format!("--spec={}", bad_spec.display()),
        format!("--dir={}", repo.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert_eq!(report["command"], Value::String("plugin-repository-xml".to_owned()));
    assert!(report["error"].as_str().unwrap().contains("buildNumber must not be empty"));
}

#[test]
fn blockmap_writes_blockmap_and_hash_with_json_report() {
    let temporary = TempDir::new();
    let first = temporary.path().join("first.zip");
    let second = temporary.path().join("second.zip");
    write_jar(&first, &[("one.txt", b"first zip contents")]);
    write_jar(&second, &[("two.txt", b"second zip contents")]);

    let (code, report, stderr) = run_json(&[
        "blockmap".to_owned(),
        format!("--file={}", first.display()),
        format!("--file={}", second.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("blockmap".to_owned()));
    let outputs = report["outputs"].as_array().unwrap();
    assert_eq!(outputs.len(), 2);

    for (path, output) in [(&first, &outputs[0]), (&second, &outputs[1])] {
        let blockmap_path = Path::new(output["blockmap"].as_str().unwrap());
        let hash_path = Path::new(output["hash"].as_str().unwrap());
        assert_eq!(output["file"].as_str().unwrap(), path.display().to_string());
        assert!(blockmap_path.is_file());
        assert!(hash_path.is_file());

        let mut archive = ZipArchive::new(File::open(blockmap_path).unwrap()).unwrap();
        assert_eq!(archive.len(), 1);
        assert_eq!(archive.by_index(0).unwrap().name().unwrap(), "blockmap.json");

        let hash_json: Value = serde_json::from_str(&fs::read_to_string(hash_path).unwrap()).unwrap();
        assert_eq!(hash_json["algorithm"], "SHA-256");
        assert_ne!(hash_json["hash"].as_str().unwrap(), "");
    }

    let missing = temporary.path().join("missing.zip");
    let (code, report, stderr) = run_json(&[
        "blockmap".to_owned(),
        format!("--file={}", missing.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert_eq!(report["command"], Value::String("blockmap".to_owned()));
    assert!(report["error"].as_str().unwrap().contains("cannot read"));

    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    assert_eq!(run_with_output(args(&["blockmap"]), &mut stdout, &mut stderr), 1);
    assert!(String::from_utf8(stderr).unwrap().contains("--file is required"));
}

#[test]
fn help_plugin_writes_zip_with_json_and_text_modes() {
    let temporary = TempDir::new();
    let main_dir = temporary.path().join("classes");
    write_file(main_dir.join("com/jetbrains/builtInHelp/Manager.class"), "cls");
    write_file(main_dir.join("com/jetbrains/builtInHelp/indexer/HelpIndexer.class"), "skip");
    let lib_jar = temporary.path().join("lucene-core.jar");
    write_jar(&lib_jar, &[("org/apache/lucene/Marker.class", b"ok")]);

    let topics = temporary.path().join("topics");
    let images = temporary.path().join("images");
    let search = temporary.path().join("search");
    let zh_topics = temporary.path().join("zh-cn/topics");
    let zh_search = temporary.path().join("zh-cn/search");
    write_file(topics.join("app.js"), "console.log('hi');");
    write_file(images.join("logo.png"), "png");
    write_file(search.join("index.dat"), "idx");
    write_file(zh_topics.join("app.js"), "console.log('zh');");
    write_file(zh_search.join("index.dat"), "zh-idx");

    let out = temporary.path().join("out/IntelliJIDEAHelp.zip");
    let (code, report, stderr) = run_json(&[
        "help-plugin".to_owned(),
        "--product-name=IntelliJ IDEA".to_owned(),
        "--build-number=263.7307.150".to_owned(),
        "--expected-directory=IntelliJIDEAHelp".to_owned(),
        format!("--main-jar={}", main_dir.display()),
        format!("--lib-jar={}", lib_jar.display()),
        format!("--topics={}", topics.display()),
        format!("--images={}", images.display()),
        format!("--search={}", search.display()),
        format!("--zh-cn-topics={}", zh_topics.display()),
        format!("--zh-cn-search={}", zh_search.display()),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("help-plugin".to_owned()));
    assert_eq!(report["directoryName"], "IntelliJIDEAHelp");
    assert_eq!(report["out"], out.display().to_string());
    let plugin_xml = report["pluginXml"].as_str().unwrap();
    assert!(plugin_xml.contains("<id>bundled-intellij-idea-help</id>"));
    assert!(plugin_xml.contains("since-build=\"263.7307.150\""));

    let mut archive = ZipArchive::new(File::open(&out).unwrap()).unwrap();
    let names: Vec<String> = (0..archive.len())
        .map(|index| archive.by_index(index).unwrap().name().unwrap().into_owned())
        .collect();
    assert!(names.contains(&"IntelliJIDEAHelp/lib/intellij-idea-help.jar".to_owned()));
    assert!(names.contains(&"IntelliJIDEAHelp/lib/help-intellij-idea-assets.jar".to_owned()));
    assert!(names.contains(&"IntelliJIDEAHelp/lib/lucene-core.jar".to_owned()));

    let mut inner_bytes = Vec::new();
    archive
        .by_name("IntelliJIDEAHelp/lib/intellij-idea-help.jar")
        .unwrap()
        .read_to_end(&mut inner_bytes)
        .unwrap();
    let mut inner_jar = ZipArchive::new(Cursor::new(inner_bytes)).unwrap();
    let inner_names: Vec<String> = (0..inner_jar.len())
        .map(|index| inner_jar.by_index(index).unwrap().name().unwrap().into_owned())
        .collect();
    assert!(inner_names.contains(&"com/jetbrains/builtInHelp/Manager.class".to_owned()));
    assert!(
        !inner_names.iter().any(|name| name.contains("HelpIndexer")),
        "HelpIndexer must be excluded from built-in help jar: {inner_names:?}"
    );

    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output(
        [
            OsString::from("help-plugin"),
            OsString::from("--product-name=GoLand"),
            OsString::from("--application-info=app.xml"),
            OsString::from("--build-number=263.1.2"),
            OsString::from(format!("--main-jar={}", main_dir.display())),
            OsString::from(format!("--topics={}", topics.display())),
            OsString::from(format!("--search={}", search.display())),
            OsString::from(format!("--out={}", out.display())),
        ],
        &mut stdout,
        &mut stderr,
    );
    assert_eq!(code, 1);
    assert!(String::from_utf8(stderr).unwrap().contains("mutually exclusive"));
}

#[test]
fn sign_native_jar_validates_argv_and_handles_noop_jar() {
    let temporary = TempDir::new();
    let jar = temporary.path().join("plain.jar");
    write_jar(&jar, &[("com/example/Main.class", b"class-bytes")]);
    let entitlements = temporary.path().join("entitlements.plist");
    write_file(&entitlements, "<plist/>");
    let sign_options = temporary.path().join("sign-options.txt");
    write_file(
        &sign_options,
        format!(
            "client-version=2026.12.12\n\
             mac-content-type=application/x-mac-app-bin\n\
             mac-entitlements={}\n\
             mac-certificate={}\n\
             mac-certificate-property=codesignMacCertificate\n\
             windows-content-type=application/x-exe\n\
             windows-certificate={}\n\
             windows-certificate-property=codesignWindowsCertificate\n",
            entitlements.display(),
            testkit::native::MAC_FINGERPRINT,
            testkit::native::WINDOWS_FINGERPRINT,
        ),
    );
    let credentials = temporary.path().join("creds.txt");
    write_file(&credentials, "SERVICE_ACCOUNT_NAME=test\nSERVICE_ACCOUNT_TOKEN=secret\n");
    let fake_client = temporary.path().join("client");
    write_file(&fake_client, "");

    let overlay = temporary.path().join("overlay.zip");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", overlay.display()),
        format!("--sign-client={}", fake_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("sign-native-jar".to_owned()));
    assert_eq!(report["output"], overlay.display().to_string());
    assert_eq!(report["signedFiles"], serde_json::json!([]));
    assert!(overlay.is_file());

    let out_jar = temporary.path().join("signed.jar");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--out={}", out_jar.display()),
        format!("--sign-client={}", fake_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["signedFiles"], serde_json::json!([]));
    assert!(out_jar.is_file());

    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output(
        [
            OsString::from("sign-native-jar"),
            OsString::from(format!("--candidates={}", jar.display())),
            OsString::from(format!("--out={}", out_jar.display())),
            OsString::from(format!("--sign-client={}", fake_client.display())),
            OsString::from(format!("--sign-options={}", sign_options.display())),
            OsString::from(format!("--sign-credentials={}", credentials.display())),
        ],
        &mut stdout,
        &mut stderr,
    );
    assert_eq!(code, 1);
    assert!(String::from_utf8(stderr).unwrap().contains("--candidates requires --overlay"));
}

#[test]
fn json_mode_reports_argv_and_usage_errors_as_json() {
    let temporary = TempDir::new();
    let repo = temporary.path().join("repo");

    let cases: [(&str, Vec<String>, &str); 6] = [
        (
            "blockmap",
            vec!["blockmap".to_owned(), "--format=json".to_owned()],
            "--file is required",
        ),
        (
            "plugin-repository-xml",
            vec![
                "plugin-repository-xml".to_owned(),
                format!("--dir={}", repo.display()),
                "--format=json".to_owned(),
            ],
            "--spec is required",
        ),
        (
            "help-plugin",
            vec!["help-plugin".to_owned(), "--format=json".to_owned()],
            "--main-jar is required",
        ),
        (
            "sign-native-jar",
            vec!["sign-native-jar".to_owned(), "--format=json".to_owned()],
            "--sign-client is required",
        ),
        (
            "junk-files",
            vec![
                "junk-files".to_owned(),
                format!("--dir={}", repo.display()),
                "--unknown=1".to_owned(),
                "--format=json".to_owned(),
            ],
            "unknown option: --unknown",
        ),
        (
            "unknown-cmd",
            vec!["unknown-cmd".to_owned(), "--format=json".to_owned()],
            "unknown command 'unknown-cmd'",
        ),
    ];

    for (expected_command, argv, expected_error) in cases {
        let (code, report, stderr) = run_json(&argv);
        assert_eq!(code, 1, "argv={argv:?}");
        assert_eq!(stderr, "", "argv={argv:?}");
        assert_eq!(report["ok"], Value::Bool(false), "argv={argv:?}");
        assert_eq!(report["command"], Value::String(expected_command.to_owned()), "argv={argv:?}");
        assert_eq!(report["problems"], serde_json::json!([]), "argv={argv:?}");
        assert!(
            report["error"].as_str().unwrap().contains(expected_error),
            "argv={argv:?}, report={report}"
        );
    }
}

#[test]
fn plugin_repository_xml_matches_golden_ordering_escaping_and_depends() {
    let temporary = TempDir::new();
    let repo = temporary.path().join("repo");
    let p10 = repo.join("p10.zip");
    let p2 = repo.join("dir/p2.zip");
    let misc = repo.join("misc.zip");
    write_jar(&p10, &[("a.txt", b"10")]);
    write_jar(&p2, &[("b.txt", b"22")]);
    write_jar(&misc, &[("c.txt", b"misc")]);
    let p10_size = fs::metadata(&p10).unwrap().len();
    let p2_size = fs::metadata(&p2).unwrap().len();
    let misc_size = fs::metadata(&misc).unwrap().len();

    let spec = temporary.path().join("spec.json");
    write_file(
        &spec,
        serde_json::json!({
            "buildNumber": "263.10.1",
            "plugins": [
                {
                    "zip": p10,
                    "pluginXml": "<idea-plugin><id>com.example.p10</id><name>Plugin 10 &amp; Co</name><vendor>JetBrains &lt;Dev&gt;</vendor><category>A &amp; B</category><version>2.0</version><description>Desc &lt;b&gt;10&lt;/b&gt;</description><dependencies><plugin id=\"com.intellij.modules.lang\"/><plugin id=\"com.example.dep\"/></dependencies></idea-plugin>"
                },
                {
                    "zip": p2,
                    "pluginXml": "<idea-plugin><id>com.example.p2</id><name>Plugin 2</name><vendor>JetBrains</vendor><category>A &amp; B</category><idea-version since-build=\"263.1\" until-build=\"263.*\"/></idea-plugin>"
                },
                {
                    "zip": misc,
                    "pluginXml": "<idea-plugin><id>com.example.misc</id><name>Misc Plugin</name><vendor>JetBrains</vendor></idea-plugin>"
                }
            ],
            "bundles": [
                {
                    "id": "b1",
                    "name": "Bundle \"1\" & More",
                    "vendor": "JetBrains",
                    "description": "Bundle desc",
                    "included": ["com.example.p2"],
                    "recommended": ["com.example.p10"]
                }
            ]
        })
        .to_string(),
    );

    let (code, report, stderr) = run_json(&[
        "plugin-repository-xml".to_owned(),
        format!("--spec={}", spec.display()),
        format!("--dir={}", repo.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));

    let expected = [
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>",
        "<plugin-repository>",
        "  <category name=\"A &amp; B\">",
        &format!("<idea-plugin size=\"{p2_size}\">"),
        "  <name>Plugin 2</name>",
        "  <id>com.example.p2</id>",
        "  <idea-version since-build=\"263.1\" until-build=\"263.*\"/>",
        "  <vendor>JetBrains</vendor>",
        "  <download-url>dir/p2.zip</download-url>",
        "  ",
        "  ",
        &format!("</idea-plugin><idea-plugin size=\"{p10_size}\">"),
        "  <name>Plugin 10 &amp; Co</name>",
        "  <id>com.example.p10</id>",
        "  <version>2.0</version>",
        "  <idea-version since-build=\"263.10.1\" until-build=\"263.10.1\"/>",
        "  <vendor>JetBrains &lt;Dev&gt;</vendor>",
        "  <download-url>p10.zip</download-url>",
        "  <description><![CDATA[Desc <b>10</b>]]></description>",
        "  <depends>com.intellij.modules.lang</depends><depends>com.example.dep</depends>",
        "</idea-plugin>  </category>",
        "  <category name=\"Misc\">",
        &format!("<idea-plugin size=\"{misc_size}\">"),
        "  <name>Misc Plugin</name>",
        "  <id>com.example.misc</id>",
        "  <idea-version since-build=\"263.10.1\" until-build=\"263.10.1\"/>",
        "  <vendor>JetBrains</vendor>",
        "  <download-url>misc.zip</download-url>",
        "  ",
        "  ",
        "</idea-plugin>  </category>",
        "  <bundle id=\"b1\" name=\"Bundle &quot;1&quot; &amp; More\" vendor=\"JetBrains\" version=\"263.10.1\" since-build=\"263.10.1\" until-build=\"263.10.1\" download-url=\"bundles/b1.json\">",
        "    <included-plugin id=\"com.example.p2\"/>",
        "    <recommended-plugin id=\"com.example.p10\"/>",
        "  </bundle>",
        "</plugin-repository>",
        "",
    ]
    .join("\n");
    let actual = fs::read_to_string(repo.join("plugins.xml")).unwrap();
    assert_eq!(actual, expected);
}

#[test]
fn help_plugin_supports_application_info_build_number_file_and_determinism() {
    let temporary = TempDir::new();
    let app_info = temporary.path().join("ApplicationInfo.xml");
    write_file(
        &app_info,
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2026" minor="3" eap="true"/>
  <company name="JetBrains s.r.o."/>
  <build number="IU-__BUILD__" date="__BUILD_DATE__"/>
  <names product="IDEA" fullname="IntelliJ IDEA" script="idea"/>
</component>"#,
    );
    let build_number_file = temporary.path().join("build.txt");
    write_file(&build_number_file, "263.42.9\n");

    let main_jar = temporary.path().join("built-in-help.jar");
    write_jar(
        &main_jar,
        &[
            ("com/jetbrains/builtInHelp/Manager.class", b"mgr"),
            ("com/jetbrains/builtInHelp/indexer/HelpIndexer.class", b"skip"),
        ],
    );
    let topics = temporary.path().join("topics");
    let search = temporary.path().join("search");
    write_file(topics.join("index.html"), "<html>ok</html>");
    write_file(search.join("index.dat"), "idx");

    let first_out = temporary.path().join("first.zip");
    let second_out = temporary.path().join("second.zip");
    for out in [&first_out, &second_out] {
        let (code, report, stderr) = run_json(&[
            "help-plugin".to_owned(),
            format!("--application-info={}", app_info.display()),
            format!("--build-number-file={}", build_number_file.display()),
            format!("--main-jar={}", main_jar.display()),
            format!("--topics={}", topics.display()),
            format!("--search={}", search.display()),
            format!("--out={}", out.display()),
            "--format=json".to_owned(),
        ]);
        assert_eq!(code, 0, "stderr={stderr}");
        assert_eq!(stderr, "");
        assert_eq!(report["ok"], Value::Bool(true));
        assert_eq!(report["directoryName"], "IntelliJIDEAHelp");
        assert!(report["pluginXml"].as_str().unwrap().contains("since-build=\"263.42.9\""));
    }
    assert_eq!(
        fs::read(&first_out).unwrap(),
        fs::read(&second_out).unwrap(),
        "help-plugin output must be deterministic"
    );

    let empty_build = temporary.path().join("empty-build.txt");
    write_file(&empty_build, "   \n");
    let (code, report, stderr) = run_json(&[
        "help-plugin".to_owned(),
        format!("--application-info={}", app_info.display()),
        format!("--build-number-file={}", empty_build.display()),
        format!("--main-jar={}", main_jar.display()),
        format!("--topics={}", topics.display()),
        format!("--search={}", search.display()),
        format!("--out={}", temporary.path().join("fail.zip").display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert!(report["error"].as_str().unwrap().contains("is empty"));
}

#[cfg(unix)]
#[test]
fn sign_native_jar_signs_mach_o_with_kinds_verification_parity_and_in_place_safety() {
    use std::os::unix::fs::PermissionsExt as _;

    let temporary = TempDir::new();
    let unsigned_mac = mach_o(MH_DYLIB, &MachOSignature::None);
    let signed_mac = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let unsigned_dll = pe(None);
    let signed_dll = pe(Some(&windows_signature()));
    assert_eq!(nativesig::state(Kind::Mac, &unsigned_mac).unwrap(), State::Unsigned);
    assert!(matches!(nativesig::state(Kind::Mac, &signed_mac).unwrap(), State::Signed(_)));
    assert!(matches!(nativesig::state(Kind::Windows, &signed_dll).unwrap(), State::Signed(_)));

    let fixture_dir = temporary.path().join("signed-fixtures");
    fs::create_dir_all(&fixture_dir).unwrap();
    fs::write(fixture_dir.join("signed.dylib"), &signed_mac).unwrap();
    fs::write(fixture_dir.join("signed.dll"), &signed_dll).unwrap();

    let jar = temporary.path().join("native.jar");
    {
        let mut writer = ZipWriter::new(File::create(&jar).unwrap());
        writer
            .start_file(
                "com/example/Main.class",
                SimpleFileOptions::default().compression_method(CompressionMethod::Deflated),
            )
            .unwrap();
        writer.write_all(b"class-bytes-for-deflate-check").unwrap();
        writer
            .start_file(
                "mac/libnative.dylib",
                SimpleFileOptions::default().compression_method(CompressionMethod::Stored),
            )
            .unwrap();
        writer.write_all(&unsigned_mac).unwrap();
        writer
            .start_file(
                "win/native.dll",
                SimpleFileOptions::default().compression_method(CompressionMethod::Deflated),
            )
            .unwrap();
        writer.write_all(&unsigned_dll).unwrap();
        writer
            .start_file(
                "linux/libnative.so",
                SimpleFileOptions::default().compression_method(CompressionMethod::Deflated),
            )
            .unwrap();
        writer.write_all(b"\x7fELFlinux").unwrap();
        writer.finish().unwrap();
    }
    let original_jar_bytes = fs::read(&jar).unwrap();

    let entitlements = temporary.path().join("entitlements.plist");
    write_file(&entitlements, "<plist/>");
    let sign_options = temporary.path().join("sign-options.txt");
    write_file(
        &sign_options,
        format!(
            "client-version=2026.12.12\n\
             mac-content-type=application/x-mac-app-bin\n\
             mac-entitlements={}\n\
             mac-certificate={}\n\
             mac-certificate-property=codesignMacCertificate\n\
             windows-content-type=application/x-exe\n\
             windows-certificate={}\n\
             windows-certificate-property=codesignWindowsCertificate\n",
            entitlements.display(),
            testkit::native::MAC_FINGERPRINT,
            testkit::native::WINDOWS_FINGERPRINT,
        ),
    );
    let credentials = temporary.path().join("creds.txt");
    write_file(&credentials, "SERVICE_ACCOUNT_NAME=test\nSERVICE_ACCOUNT_TOKEN=secret\n");

    let real_mock_client = temporary.path().join("real-sign-client.sh");
    write_file(
        &real_mock_client,
        format!(
            "#!/bin/sh\n\
             set -eu\n\
             out_dir=\"\"\n\
             file=\"\"\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out_dir=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) ;;\n\
                 *) file=\"$arg\" ;;\n\
               esac\n\
             done\n\
             mkdir -p \"$out_dir\"\n\
             base=\"$(basename \"$file\")\"\n\
             case \"$base\" in\n\
               *.dylib) cp '{}' \"$out_dir/$base\" ;;\n\
               *.dll) cp '{}' \"$out_dir/$base\" ;;\n\
               *) cp \"$file\" \"$out_dir/$base\" ;;\n\
             esac\n",
            fixture_dir.join("signed.dylib").display(),
            fixture_dir.join("signed.dll").display(),
        ),
    );
    fs::set_permissions(&real_mock_client, fs::Permissions::from_mode(0o755)).unwrap();

    // 1. --kinds=mac signs only Mach-O and leaves Windows PE and Linux ELF untouched, preserving entry set and compression.
    let mac_out = temporary.path().join("mac-signed.jar");
    let signed_list = temporary.path().join("signed-mac.txt");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--out={}", mac_out.display()),
        format!("--sign-client={}", real_mock_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        format!("--signed-files={}", signed_list.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["signedFiles"], serde_json::json!(["mac/libnative.dylib"]));
    assert_eq!(fs::read_to_string(&signed_list).unwrap(), "mac/libnative.dylib\n");

    let mut archive = ZipArchive::new(File::open(&mac_out).unwrap()).unwrap();
    let entries: Vec<(String, CompressionMethod)> = (0..archive.len())
        .map(|index| {
            let entry = archive.by_index(index).unwrap();
            (entry.name().unwrap().into_owned(), entry.compression())
        })
        .collect();
    assert_eq!(
        entries,
        vec![
            ("com/example/Main.class".to_owned(), CompressionMethod::Deflated),
            ("mac/libnative.dylib".to_owned(), CompressionMethod::Stored),
            ("win/native.dll".to_owned(), CompressionMethod::Deflated),
            ("linux/libnative.so".to_owned(), CompressionMethod::Deflated),
        ],
        "signed jar must preserve exact entry set, order, and compression without adding __index__"
    );
    let mut out_mac = Vec::new();
    archive.by_name("mac/libnative.dylib").unwrap().read_to_end(&mut out_mac).unwrap();
    assert_eq!(out_mac, signed_mac);
    let mut out_dll = Vec::new();
    archive.by_name("win/native.dll").unwrap().read_to_end(&mut out_dll).unwrap();
    assert_eq!(out_dll, unsigned_dll, "--kinds=mac must not modify Windows PE");

    // 2. --overlay equal to --library or --candidates (even via non-canonical path or symlink) is refused without touching input.
    let sub = temporary.path().join("sub");
    fs::create_dir_all(&sub).unwrap();
    let alias_jar = sub.join("..").join("native.jar");
    let jar_symlink = temporary.path().join("native-link.jar");
    std::os::unix::fs::symlink(&jar, &jar_symlink).unwrap();
    for (input_flag, input_path, overlay_path) in [
        ("--library", &jar, &alias_jar),
        ("--candidates", &jar, &alias_jar),
        ("--library", &jar, &jar_symlink),
        ("--library", &jar_symlink, &jar),
    ] {
        let (code, report, stderr) = run_json(&[
            "sign-native-jar".to_owned(),
            format!("{input_flag}={}", input_path.display()),
            format!("--overlay={}", overlay_path.display()),
            format!("--sign-client={}", real_mock_client.display()),
            format!("--sign-options={}", sign_options.display()),
            format!("--sign-credentials={}", credentials.display()),
            "--format=json".to_owned(),
        ]);
        assert_eq!(code, 1, "input_flag={input_flag}, overlay={}", overlay_path.display());
        assert_eq!(stderr, "");
        assert_eq!(report["ok"], Value::Bool(false));
        assert!(
            report["error"].as_str().unwrap().contains("must not be the same file"),
            "report={report}"
        );
        assert_eq!(fs::read(&jar).unwrap(), original_jar_bytes, "input jar must remain intact");
    }

    // 2b. --out given as a symlink to the input replaces the symlink with a regular file and leaves the target intact.
    let out_symlink = temporary.path().join("out-link.jar");
    std::os::unix::fs::symlink(&jar, &out_symlink).unwrap();
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--out={}", out_symlink.display()),
        format!("--sign-client={}", real_mock_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert!(!fs::symlink_metadata(&out_symlink).unwrap().file_type().is_symlink());
    assert_eq!(fs::read(&jar).unwrap(), original_jar_bytes, "symlink target must remain intact");
    let mut out_symlink_archive = ZipArchive::new(File::open(&out_symlink).unwrap()).unwrap();
    let mut out_symlink_mac = Vec::new();
    out_symlink_archive
        .by_name("mac/libnative.dylib")
        .unwrap()
        .read_to_end(&mut out_symlink_mac)
        .unwrap();
    assert!(matches!(nativesig::state(Kind::Mac, &out_symlink_mac).unwrap(), State::Signed(_)));

    // 3. In-place --out equal to --library (via canonicalized-equal path) succeeds safely via temp+rename without data loss.
    let inplace_jar = temporary.path().join("inplace.jar");
    fs::copy(&jar, &inplace_jar).unwrap();
    let inplace_alias = sub.join("..").join("inplace.jar");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", inplace_jar.display()),
        format!("--out={}", inplace_alias.display()),
        format!("--sign-client={}", real_mock_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=all".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["signedFiles"], serde_json::json!(["mac/libnative.dylib", "win/native.dll"]));
    let mut inplace_archive = ZipArchive::new(File::open(&inplace_jar).unwrap()).unwrap();
    assert_eq!(inplace_archive.len(), 4);
    let mut inplace_mac = Vec::new();
    inplace_archive
        .by_name("mac/libnative.dylib")
        .unwrap()
        .read_to_end(&mut inplace_mac)
        .unwrap();
    assert!(matches!(nativesig::state(Kind::Mac, &inplace_mac).unwrap(), State::Signed(_)));

    // 4. Unsigned output from client is rejected by default with the entry name, and allowed only with --allow-unsigned.
    let bogus_client = temporary.path().join("bogus-sign-client.sh");
    write_file(
        &bogus_client,
        "#!/bin/sh\n\
         set -eu\n\
         out_dir=\"\"\n\
         file=\"\"\n\
         for arg in \"$@\"; do\n\
           case \"$arg\" in\n\
             -signed-files-dir=*) out_dir=\"${arg#-signed-files-dir=}\" ;;\n\
             -*) ;;\n\
             *) file=\"$arg\" ;;\n\
           esac\n\
         done\n\
         mkdir -p \"$out_dir\"\n\
         cp \"$file\" \"$out_dir/$(basename \"$file\")\"\n",
    );
    fs::set_permissions(&bogus_client, fs::Permissions::from_mode(0o755)).unwrap();

    let rejected_overlay = temporary.path().join("rejected-overlay.zip");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", rejected_overlay.display()),
        format!("--sign-client={}", bogus_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert!(
        report["error"].as_str().unwrap().contains("mac/libnative.dylib"),
        "error must name unsigned entry: {report}"
    );
    assert!(!rejected_overlay.exists());

    let dev_overlay = temporary.path().join("dev-overlay.zip");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", dev_overlay.display()),
        format!("--sign-client={}", bogus_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--allow-unsigned".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["signedFiles"], serde_json::json!(["mac/libnative.dylib"]));
    assert!(dev_overlay.is_file());
}

#[test]
fn keymap_plugins_writes_six_archives_and_json_report() {
    let temporary = TempDir::new();
    let keymaps_dir = temporary.path().join("keymaps");
    let out_dir = temporary.path().join("out");
    for name in [
        "Mac OS X",
        "Mac OS X 10.5+",
        "Default for GNOME",
        "Default for KDE",
        "Default for XWin",
        "Emacs",
        "Sublime Text",
        "Sublime Text (Mac OS X)",
    ] {
        write_file(keymaps_dir.join(format!("{name}.xml")), "<keymap name=\"test\"/>");
    }

    let (code, report, stderr) = run_json(&[
        "keymap-plugins".to_owned(),
        format!("--keymaps={}", keymaps_dir.display()),
        "--build-number=271.5592.1".to_owned(),
        format!("--out={}", out_dir.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("keymap-plugins".to_owned()));
    let plugins = report["plugins"].as_array().unwrap();
    assert_eq!(plugins.len(), 6);
    for plugin in plugins {
        let zip_path = Path::new(plugin["zip"].as_str().unwrap());
        assert!(zip_path.is_file(), "missing {}", zip_path.display());
        let xml = plugin["pluginXml"].as_str().unwrap();
        assert!(xml.contains("<version>271.5592.1</version>"));
        assert!(xml.contains("since-build=\"271.5592\""));
    }

    // Build number without a dot is refused in JSON mode.
    let (code, report, stderr) = run_json(&[
        "keymap-plugins".to_owned(),
        format!("--keymaps={}", keymaps_dir.display()),
        "--build-number=271".to_owned(),
        format!("--out={}", out_dir.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert!(report["error"].as_str().unwrap().contains("has no dot"));
}

#[test]
fn tar_gz_and_zip_dir_pack_directories_deterministically_and_report_json() {
    let temporary = TempDir::new();
    let dir_a = temporary.path().join("dir-a");
    let dir_b = temporary.path().join("dir-b");
    write_file(dir_a.join("bin/idea.sh"), "#!/bin/sh\necho hi\n");
    write_file(dir_a.join("lib/app.txt"), "hello world ".repeat(100));
    write_file(dir_b.join("product-info.json"), r#"{"name":"Demo"}"#);

    let tar_first = temporary.path().join("out-1.tar.gz");
    let tar_second = temporary.path().join("out-2.tar.gz");
    for tar_out in [&tar_first, &tar_second] {
        let (code, report, stderr) = run_json(&[
            "tar-gz".to_owned(),
            format!("--out={}", tar_out.display()),
            "--root=demo-271".to_owned(),
            format!("--dir={}", dir_a.display()),
            format!("--dir={}", dir_b.display()),
            "--exec-glob=bin/*.sh".to_owned(),
            "--mtime=1700000000".to_owned(),
            "--format=json".to_owned(),
        ]);
        assert_eq!(code, 0, "stderr={stderr}, report={report}");
        assert_eq!(stderr, "");
        assert_eq!(report["ok"], Value::Bool(true));
        assert_eq!(report["command"], Value::String("tar-gz".to_owned()));
        assert_eq!(report["entries"], serde_json::json!(5));
    }
    assert_eq!(fs::read(&tar_first).unwrap(), fs::read(&tar_second).unwrap());

    let zip_deflate = temporary.path().join("out-deflate.zip");
    let (code, report, stderr) = run_json(&[
        "zip-dir".to_owned(),
        format!("--out={}", zip_deflate.display()),
        "--root=demo".to_owned(),
        format!("--dir={}", dir_a.display()),
        format!("--dir={}", dir_b.display()),
        "--mtime=1700000000".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("zip-dir".to_owned()));
    assert_eq!(report["entries"], serde_json::json!(3));
    let mut deflate_zip = ZipArchive::new(File::open(&zip_deflate).unwrap()).unwrap();
    assert_eq!(
        deflate_zip.by_name("demo/lib/app.txt").unwrap().compression(),
        CompressionMethod::Deflated
    );

    let zip_store = temporary.path().join("out-store.zip");
    let (code, report, stderr) = run_json(&[
        "zip-dir".to_owned(),
        format!("--out={}", zip_store.display()),
        format!("--dir={}", dir_a.display()),
        "--store".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    let mut store_zip = ZipArchive::new(File::open(&zip_store).unwrap()).unwrap();
    assert_eq!(store_zip.by_name("lib/app.txt").unwrap().compression(), CompressionMethod::Stored);
}

#[cfg(unix)]
#[test]
fn zip_dir_follows_symlinks_and_refuses_broken_symlinks() {
    use std::os::unix::fs::symlink;

    let temporary = TempDir::new();
    let dir = temporary.path().join("dist");
    write_file(dir.join("target.txt"), "hello-from-target");
    write_file(dir.join("sub/nested.txt"), "nested-payload");
    symlink("target.txt", dir.join("link.txt")).unwrap();
    symlink("sub", dir.join("sub-link")).unwrap();

    let out = temporary.path().join("out.zip");
    let (code, report, stderr) = run_json(&[
        "zip-dir".to_owned(),
        format!("--out={}", out.display()),
        format!("--dir={}", dir.display()),
        "--mtime=1700000000".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("zip-dir".to_owned()));
    assert_eq!(report["entries"], serde_json::json!(4));

    let mut archive = ZipArchive::new(File::open(&out).unwrap()).unwrap();
    assert_eq!(archive.len(), 4);
    for index in 0..archive.len() {
        let entry = archive.by_index(index).unwrap();
        let mode = entry.unix_mode().unwrap();
        assert_eq!(mode & 0o170_000, 0o100_000, "entry {:?} must be a regular file", entry.name());
    }
    let mut link_content = String::new();
    archive.by_name("link.txt").unwrap().read_to_string(&mut link_content).unwrap();
    assert_eq!(link_content, "hello-from-target");
    let mut nested_content = String::new();
    archive
        .by_name("sub-link/nested.txt")
        .unwrap()
        .read_to_string(&mut nested_content)
        .unwrap();
    assert_eq!(nested_content, "nested-payload");

    let broken_dir = temporary.path().join("broken");
    fs::create_dir_all(&broken_dir).unwrap();
    symlink("missing.txt", broken_dir.join("dangling.txt")).unwrap();
    let broken_out = temporary.path().join("broken.zip");
    let (code, report, stderr) = run_json(&[
        "zip-dir".to_owned(),
        format!("--out={}", broken_out.display()),
        format!("--dir={}", broken_dir.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert_eq!(report["command"], Value::String("zip-dir".to_owned()));
    assert!(report["error"].as_str().unwrap().contains("cannot walk"), "report={report}");
    assert!(!broken_out.exists());
}

#[test]
fn searchable_options_spec_cli_injects_and_refuses_mixed_flags() {
    let temporary = TempDir::new();
    let jar = temporary.path().join("plugin.jar");
    write_jar(&jar, &[("META-INF/plugin.xml", b"<idea-plugin/>")]);
    let opt = temporary.path().join("p-test-searchableOptions.json");
    write_file(&opt, "{}");
    let spec = temporary.path().join("spec.json");
    write_file(
        &spec,
        serde_json::json!([{"jar": jar, "entries": [{"name": "p-test-searchableOptions.json", "file": opt}]}]).to_string(),
    );

    let (code, report, stderr) = run_json(&[
        "searchable-options".to_owned(),
        format!("--spec={}", spec.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["injectedJars"], serde_json::json!(1));

    let (code, report, stderr) = run_json(&[
        "searchable-options".to_owned(),
        format!("--spec={}", spec.display()),
        format!("--options={}", temporary.path().display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert!(report["error"].as_str().unwrap().contains("--spec cannot be combined"));
}

#[test]
fn extract_plugin_descriptor_reads_unique_plugin_xml() {
    let temporary = TempDir::new();
    let lib_jar = temporary.path().join("lib-only.jar");
    let main_jar = temporary.path().join("main.jar");
    let dup_jar = temporary.path().join("dup.jar");
    write_jar(&lib_jar, &[("com/example/Helper.class", b"class")]);
    write_jar(&main_jar, &[("META-INF/plugin.xml", b"<idea-plugin><id>demo</id></idea-plugin>")]);
    write_jar(&dup_jar, &[("META-INF/plugin.xml", b"<idea-plugin><id>dup</id></idea-plugin>")]);

    let out = temporary.path().join("plugin.xml");
    let (code, report, stderr) = run_json(&[
        "extract-plugin-descriptor".to_owned(),
        format!("--jar={}", lib_jar.display()),
        format!("--jar={}", main_jar.display()),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(fs::read_to_string(&out).unwrap(), "<idea-plugin><id>demo</id></idea-plugin>");

    let (code, report, _) = run_json(&[
        "extract-plugin-descriptor".to_owned(),
        format!("--jar={}", lib_jar.display()),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("no jar contains META-INF/plugin.xml"));

    let (code, report, _) = run_json(&[
        "extract-plugin-descriptor".to_owned(),
        format!("--jar={}", main_jar.display()),
        format!("--jar={}", dup_jar.display()),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(
        report["error"]
            .as_str()
            .unwrap()
            .contains("multiple jars contain META-INF/plugin.xml")
    );
}

#[test]
fn filter_builtin_modules_filters_aliases_and_clears_file_extensions() {
    let temporary = TempDir::new();
    let input = temporary.path().join("builtin.json");
    write_file(
        &input,
        serde_json::json!({
            "plugins": ["com.intellij", "org.jetbrains.plugins.terminal"],
            "layout": [
                {"name": "com.intellij", "kind": "plugin", "classPath": ["lib/app.jar"]},
                {"name": "com.intellij.modules.platform", "kind": "pluginAlias"},
                {"name": "com.intellij.modules.extra", "kind": "pluginAlias"},
                {"name": "intellij.gateway.core", "kind": "productModuleV2", "classPath": ["lib/gateway.jar"]}
            ],
            "fileExtensions": ["*.txt", "*.json"]
        })
        .to_string(),
    );

    let out = temporary.path().join("filtered.json");
    let (code, report, stderr) = run_json(&[
        "filter-builtin-modules".to_owned(),
        format!("--in={}", input.display()),
        format!("--out={}", out.display()),
        "--allow-plugin-alias=com.intellij.modules.platform".to_owned(),
        "--clear-file-extensions".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));

    let filtered: Value = serde_json::from_str(&fs::read_to_string(&out).unwrap()).unwrap();
    assert_eq!(
        filtered["plugins"],
        serde_json::json!(["com.intellij", "org.jetbrains.plugins.terminal"])
    );
    assert_eq!(filtered["fileExtensions"], serde_json::json!([]));
    assert_eq!(
        filtered["layout"],
        serde_json::json!([
            {"name": "com.intellij", "kind": "plugin", "classPath": ["lib/app.jar"]},
            {"name": "com.intellij.modules.platform", "kind": "pluginAlias"},
            {"name": "intellij.gateway.core", "kind": "productModuleV2", "classPath": ["lib/gateway.jar"]}
        ])
    );

    let (code, report, _) = run_json(&[
        "filter-builtin-modules".to_owned(),
        format!("--in={}", input.display()),
        format!("--out={}", out.display()),
        "--allow-plugin-alias=com.intellij.modules.missing".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("was not found"));
}

#[test]
fn plugin_repository_xml_reads_bundles_file_and_assets_dir() {
    let temporary = TempDir::new();
    let repo_dir = temporary.path().join("repo");
    fs::create_dir_all(&repo_dir).unwrap();
    let assets_dir = temporary.path().join("assets");
    write_file(assets_dir.join("icons/go.svg"), "<svg/>");
    let bundles_file = temporary.path().join("bundles.json");
    write_file(
        &bundles_file,
        r#"{"bundles":[{"id":"goland","productCode":"GO","iconSvg":"icons/go.svg","included":["org.jetbrains.plugins.go"]}]}"#,
    );
    write_file(
        temporary.path().join("bundles.properties"),
        "vendor=JetBrains\ngoland.name=GoLand\ngoland.description=Go bundle\n",
    );

    let spec = temporary.path().join("spec.json");
    write_file(
        &spec,
        serde_json::json!({
            "buildNumber": "271.100",
            "plugins": [],
            "bundlesFile": bundles_file,
            "bundleAssetsDir": assets_dir,
        })
        .to_string(),
    );

    let (code, report, stderr) = run_json(&[
        "plugin-repository-xml".to_owned(),
        format!("--spec={}", spec.display()),
        format!("--dir={}", repo_dir.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["bundleCount"], serde_json::json!(1));
    assert!(fs::read_to_string(repo_dir.join("plugins.xml")).unwrap().contains("id=\"goland\""));
    let descriptor: Value = serde_json::from_str(&fs::read_to_string(repo_dir.join("bundles/goland.json")).unwrap()).unwrap();
    assert_eq!(descriptor["name"], "GoLand");
    assert_eq!(descriptor["productCode"], "GO");
    assert!(descriptor["icon"].as_str().unwrap().starts_with("data:image/svg+xml;base64,"));

    let unpaired_spec = temporary.path().join("unpaired.json");
    write_file(
        &unpaired_spec,
        serde_json::json!({"buildNumber": "271.100", "bundlesFile": bundles_file}).to_string(),
    );
    let (code, report, _) = run_json(&[
        "plugin-repository-xml".to_owned(),
        format!("--spec={}", unpaired_spec.display()),
        format!("--dir={}", repo_dir.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(
        report["error"]
            .as_str()
            .unwrap()
            .contains("bundlesFile and bundleAssetsDir must be set together")
    );
}

#[test]
fn zip_dir_spec_preserves_symlinks_modes_compression_level_and_rejects_conflicts() {
    let temporary = TempDir::new();
    let files_dir = temporary.path().join("files");
    let launcher = files_dir.join("idea");
    let plist = files_dir.join("Info.plist");
    write_file(&launcher, "macho-launcher-".repeat(64));
    write_file(&plist, "<plist/>");

    let spec = temporary.path().join("spec.json");
    write_file(
        &spec,
        serde_json::json!([
            {"archiveName": "App.app/Contents/Info.plist", "sourceFile": plist, "unixMode": 0o644},
            {"archiveName": "App.app/Contents/MacOS/idea", "sourceFile": launcher, "unixMode": 0o755},
            {"archiveName": "App.app/Contents/MacOS/idea-link", "symlinkTarget": "idea"}
        ])
        .to_string(),
    );

    let out = temporary.path().join("mac.zip");
    let (code, report, stderr) = run_json(&[
        "zip-dir".to_owned(),
        format!("--out={}", out.display()),
        format!("--spec={}", spec.display()),
        "--compression-level=1".to_owned(),
        "--mtime=1700000000".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("zip-dir".to_owned()));
    assert_eq!(report["entries"], serde_json::json!(3));

    let entries = ziparchive::list_zip_entries(&out).unwrap();
    assert_eq!(entries.len(), 3);
    assert_eq!(entries[1].name, "App.app/Contents/MacOS/idea");
    assert_eq!(entries[1].unix_mode, 0o100_755);
    assert_eq!(entries[2].name, "App.app/Contents/MacOS/idea-link");
    assert_eq!(entries[2].unix_mode, 0o120_777);

    // Conflicting flags are refused cleanly in JSON mode.
    let (code, report, _) = run_json(&[
        "zip-dir".to_owned(),
        format!("--out={}", out.display()),
        format!("--spec={}", spec.display()),
        format!("--dir={}", files_dir.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("--spec cannot be combined"));

    let (code, report, _) = run_json(&[
        "zip-dir".to_owned(),
        format!("--out={}", out.display()),
        format!("--spec={}", spec.display()),
        "--store".to_owned(),
        "--compression-level=1".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("mutually exclusive"));

    let (code, report, _) = run_json(&[
        "zip-dir".to_owned(),
        format!("--out={}", out.display()),
        format!("--spec={}", spec.display()),
        "--compression-level=10".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("must be between 0 and 9"));
}

#[test]
fn nsis_and_check_nsis_zip_validate_cli_arguments_and_report_json() {
    let temporary = TempDir::new();
    let dir = temporary.path().join("dist");
    fs::create_dir_all(&dir).unwrap();
    let out = temporary.path().join("installer.exe");

    // Missing required flags for nsis.
    let (code, report, _) = run_json(&[
        "nsis".to_owned(),
        format!("--dir={}", dir.display()),
        format!("--nsis-dir={}", dir.display()),
        format!("--nsis-conf-dir={}", dir.display()),
        format!("--image={}", dir.display()),
        "--manufacturer=JetBrains".to_owned(),
        "--full-name=Demo".to_owned(),
        "--major-version=2027".to_owned(),
        "--minor-version=1".to_owned(),
        "--build-number=271.100".to_owned(),
        "--mtime=1700000000".to_owned(),
        "--arch=mips".to_owned(),
        "--base-file-name=demo".to_owned(),
        "--product-code=DM".to_owned(),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(report["command"], Value::String("nsis".to_owned()));
    assert!(report["error"].as_str().unwrap().contains("unsupported Windows architecture"));

    // --uninstaller-sign-client requires --uninstaller-out.
    let (code, report, _) = run_json(&[
        "nsis".to_owned(),
        format!("--dir={}", dir.display()),
        format!("--nsis-dir={}", dir.display()),
        format!("--nsis-conf-dir={}", dir.display()),
        format!("--image={}", dir.display()),
        "--manufacturer=JetBrains".to_owned(),
        "--full-name=Demo".to_owned(),
        "--major-version=2027".to_owned(),
        "--minor-version=1".to_owned(),
        "--build-number=271.100".to_owned(),
        "--mtime=1700000000".to_owned(),
        "--arch=x64".to_owned(),
        "--base-file-name=demo".to_owned(),
        "--product-code=DM".to_owned(),
        "--uninstaller-sign-client=/bin/true".to_owned(),
        "--content-type=application/x-exe".to_owned(),
        format!("--out={}", out.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(
        report["error"]
            .as_str()
            .unwrap()
            .contains("--uninstaller-sign-client requires --uninstaller-out")
    );

    // check-nsis-zip rejects non-NSIS exe cleanly in JSON mode.
    let fake_exe = temporary.path().join("bad.exe");
    let fake_zip = temporary.path().join("bad.zip");
    write_file(&fake_exe, "not-an-nsis-exe");
    write_file(&fake_zip, "not-a-zip");
    let stamp = temporary.path().join("check.stamp");
    let (code, report, _) = run_json(&[
        "check-nsis-zip".to_owned(),
        format!("--exe={}", fake_exe.display()),
        format!("--zip={}", fake_zip.display()),
        format!("--out={}", stamp.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(report["command"], Value::String("check-nsis-zip".to_owned()));
    assert!(!stamp.exists());
}

#[cfg(unix)]
#[test]
fn nsis_command_copies_log_dir_and_passes_community_dir_in_multi_dir_mode() {
    use std::os::unix::fs::PermissionsExt as _;

    let temporary = TempDir::new();
    let dir_a = temporary.path().join("dir-a");
    let dir_b = temporary.path().join("dir-b");
    write_file(dir_a.join("bin/demo64.exe"), "old-launcher");
    write_file(dir_b.join("bin/demo64.exe"), "new-launcher");
    write_file(dir_b.join("product-info.json"), r#"{"dataDirectoryName":"Demo2027.1"}"#);

    let nsis_conf_dir = temporary.path().join("nsis-conf");
    write_file(
        nsis_conf_dir.join("idea.nsi"),
        "!define MUI_ICON \"${IMAGES_LOCATION}\\${PRODUCT_ICON_FILE}\"\n",
    );
    let images_dir = temporary.path().join("images");
    for img in ["install.ico", "uninstall.ico", "logo.bmp", "headerlogo.bmp"] {
        write_file(images_dir.join(img), img);
    }

    let nsis_dir = temporary.path().join("nsis");
    let os = match std::env::consts::OS {
        "macos" => "mac",
        "linux" => "linux",
        other => panic!("unexpected OS {other}"),
    };
    let arch = match std::env::consts::ARCH {
        "x86_64" => "amd64",
        "aarch64" => "aarch64",
        other => panic!("unexpected ARCH {other}"),
    };

    // Build a minimal uncompressed NSIS 3 exe containing the two staged placeholder chunks
    // (grouped by directory: 0 = product-info.json, 1 = bin/demo64.exe) so parallel repacking succeeds.
    let synthetic_exe = temporary.path().join("synthetic.exe");
    {
        let encode_short = |value: u16| -> u16 { 0x8000 | ((value & 0x3f80) << 1) | (value & 0x007f) };
        let mut strings: Vec<u8> = vec![0, 0];
        let mut push_utf16 = |units: &[u16]| -> i32 {
            let idx = i32::try_from(strings.len() / 2).unwrap();
            for &unit in units {
                strings.extend_from_slice(&unit.to_le_bytes());
            }
            strings.extend_from_slice(&0u16.to_le_bytes());
            idx
        };
        let mut entries: Vec<[u8; 28]> = Vec::new();
        let mut datablock: Vec<u8> = Vec::new();
        let encode_entry = |which: i32, parms: [i32; 6]| -> [u8; 28] {
            let mut buf = [0u8; 28];
            buf[0..4].copy_from_slice(&which.to_le_bytes());
            for (i, parm) in parms.iter().enumerate() {
                buf[4 + i * 4..8 + i * 4].copy_from_slice(&parm.to_le_bytes());
            }
            buf
        };
        for (index, (dir_suffix, file_name)) in [("", "product-info.json"), ("\\bin", "demo64.exe")].into_iter().enumerate() {
            let mut outdir_units = vec![3u16, encode_short(21)];
            outdir_units.extend(dir_suffix.encode_utf16());
            let outdir_idx = push_utf16(&outdir_units);
            entries.push(encode_entry(11, [outdir_idx, 1, 0, 0, 0, 0]));

            let offset = i32::try_from(datablock.len()).unwrap();
            let mut placeholder = [0u8; 24];
            placeholder[..16].copy_from_slice(b"JB_NSIS_PLACEHLD");
            placeholder[16..24].copy_from_slice(&(index as u64).to_le_bytes());
            datablock.extend_from_slice(&u32::try_from(placeholder.len()).unwrap().to_le_bytes());
            datablock.extend_from_slice(&placeholder);

            let name_units: Vec<u16> = file_name.encode_utf16().collect();
            let name_idx = push_utf16(&name_units);
            entries.push(encode_entry(20, [0, name_idx, offset, 0, 0, 0]));
        }
        let ent_off = 68usize;
        let str_off = ent_off + entries.len() * 28;
        let header_len = str_off + strings.len();
        let mut common_header = vec![0u8; header_len];
        common_header[4 + 2 * 8..8 + 2 * 8].copy_from_slice(&u32::try_from(ent_off).unwrap().to_le_bytes());
        common_header[8 + 2 * 8..12 + 2 * 8].copy_from_slice(&u32::try_from(entries.len()).unwrap().to_le_bytes());
        common_header[4 + 3 * 8..8 + 3 * 8].copy_from_slice(&u32::try_from(str_off).unwrap().to_le_bytes());
        for (i, entry) in entries.iter().enumerate() {
            common_header[ent_off + i * 28..ent_off + (i + 1) * 28].copy_from_slice(entry);
        }
        common_header[str_off..].copy_from_slice(&strings);

        let mut exe = vec![0u8; 1024];
        exe[0..2].copy_from_slice(b"MZ");
        let archive_len = 28 + 4 + common_header.len() + datablock.len() + 4;
        exe.extend_from_slice(&0u32.to_le_bytes());
        exe.extend_from_slice(b"\xef\xbe\xad\xdeNullsoftInst");
        exe.extend_from_slice(&u32::try_from(header_len).unwrap().to_le_bytes());
        exe.extend_from_slice(&u32::try_from(archive_len).unwrap().to_le_bytes());
        exe.extend_from_slice(&u32::try_from(common_header.len()).unwrap().to_le_bytes());
        exe.extend_from_slice(&common_header);
        exe.extend_from_slice(&datablock);
        exe.extend_from_slice(&0u32.to_le_bytes());
        fs::write(&synthetic_exe, exe).unwrap();
    }

    let fake_makensis = nsis_dir.join("Bin").join(format!("makensis-{os}-{arch}"));
    write_file(
        &fake_makensis,
        format!(
            r#"#!/bin/sh
set -eu
out_dir=""
out_file=""
community_dir=""
for arg in "$@"; do
  case "$arg" in
    -DOUT_DIR=*) out_dir="${{arg#-DOUT_DIR=}}" ;;
    -DOUT_FILE=*) out_file="${{arg#-DOUT_FILE=}}" ;;
    -DCOMMUNITY_DIR=*) community_dir="${{arg#-DCOMMUNITY_DIR=}}" ;;
  esac
done
[ -n "$community_dir" ]
cp -f '{}' "$out_dir/$out_file.exe"
"#,
            synthetic_exe.display()
        ),
    );
    fs::set_permissions(&fake_makensis, fs::Permissions::from_mode(0o755)).unwrap();

    let community_dir = temporary.path().join("community");
    fs::create_dir_all(&community_dir).unwrap();
    let log_dir = temporary.path().join("log/nsi");
    let out_exe = temporary.path().join("out/demo.exe");

    let (code, report, stderr) = run_json(&[
        "nsis".to_owned(),
        format!("--dir={}", dir_a.display()),
        format!("--dir={}", dir_b.display()),
        format!("--nsis-dir={}", nsis_dir.display()),
        format!("--nsis-conf-dir={}", nsis_conf_dir.display()),
        format!("--community-dir={}", community_dir.display()),
        format!("--image={}", images_dir.display()),
        "--manufacturer=JetBrains".to_owned(),
        "--full-name=Demo IDE".to_owned(),
        "--major-version=2027".to_owned(),
        "--minor-version=1".to_owned(),
        "--build-number=271.100".to_owned(),
        "--mtime=1700000000".to_owned(),
        "--arch=x64".to_owned(),
        "--base-file-name=demo".to_owned(),
        "--product-code=DM".to_owned(),
        format!("--log-dir={}", log_dir.display()),
        format!("--out={}", out_exe.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("nsis".to_owned()));
    let expected_zip = temporary.path().join("expected.zip");
    write_jar(
        &expected_zip,
        &[
            ("bin/demo64.exe", b"new-launcher"),
            ("product-info.json", br#"{"dataDirectoryName":"Demo2027.1"}"#),
        ],
    );
    nsis::check_nsis_zip(&out_exe, &expected_zip).unwrap();
    assert!(log_dir.join("config.nsi").is_file());
    assert!(log_dir.join("idea_win.nsh").is_file());
    assert!(log_dir.join("un_idea_win.nsh").is_file());
    let un_idea_win = fs::read_to_string(log_dir.join("un_idea_win.nsh")).unwrap();
    assert!(un_idea_win.contains(r#"Delete "$INSTDIR\bin\demo64.exe""#));
}
