// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::{BTreeMap, HashMap};

use serde_json::Value;
use testkit::{read_text, testdata, testdata_dir};

use super::{HomeFacts, HomeFile, holds_placeholder, render_home_files};
use crate::model::{LaunchModel, TemplateFile, TemplateValue, parse_launch_model};
use crate::render::{OS_WINDOWS, Product, opened_packages, parse_platform};
use crate::tests::{IDEA, PINNED_BUILD_DATE_SECONDS, strings, test_core_class_path, test_model};

/// The script templates of the repository, `community/platform/build-scripts/resources`, keyed as the rule passes them.
fn script_templates() -> HashMap<String, String> {
    let directory = testdata_dir().join("../../../../../platform/build-scripts/resources");
    [
        "linux/Install-Linux-tar.txt",
        "linux/scripts/executable-template.sh",
        "linux/scripts/format.sh",
        "linux/scripts/inspect.sh",
        "linux/scripts/ltedit.sh",
        "mac/scripts/format.sh",
        "mac/scripts/inspect.sh",
        "mac/scripts/ltedit.sh",
        "win/scripts/executable-template.bat",
        "win/scripts/format.bat",
        "win/scripts/inspect.bat",
        "win/scripts/ltedit.bat",
    ]
    .into_iter()
    .map(|key| (key.to_owned(), read_text(directory.join(key))))
    .collect()
}

/// Renders the home files of the IDEA fixture on `platform` with `model` and `templates`.
fn render_home(model: &LaunchModel, platform: &str, templates: &HashMap<String, String>) -> anyhow::Result<BTreeMap<String, HomeFile>> {
    render_home_with_frontend(model, platform, templates, None)
}

/// Renders the home files as [`render_home`] does, for a product whose embedded frontend has the base file name `frontend`.
fn render_home_with_frontend(
    model: &LaunchModel,
    platform: &str,
    templates: &HashMap<String, String>,
    frontend: Option<&str>,
) -> anyhow::Result<BTreeMap<String, HomeFile>> {
    let application_info = IDEA.read_application_info();
    let build_number = IDEA.build_number();
    let build_date = appinfo::format_build_date_time(PINNED_BUILD_DATE_SECONDS);
    let core_class_path = test_core_class_path();
    let product = Product {
        model,
        application_info: &application_info,
        build_number: &build_number,
        build_date: &build_date,
        core_class_path: Some(core_class_path.as_slice()),
        git_revision: None,
        plugin_repository_artifacts_url: None,
        builtin_modules: None,
    };
    let target = parse_platform(platform)?;
    let opened = opened_packages("--add-opens=java.base/java.lang=ALL-UNNAMED\n", target.os)?;
    let facts = HomeFacts {
        product: &product,
        target,
        vm_options: "-Xms128m\n-Xmx2048m\n",
        frontend_vm_options: Some("-Xms128m\n-Xmx1500m\n"),
        frontend_base_file_name: frontend,
        opened_packages: &opened,
    };
    render_home_files(&facts, templates)
}

/// The IDEA fixture with an embedded frontend: the frontend JVM arguments and the `thinClient` command, as the launch
/// model of a product with an embedded frontend states them.
fn frontend_model() -> Value {
    let mut model: Value = serde_json::from_str(&read_text(testdata(IDEA.model))).unwrap();
    model["frontendJvmArguments"] = serde_json::json!({
        "jnaNativeDir": "plugins/jna/lib/jna",
        "runtimeModuleRepository": true,
        "rootModule": "intellij.platform.frontend.split",
        "productMode": "frontend",
        "platformPrefix": "JetBrainsClient",
        "additional": ["-Dide.no.platform.update=true"],
        "splash": true,
    });
    model["customCommands"] = serde_json::json!([{
        "commands": ["thinClient", "thinClient-headless"],
        "vmOptionsFilePath": {"Linux": "bin/jetbrains_client64.vmoptions"},
        "bootClassPathJarNames": ["platform-loader.jar"],
        "jvmArguments": "frontend",
        "mainClass": "com.intellij.platform.runtime.loader.IntellijLoader",
        "envVarBaseName": "JETBRAINS_CLIENT",
    }]);
    model
}

#[test]
fn a_placeholder_is_a_marker_text_and_a_marker() {
    for (line, expected) in [
        ("@@a@@", true),
        ("x @@product_full@@ y", true),
        ("@@@@", false),
        ("@@", false),
        ("@@a\r@@", false),
        ("__a__", false),
        ("@@ab", false),
    ] {
        assert_eq!(holds_placeholder(line, "@@"), expected, "{line:?}");
    }
}

