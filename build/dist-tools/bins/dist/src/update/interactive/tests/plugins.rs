// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of the plugins of the home: the installed choice and the staged plugins.

use super::*;

/// Writes a `product-info.json` with a launch entry that names the selector into an IntelliJ IDEA home.
fn write_launch_info(home: &Path, selector: &str) {
    let info = serde_json::json!({
        "name": "IntelliJ IDEA",
        "version": "2027.1",
        "productCode": "IU",
        "buildNumber": "271.SNAPSHOT",
        "productVendor": "JetBrains",
        "envVarBaseName": "IDEA",
        "dataDirectoryName": selector,
        "launch": [{"vmOptionsFilePath": "idea.vmoptions", "additionalJvmArguments": [format!("-Didea.paths.selector={selector}")]}],
    });
    write_file(home.join(PRODUCT_INFO), info.to_string());
}

/// The bytes of a jar with one entry `META-INF/plugin.xml` of the plugin `id`.
fn plugin_jar(id: &str) -> Vec<u8> {
    use std::io::Write as _;
    let mut writer = zip::ZipWriter::new(std::io::Cursor::new(Vec::new()));
    writer
        .start_file("META-INF/plugin.xml", zip::write::SimpleFileOptions::default())
        .unwrap();
    writer
        .write_all(format!("<idea-plugin><id>{id}</id></idea-plugin>").as_bytes())
        .unwrap();
    writer.finish().unwrap().into_inner()
}

#[test]
fn the_installed_choice_shows_the_plugins_directory_of_the_existing_home() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_launch_info(&home, "IntelliJIdea2027.1");
    let user = temporary.path().join("user");
    let host = FakeHost {
        ide_env: Some(Env {
            os: Os::Linux,
            user_home: user.clone(),
            vars: BTreeMap::new(),
        }),
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &[&typed(&base, &home), "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    let plugins = user.join(".local/share/JetBrains/IntelliJIdea2027.1");
    assert!(
        run.output
            .contains(&format!("Plugins: [1] installed plugins of this home: {}, ", plugins.display())),
        "{}",
        run.output
    );
}

#[test]
fn the_staged_plugins_replace_the_installed_ones_after_the_apply_step() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    let plugins = temporary.path().join("plugins");
    write_file(plugins.join("amper/lib/main.jar"), plugin_jar("org.jetbrains.amper"));
    write_file(plugins.join("amper/version.txt"), "old");
    let mut console = ScriptedConsole::new(&[&typed(&base, &home), "", "2"]);
    let catalog = test_catalog();
    let code = dialog(
        &catalog,
        &mut console,
        &FakeHost::default(),
        temporary.path(),
        &Progress::silent(),
        &mut |options: &InstallOptions, _: &Progress| {
            assert!(options.installed_plugins);
            let staged = suffixed(&base, NEW_SUFFIX);
            write_file(
                join_slash(&staged, PRODUCT_INFO_IN_BASE),
                r#"{"name":"IntelliJ IDEA","productCode":"IU","buildNumber":"272.SNAPSHOT"}"#,
            );
            let new_root = suffixed(&plugins, NEW_SUFFIX);
            write_file(new_root.join("amper/lib/main.jar"), plugin_jar("org.jetbrains.amper"));
            write_file(new_root.join("amper/version.txt"), "new");
            assert_eq!(
                read_text(plugins.join("amper/version.txt")),
                "old",
                "the build changes no installed plugin"
            );
            Ok(Staged {
                base: base.clone(),
                repository: None,
                skipped: Vec::new(),
                fingerprint: String::new(),
                plugins: Some(StagedPlugins {
                    plugins_dir: plugins.clone(),
                    startup_script_dir: temporary.path().join("system/plugins"),
                    directories: vec!["amper".to_owned()],
                }),
            })
        },
    )
    .unwrap();
    assert_eq!(code, 0, "{}", console.output);
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
    assert_eq!(read_text(plugins.join("amper/version.txt")), "new");
    require_absent(suffixed(&plugins, NEW_SUFFIX));
}
