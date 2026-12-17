// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;
use std::path::{Path, PathBuf};

use testkit::{TempDir, read_text, require_error, write_file};

use crate::bazel::join_slash;
use crate::update::stage::PRODUCT_INFO_IN_BASE;
use crate::update::{
    DEV_MARKER, IndexRow, InstallOptions, ProductCatalog, ProductInfo, Progress, UpdateCommand, UpdateResult, apply_command,
    check_product_info, check_repository_uri, check_writable, file_uri, main_vm_options_files, read_plugin_index, resolve_product,
    result_json, select_plugins, staging_base, with_repository_property,
};

const INDEX: &str = "intellij.amper.plugin\tamper\t//test:idea_plugin_intellij.amper.plugin
intellij.nativeDebug.plugin\tnativeDebug-plugin\t//test:idea_plugin_intellij.nativeDebug.plugin
";

fn names(values: &[&str]) -> Vec<String> {
    values.iter().map(|value| (*value).to_owned()).collect()
}

#[test]
fn a_plugin_directory_maps_through_the_index_and_an_unknown_one_is_skipped() {
    let rows = read_plugin_index(INDEX).unwrap();
    assert_eq!(
        rows[1],
        IndexRow {
            module: "intellij.nativeDebug.plugin".to_owned(),
            directory: "nativeDebug-plugin".to_owned(),
            label: "//test:idea_plugin_intellij.nativeDebug.plugin".to_owned(),
        }
    );
    let (selected, skipped) = select_plugins(&rows, &names(&["nativeDebug-plugin", "unknown", "amper", "unknown"]), false);
    let labels: Vec<&str> = selected.iter().map(|row| row.directory.as_str()).collect();
    assert_eq!(labels, ["amper", "nativeDebug-plugin"]);
    assert_eq!(skipped, ["unknown"]);

    let (selected, skipped) = select_plugins(&rows, &names(&["unknown"]), true);
    assert_eq!(selected.len(), 2);
    assert_eq!(skipped, ["unknown"]);

    let (selected, skipped) = select_plugins(&rows, &[], false);
    assert!(selected.is_empty() && skipped.is_empty());
}

#[test]
fn an_index_line_without_three_fields_is_refused() {
    require_error(read_plugin_index("a\tb\n"), "line 1 of the plugin index has 2 fields, not 3");
}

fn product_info(text: &str) -> ProductInfo {
    serde_json::from_str(text).unwrap()
}

const MAC_PRODUCT_INFO: &str = r#"{"name":"IntelliJ IDEA","buildNumber":"271.SNAPSHOT","launch":[
  {"os":"macOS","vmOptionsFilePath":"../bin/idea.vmoptions","additionalJvmArguments":["-Dsplash=true"],
   "customCommands":[{"commands":["thinClient"],"vmOptionsFilePath":"../bin/jetbrains_client.vmoptions","additionalJvmArguments":[]}]},
  {"os":"macOS","vmOptionsFilePath":"../bin/idea.vmoptions"}]}"#;