#[test]
fn the_scripts_of_linux_follow_the_templates() {
    let files = render_home(&test_model(IDEA.model), "linux_x64", &script_templates()).unwrap();
    assert_eq!(
        files.keys().map(String::as_str).collect::<Vec<_>>(),
        [
            "Install-Linux-tar.txt",
            "bin/format.sh",
            "bin/idea.sh",
            "bin/inspect.sh",
            "bin/ltedit.sh"
        ]
    );
    let format = &files["bin/format.sh"];
    assert!(format.executable);
    assert!(format.text.contains("# IntelliJ IDEA formatting script.\n"), "{}", format.text);
    assert!(
        format.text.contains("exec \"$IDE_BIN_HOME/idea.sh\" format \"$@\""),
        "{}",
        format.text
    );
    let launcher = &files["bin/idea.sh"].text;
    assert!(
        launcher.contains("CLASS_PATH=\"$IDE_HOME/lib/platform-loader.jar\"\nCLASS_PATH=\"$CLASS_PATH:$IDE_HOME/lib/util-8.jar\""),
        "{launcher}"
    );
    assert!(launcher.contains("\"$IDEA_JDK\""), "{launcher}");
    assert!(launcher.contains("${IDE_BIN_HOME}/idea64.vmoptions"), "{launcher}");
    assert!(
        launcher.contains("\"-Xbootclasspath/a:$IDE_HOME/lib/nio-fs.jar\" -Djava.system.class.loader="),
        "{launcher}"
    );
    assert!(launcher.contains("-Didea.paths.selector=IntelliJIdea2026.3"), "{launcher}");
    let readme = &files["Install-Linux-tar.txt"];
    assert!(!readme.executable);
    assert!(readme.text.contains("~/.config/JetBrains/IntelliJIdea2026.3."), "{}", readme.text);
    assert!(!launcher.contains('\r') && !readme.text.contains('\r'));
}

#[test]
fn the_embedded_frontend_gets_its_own_linux_script() {
    let model = parse_launch_model(frontend_model().to_string().as_bytes()).unwrap();
    let frontend = Some("jetbrains_client");
    let files = render_home_with_frontend(&model, "linux_x64", &script_templates(), frontend).unwrap();
    assert_eq!(
        files.keys().map(String::as_str).collect::<Vec<_>>(),
        [
            "Install-Linux-tar.txt",
            "bin/format.sh",
            "bin/idea.sh",
            "bin/inspect.sh",
            "bin/jetbrains_client.sh",
            "bin/ltedit.sh"
        ]
    );
    let script = &files["bin/jetbrains_client.sh"];
    assert!(script.executable);
    let text = &script.text;
    for part in [
        "# IntelliJ IDEA startup script.\n",
        "if [ -n \"$JETBRAINS_CLIENT_JDK\" ] && [ -x \"$JETBRAINS_CLIENT_JDK/bin/java\" ]; then\n",
        "\"${CONFIG_HOME}/JetBrains/IntelliJIdea2026.3/jetbrains_client.jdk\"",
        "VM_OPTIONS_FILE=\"${IDE_BIN_HOME}/jetbrains_client64.vmoptions\"",
        "\nCLASS_PATH=\"$IDE_HOME/lib/platform-loader.jar\"\n\n",
        "\"-XX:ErrorFile=$HOME/java_error_in_jetbrains_client_%p.log\"",
        "\"-XX:HeapDumpPath=$HOME/java_error_in_jetbrains_client_%p.hprof\"",
        "-Didea.paths.selector=IntelliJIdea2026.3",
        "-Dintellij.platform.root.module=intellij.platform.frontend.split -Dintellij.platform.product.mode=frontend \
         -Didea.platform.prefix=JetBrainsClient -Dide.no.platform.update=true -Dsplash=true",
        "\n  com.intellij.platform.runtime.loader.IntellijLoader \\\n  \"$@\"\n",
    ] {
        assert!(text.contains(part), "{part}\n{text}");
    }
    assert!(!text.contains("IDEA_") && !text.contains("idea64"), "{text}");

    for platform in ["darwin_aarch64", "windows_x64"] {
        let files = render_home_with_frontend(&model, platform, &script_templates(), frontend).unwrap();
        assert!(!files.keys().any(|key| key.contains("jetbrains_client")), "{platform}");
    }
    // Without the base file name of a frontend, the home has no frontend script.
    let files = render_home(&model, "linux_x64", &script_templates()).unwrap();
    assert!(!files.contains_key("bin/jetbrains_client.sh"));
}

#[test]
fn the_linux_script_of_the_frontend_needs_the_thin_client_command() {
    let mut model = frontend_model();
    model["customCommands"][0]["commands"] = serde_json::json!(["unifiedIde"]);
    let error = render_home_with_frontend(
        &parse_launch_model(model.to_string().as_bytes()).unwrap(),
        "linux_x64",
        &script_templates(),
        Some("jetbrains_client"),
    )
    .unwrap_err();
    assert_eq!(
        error.to_string(),
        "the Linux script of the frontend needs a thinClient command, and the model states none"
    );
}

#[test]
fn the_scripts_of_macos_start_the_launcher_of_the_app() {
    let files = render_home(&test_model(IDEA.model), "darwin_aarch64", &script_templates()).unwrap();
    assert_eq!(
        files.keys().map(String::as_str).collect::<Vec<_>>(),
        ["bin/format.sh", "bin/inspect.sh", "bin/ltedit.sh"]
    );
    let inspect = &files["bin/inspect.sh"].text;
    assert!(inspect.contains("exec \"$IDE_BIN_HOME/../MacOS/idea\" inspect \"$@\""), "{inspect}");
}

#[test]
fn the_scripts_of_windows_end_their_lines_with_crlf() {
    let files = render_home(&test_model(IDEA.model), "windows_x64", &script_templates()).unwrap();
    assert_eq!(
        files.keys().map(String::as_str).collect::<Vec<_>>(),
        ["bin/format.bat", "bin/idea.bat", "bin/inspect.bat", "bin/ltedit.bat"]
    );
    for file in files.values() {
        assert!(!file.executable);
        assert!(!file.text.replace("\r\n", "").contains('\n'), "{}", file.text);
    }
    let launcher = &files["bin/idea.bat"].text;
    assert!(
        launcher.contains("\r\nECHO|SET /P=\"\"%IDE_HOME:\\=/%/lib/platform-loader.jar\";\" >> \"%ARG_FILE%\"\r\n"),
        "{launcher}"
    );
    assert!(launcher.contains("idea64.exe.vmoptions"), "{launcher}");
    let mut model = test_model(IDEA.model);
    model.windows_batch_launchers = false;
    assert!(render_home(&model, "windows_x64", &script_templates()).unwrap().is_empty());
}

#[test]
fn another_inspect_command_renames_the_script() {
    let mut model = test_model(IDEA.model);
    model.inspect_command_name = "rinspect".to_owned();
    for (platform, path, line) in [
        ("linux_x64", "bin/rinspect.sh", "exec \"$IDE_BIN_HOME/idea.sh\" rinspect \"$@\""),
        (
            "darwin_x64",
            "bin/rinspect.sh",
            "exec \"$IDE_BIN_HOME/../MacOS/idea\" rinspect \"$@\"",
        ),
        ("windows_x64", "bin/rinspect.bat", "CALL \"%IDE_BIN_DIR%\\idea.bat\" rinspect %*"),
    ] {
        let files = render_home(&model, platform, &script_templates()).unwrap();
        assert!(files[path].text.contains(line), "{platform}: {}", files[path].text);
        assert!(!files.keys().any(|key| key.contains("/inspect.")), "{platform}");
    }
}

#[test]
fn a_template_file_states_the_facts_of_the_product() {
    let mut model = test_model(IDEA.model);
    model.template_files = vec![TemplateFile {
        os: strings(&[OS_WINDOWS]),
        template: "build/readme.txt".to_owned(),
        path: "readme.txt".to_owned(),
        marker: "@@".to_owned(),
        values: [
            ("name", TemplateValue::FullProductName),
            ("selector", TemplateValue::SystemSelector),
            ("xmx", TemplateValue::DefaultXmx),
            ("script", TemplateValue::LauncherScriptName),
        ]
        .into_iter()
        .map(|(name, value)| (name.to_owned(), value))
        .collect(),
        line_separator: "\r\n".to_owned(),
        executable: false,
    }];
    let mut templates = script_templates();
    templates.insert(
        "build/readme.txt".to_owned(),
        "@@name@@ in @@selector@@\n@@xmx@@ @@script@@\n".to_owned(),
    );
    let files = render_home(&model, "windows_x64", &templates).unwrap();
    assert_eq!(
        files["readme.txt"].text,
        "IntelliJ IDEA in IntelliJIdea2026.3\r\n-Xmx2048m idea.sh\r\n"
    );
    assert!(!render_home(&model, "linux_x64", &templates).unwrap().contains_key("readme.txt"));

    templates.insert("build/readme.txt".to_owned(), "@@name@@ @@selector@@ @@xmx@@\n".to_owned());
    let error = render_home(&model, "windows_x64", &templates).unwrap_err();
    assert_eq!(error.to_string(), "the template build/readme.txt has no placeholder @@script@@");
    templates.insert(
        "build/readme.txt".to_owned(),
        "@@name@@ @@selector@@ @@xmx@@ @@script@@ @@other@@\n".to_owned(),
    );
    let error = render_home(&model, "windows_x64", &templates).unwrap_err();
    assert!(
        error
            .to_string()
            .starts_with("the template build/readme.txt keeps a placeholder in line 1"),
        "{error}"
    );
}