#[test]
fn the_main_vmoptions_file_is_relative_to_product_info_and_leaves_out_the_frontend() {
    let info = product_info(MAC_PRODUCT_INFO);
    check_product_info(&info).unwrap();
    assert_eq!(
        main_vm_options_files(&info, "Resources/product-info.json").unwrap(),
        ["bin/idea.vmoptions"]
    );

    let linux = product_info(r#"{"buildNumber":"271.SNAPSHOT","launch":[{"vmOptionsFilePath":"bin/idea64.vmoptions"}]}"#);
    assert_eq!(
        main_vm_options_files(&linux, "product-info.json").unwrap(),
        ["bin/idea64.vmoptions"]
    );

    let outside = product_info(r#"{"buildNumber":"271.SNAPSHOT","launch":[{"vmOptionsFilePath":"../bin/idea64.vmoptions"}]}"#);
    require_error(main_vm_options_files(&outside, "product-info.json"), "is not inside the home");
    let above = product_info(r#"{"buildNumber":"271.SNAPSHOT","launch":[{"vmOptionsFilePath":"../../bin/idea.vmoptions"}]}"#);
    require_error(
        main_vm_options_files(&above, "Resources/product-info.json"),
        "is not inside the home",
    );
    let rooted = product_info(r#"{"buildNumber":"271.SNAPSHOT","launch":[{"vmOptionsFilePath":"/bin/idea64.vmoptions"}]}"#);
    require_error(main_vm_options_files(&rooted, "product-info.json"), "is not inside the home");
    let none = product_info(r#"{"buildNumber":"271.SNAPSHOT","launch":[{}]}"#);
    require_error(main_vm_options_files(&none, "product-info.json"), "names no vmOptionsFilePath");
}

#[test]
fn the_updater_refuses_a_release_build_number_and_a_dev_marker() {
    let release = product_info(r#"{"buildNumber":"271.1234","launch":[]}"#);
    require_error(
        check_product_info(&release),
        "the build number 271.1234 of product-info.json does not end with .SNAPSHOT",
    );

    let marker = product_info(&format!(
        r#"{{"buildNumber":"271.SNAPSHOT","launch":[{{"additionalJvmArguments":["{DEV_MARKER}"]}}]}}"#
    ));
    require_error(check_product_info(&marker), "product-info.json states the dev marker");
    let frontend = product_info(&format!(
        r#"{{"buildNumber":"271.SNAPSHOT","launch":[{{"customCommands":[{{"additionalJvmArguments":["{DEV_MARKER}"]}}]}}]}}"#
    ));
    require_error(check_product_info(&frontend), "product-info.json states the dev marker");
}

#[test]
fn the_repository_property_is_the_last_vmoptions_line() {
    let uri = "file:/tmp/plugins/plugins.xml";
    assert_eq!(
        with_repository_property("-Xmx1g\n-ea\n", uri),
        "-Xmx1g\n-ea\n-Dintellij.plugins.custom.built.in.repository.url=file:/tmp/plugins/plugins.xml\n"
    );
    assert_eq!(
        with_repository_property("-Xmx1g", uri),
        "-Xmx1g\n-Dintellij.plugins.custom.built.in.repository.url=file:/tmp/plugins/plugins.xml\n"
    );
    assert_eq!(
        with_repository_property(
            "-Xmx1g\r\n-Dintellij.plugins.custom.built.in.repository.url=file:/old\r\n-ea\r\n",
            uri
        ),
        "-Xmx1g\r\n-ea\r\n-Dintellij.plugins.custom.built.in.repository.url=file:/tmp/plugins/plugins.xml\r\n"
    );
}

#[test]
fn the_file_uri_is_the_one_of_java_file_to_uri() {
    assert_eq!(
        file_uri("/Users/me/my repo/out/plugins/plugins.xml", false),
        "file:/Users/me/my%20repo/out/plugins/plugins.xml"
    );
    assert_eq!(
        file_uri(r"C:\Users\me\repo #1\plugins.xml", true),
        "file:/C:/Users/me/repo%20%231/plugins.xml"
    );
    assert_eq!(file_uri(r"\\server\share\plugins.xml", true), "file:////server/share/plugins.xml");
}

fn test_catalog() -> ProductCatalog {
    ProductCatalog::parse(
        br#"{
            "version": 1,
            "products": [
                {
                    "key": "idea",
                    "name": "IntelliJ IDEA",
                    "productCodes": ["IU", "IC"],
                    "distTarget": "//test:idea_dist",
                    "launchTarget": "//test:idea_dist_launch",
                    "pluginIndexTarget": "//test:idea_plugin_index",
                    "defaultRepository": "out/update-from-sources/plugins"
                },
                {
                    "key": "alt",
                    "name": "Alt IDE",
                    "productCodes": ["AL"],
                    "distTarget": "//test:alt_dist",
                    "launchTarget": "//test:alt_dist_launch",
                    "pluginIndexTarget": "//test:alt_plugin_index",
                    "defaultRepository": "out/update-from-sources/alt-plugins"
                }
            ]
        }"#,
    )
    .unwrap()
}

fn parse(values: &[&str]) -> anyhow::Result<UpdateCommand> {
    let mut options = cli::parse(values.iter().map(OsString::from)).unwrap();
    let command = UpdateCommand::parse(&mut options, &test_catalog())?;
    options.finish()?;
    Ok(command)
}

fn absolute(name: &str) -> String {
    TempDir::new().join(name)
}

#[test]
fn the_command_line_has_two_forms() {
    let home = absolute("home");
    let result = absolute("r.json");
    let command = parse(&[
        &format!("--home={home}"),
        "--product=alt",
        "--plugin=amper",
        "--plugin=x",
        "--stage-only",
        &format!("--result={result}"),
    ])
    .unwrap();
    assert_eq!(
        command,
        UpdateCommand::Install(InstallOptions {
            home: PathBuf::from(&home),
            product: Some("alt".to_owned()),
            plugins: names(&["amper", "x"]),
            result: Some(PathBuf::from(&result)),
            ..InstallOptions::default()
        })
    );
    assert_eq!(
        parse(&["--apply-staged", &format!("--home={home}")]).unwrap(),
        UpdateCommand::ApplyStaged {
            home: PathBuf::from(&home),
            log: None
        }
    );
}

#[test]
fn the_command_line_refuses_a_relative_path_and_a_mixed_form() {
    let home = format!("--home={}", absolute("home"));
    let result = format!("--result={}", absolute("r.json"));
    let parent = format!("--home={}", absolute("home/bin/.."));
    for (case, values, message) in [
        ("no home", vec!["--all-plugins"], "--home is required"),
        ("a relative home", vec!["--home=home"], "--home=home is not an absolute path"),
        (
            "a home that ends with ..",
            vec![parent.as_str()],
            "must not hold . or .. and must end with a name",
        ),
        (
            "a relative log",
            vec![home.as_str(), "--log=x.log"],
            "--log=x.log is not an absolute path",
        ),
        (
            "stage only alone",
            vec![home.as_str(), "--stage-only"],
            "--stage-only and --result go together",
        ),
        (
            "a result alone",
            vec![home.as_str(), result.as_str()],
            "--stage-only and --result go together",
        ),
        (
            "a plugin path with a backslash",
            vec![home.as_str(), r"--plugin=a\b"],
            r"--plugin=a\b is not a plugin directory name",
        ),
        (
            "an unknown product",
            vec![home.as_str(), "--product=unknown"],
            "--product=unknown is not idea or alt",
        ),
        (
            "apply with a product",
            vec![home.as_str(), "--apply-staged", "--product=idea"],
            "--apply-staged takes only --home and --log",
        ),
        (
            "apply with a plugin",
            vec![home.as_str(), "--apply-staged", "--plugin=amper"],
            "--apply-staged takes only --home and --log",
        ),
        (
            "a plugin path",
            vec![home.as_str(), "--plugin=a/b"],
            "--plugin=a/b is not a plugin directory name",
        ),
        (
            "an unknown option",
            vec![home.as_str(), "--plugins=amper"],
            "unknown option: --plugins",
        ),
    ] {
        testkit::require_case_error(case, parse(&values), message);
    }
}

#[test]
fn the_staging_base_is_the_app_on_macos() {
    let home = Path::new("/Applications/IDEA.app/Contents");
    if cfg!(target_os = "macos") {
        assert_eq!(staging_base(home).unwrap(), Path::new("/Applications/IDEA.app"));
        require_error(
            staging_base(Path::new("/Applications/IDEA.app")),
            "is the Contents directory of an app",
        );
    } else {
        assert_eq!(staging_base(home).unwrap(), home);
    }
}

#[test]
fn the_parent_of_the_home_must_exist_and_be_writable() {
    let temporary = TempDir::new();
    let home = temporary.path().join("home");
    check_writable(temporary.path(), &home).unwrap();
    require_error(check_writable(&temporary.path().join("absent"), &home), "does not exist");
    #[cfg(unix)]
    {
        let locked = temporary.path().join("locked");
        std::fs::create_dir(&locked).unwrap();
        testkit::set_mode(&locked, 0o555);
        // A root user writes into every directory, so the refusal holds only for another user.
        if std::fs::write(locked.join("probe"), "").is_err() {
            require_error(check_writable(&locked, &home), "and that directory is not writable");
        }
        testkit::set_mode(&locked, 0o755);
    }
}

#[test]
fn the_apply_command_runs_the_staged_binary() {
    assert_eq!(
        apply_command(
            Path::new("/a/IDEA.app.dist"),
            Path::new("/a/IDEA.app/Contents"),
            Some(Path::new("/a/log.txt"))
        ),
        [
            "/a/IDEA.app.dist",
            "update-ide",
            "--apply-staged",
            "--home=/a/IDEA.app/Contents",
            "--log=/a/log.txt"
        ]
    );
}

#[test]
fn a_log_gets_the_progress_lines_and_the_error() {
    let temporary = TempDir::new();
    let log = temporary.path().join("logs/update.log");
    let progress = Progress::open(Some(&log)).unwrap();
    progress.line("staging");
    progress.error(&anyhow::anyhow!("cause").context("failure"));
    let progress = Progress::open(Some(&log)).unwrap();
    progress.line("again");
    assert_eq!(read_text(&log), "update-ide: staging\nERROR: failure: cause\nupdate-ide: again\n");
}

/// DevKit reads the result file, so its whole text is the contract.
#[test]
fn the_result_file_has_the_apply_command_the_repository_and_the_skipped_plugins() {
    let mut result = UpdateResult {
        version: 1,
        apply: vec![
            "/a/IDEA.app.dist".to_owned(),
            "update-ide".to_owned(),
            "--apply-staged".to_owned(),
            "--home=/a/IDEA.app/Contents".to_owned(),
        ],
        repository: Some("/repo/out/update-from-sources/plugins/plugins.xml".to_owned()),
        skipped_plugins: vec!["unknown".to_owned()],
        fingerprint: "v5:abc".to_owned(),
    };
    assert_eq!(
        String::from_utf8(result_json(&result).unwrap()).unwrap(),
        r#"{
  "version": 1,
  "apply": [
    "/a/IDEA.app.dist",
    "update-ide",
    "--apply-staged",
    "--home=/a/IDEA.app/Contents"
  ],
  "repository": "/repo/out/update-from-sources/plugins/plugins.xml",
  "skippedPlugins": [
    "unknown"
  ],
  "fingerprint": "v5:abc"
}
"#
    );
    result.repository = None;
    result.skipped_plugins.clear();
    let text = String::from_utf8(result_json(&result).unwrap()).unwrap();
    assert!(text.contains("\"repository\": null,\n  \"skippedPlugins\": [],"), "{text}");
}

#[test]
fn a_repository_path_with_a_comma_is_refused() {
    let temporary = TempDir::new();
    check_repository_uri(&temporary.path().join("plugins")).unwrap();
    require_error(check_repository_uri(&temporary.path().join("a,b")), "at each comma");
}

#[test]
fn each_product_names_its_targets_and_its_own_repository() {
    let catalog = test_catalog();
    let idea = catalog.by_key("idea").unwrap();
    let alt = catalog.by_key("alt").unwrap();
    assert_eq!(idea.dist_target, "//test:idea_dist");
    assert_eq!(idea.launch_target, "//test:idea_dist_launch");
    assert_eq!(idea.plugin_index_target, "//test:idea_plugin_index");
    assert_eq!(alt.dist_target, "//test:alt_dist");
    assert_eq!(alt.launch_target, "//test:alt_dist_launch");
    assert_eq!(alt.plugin_index_target, "//test:alt_plugin_index");
    assert_eq!(idea.default_repository, "out/update-from-sources/plugins");
    assert_eq!(alt.default_repository, "out/update-from-sources/alt-plugins");
    assert_eq!(catalog.of_code("IU").map(|product| product.key.as_str()), Some("idea"));
    assert_eq!(catalog.of_code("IC").map(|product| product.key.as_str()), Some("idea"));
    assert_eq!(catalog.of_code("AL").map(|product| product.key.as_str()), Some("alt"));
    assert_eq!(catalog.of_code("PC"), None);
}

#[test]
fn products_config_validates_schema_and_uniqueness() {
    for (case, json, expected) in [
        (
            "wrong version",
            r#"{"version":2,"products":[]}"#,
            "unsupported products config version 2",
        ),
        ("empty products", r#"{"version":1,"products":[]}"#, "at least one product"),
        (
            "empty field",
            r#"{"version":1,"products":[{"key":"","name":"A","productCodes":["A"],"distTarget":"//a","launchTarget":"//b","pluginIndexTarget":"//c","defaultRepository":"out/a"}]}"#,
            "empty key",
        ),
        (
            "empty product codes",
            r#"{"version":1,"products":[{"key":"a","name":"A","productCodes":[],"distTarget":"//a","launchTarget":"//b","pluginIndexTarget":"//c","defaultRepository":"out/a"}]}"#,
            "at least one non-empty productCode",
        ),
        (
            "duplicate key",
            r#"{"version":1,"products":[{"key":"a","name":"A","productCodes":["A"],"distTarget":"//a","launchTarget":"//b","pluginIndexTarget":"//c","defaultRepository":"out/a"},{"key":"a","name":"B","productCodes":["B"],"distTarget":"//d","launchTarget":"//e","pluginIndexTarget":"//f","defaultRepository":"out/b"}]}"#,
            "duplicate product key 'a'",
        ),
        (
            "duplicate product code",
            r#"{"version":1,"products":[{"key":"a","name":"A","productCodes":["A"],"distTarget":"//a","launchTarget":"//b","pluginIndexTarget":"//c","defaultRepository":"out/a"},{"key":"b","name":"B","productCodes":["A"],"distTarget":"//d","launchTarget":"//e","pluginIndexTarget":"//f","defaultRepository":"out/b"}]}"#,
            "duplicate productCode 'A'",
        ),
    ] {
        testkit::require_case_error(case, ProductCatalog::parse(json.as_bytes()), expected);
    }
}

#[test]
fn the_existing_home_decides_the_product() {
    let catalog = test_catalog();
    let temporary = TempDir::new();
    let home = |name: &str, code: &str| {
        let base = temporary.path().join(name);
        write_file(
            join_slash(&base, PRODUCT_INFO_IN_BASE),
            format!(r#"{{"name":"{name}","productCode":"{code}","buildNumber":"271.SNAPSHOT"}}"#),
        );
        base
    };
    let absent = temporary.path().join("absent");
    assert_eq!(resolve_product(&catalog, &absent, None).unwrap().key, "idea");
    assert_eq!(resolve_product(&catalog, &absent, Some("alt")).unwrap().key, "alt");
    let idea = home("Idea", "IU");
    assert_eq!(resolve_product(&catalog, &idea, None).unwrap().key, "idea");
    assert_eq!(resolve_product(&catalog, &idea, Some("idea")).unwrap().key, "idea");
    let alt = home("Alt", "AL");
    assert_eq!(resolve_product(&catalog, &alt, None).unwrap().key, "alt");
    require_error(
        resolve_product(&catalog, &idea, Some("alt")),
        "holds IntelliJ IDEA, not Alt IDE. Choose another home for Alt IDE",
    );
    require_error(
        resolve_product(&catalog, &home("PyCharm", "PC"), None),
        "holds PyCharm (product code PC), and update-ide installs only IntelliJ IDEA or Alt IDE",
    );
}
