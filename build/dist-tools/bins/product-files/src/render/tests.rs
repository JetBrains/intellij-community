// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::HashMap;

use serde_json::Value;
use testkit::{read_text, testdata};

use super::*;
use crate::builtin_modules::parse_builtin_modules;
use crate::model::{JvmArguments, JvmArgumentsRef, LaunchModel, VmOptions, parse_launch_model};
use crate::tests::{EAP_BLOCK, EAP_LINE, Fixture, IDEA, SERVER, json_strings, mac_idea_properties, strings, test_model};

const HOST_PLATFORMS: [&str; 6] = [
    "darwin_aarch64",
    "darwin_x64",
    "linux_aarch64",
    "linux_x64",
    "windows_aarch64",
    "windows_x64",
];

/// A release product with a release date.
const RELEASE: Fixture = Fixture {
    model: "model.json",
    application_info: "release",
    replacements: &[],
    build_number: "build.txt",
};

/// The fatal error block of a release build.
const RELEASE_BLOCK: &str = "\n#-----------------------------------------------------------------------\n\
# Change to 'enabled' if you want to receive instant visual notifications\n\
# about fatal errors that happen to an IDE or plugins installed.\n\
#-----------------------------------------------------------------------\n\
idea.fatal.error.notification=disabled\n";

#[test]
fn quote_escapes_like_kotlinx() {
    for (input, expected) in [
        ("plain $APP_PACKAGE/x", r#""plain $APP_PACKAGE/x""#),
        ("a\"b", r#""a\"b""#),
        ("%IDE_HOME%\\lib", r#""%IDE_HOME%\\lib""#),
        ("tab\tnew\nline", r#""tab\tnew\nline""#),
        ("\u{8}\u{c}\r", r#""\b\f\r""#),
        ("\u{1}", r#""\u0001""#),
        ("\u{1f}\u{7f}", "\"\\u001f\u{7f}\""),
        ("ünïcode", r#""ünïcode""#),
    ] {
        assert_eq!(serde_json::to_string_pretty(input).unwrap(), expected, "{input:?}");
    }
}

#[test]
fn opened_packages_split_like_files_lines() {
    let cases: [(&str, &[&str]); 4] = [
        ("a\nb\n", &["a", "b"]),
        ("a\r\nb", &["a", "b"]),
        ("a\n\nb", &["a", "", "b"]),
        ("", &[]),
    ];
    for (input, expected) in cases {
        assert_eq!(opened_packages(input, OS_LINUX).unwrap(), expected, "{input:?}");
    }
    let error = opened_packages("a\rb\n", OS_LINUX).unwrap_err();
    assert_eq!(
        error.to_string(),
        r#"the opened packages line "a\rb" has a carriage return that is not before a line feed"#
    );
}

#[test]
fn opened_packages_drop_the_packages_of_other_systems() {
    let text = read_text(testdata("opened-packages.txt"));
    let common = "--add-opens=java.base/java.lang=ALL-UNNAMED";
    for (os, expected) in [
        (
            OS_MAC,
            [
                common,
                "--add-opens=java.desktop/sun.lwawt=ALL-UNNAMED",
                "--add-opens=java.desktop/com.apple.eawt=ALL-UNNAMED",
            ]
            .as_slice(),
        ),
        (
            OS_LINUX,
            [
                common,
                "--add-opens=java.desktop/sun.awt.X11=ALL-UNNAMED",
                "--add-opens=java.desktop/com.sun.java.swing.plaf.gtk=ALL-UNNAMED",
            ]
            .as_slice(),
        ),
        (
            OS_WINDOWS,
            [common, "--add-opens=java.desktop/sun.awt.windows=ALL-UNNAMED"].as_slice(),
        ),
    ] {
        assert_eq!(opened_packages(&text, os).unwrap(), strings(expected), "{os}");
    }
}

#[test]
fn jvm_arguments_follow_the_system_conventions() {
    // The defaults turn on the multi-routing file system and the native access, and name the path class loader.
    let jvm = JvmArguments {
        jna_native_dir: Some("plugins/jna-plugin/lib/jna".to_owned()),
        ..JvmArguments::default()
    };
    let names = LaunchNames {
        vendor_name: "JetBrains",
        data_directory_name: "IntelliJIdea2026.3",
    };
    let windows = additional_jvm_arguments(
        &jvm,
        &names,
        Platform {
            os: OS_WINDOWS,
            arch: "amd64",
        },
        &strings(&["--add-opens=x"]),
        false,
        false,
    );
    let expected = strings(&[
        r"-Xbootclasspath/a:%IDE_HOME%\lib\nio-fs.jar",
        "-Djava.system.class.loader=com.intellij.util.lang.PathClassLoader",
        "-Didea.vendor.name=JetBrains",
        "-Didea.paths.selector=IntelliJIdea2026.3",
        "-Djna.boot.library.path=%IDE_HOME%/plugins/jna-plugin/lib/jna/amd64",
        "-Djna.nosys=true",
        "-Djna.noclasspath=true",
        "-Dio.netty.allocator.type=pooled",
        "-Daether.connector.resumeDownloads=false",
        "-Dcompose.swing.render.on.graphics=true",
        "--enable-native-access=ALL-UNNAMED",
        "--add-opens=x",
    ]);
    assert_eq!(windows, expected);
    let qodana = additional_jvm_arguments(
        &jvm,
        &names,
        Platform {
            os: OS_MAC,
            arch: "aarch64",
        },
        &[],
        true,
        false,
    );
    assert!(
        !qodana[0].starts_with("-Xbootclasspath"),
        "a Qodana launch must not load the multi-routing file system, got {}",
        qodana[0]
    );
}

#[test]
fn rendered_files_of_one_model() {
    let model = test_model(IDEA.model);
    let files = IDEA
        .render(
            &model,
            "linux_aarch64",
            "--add-opens=java.base/java.lang=ALL-UNNAMED\n",
            "a=@@settings_dir@@\n",
        )
        .unwrap();
    assert_eq!(files.build_txt, "IU-263.SNAPSHOT");
    // The fixture is EAP and states no `-ea`, so the EAP line goes before the first `-D` line.
    assert_eq!(files.idea_properties, format!("a=IntelliJIdea\n\nb=1{EAP_BLOCK}"));
    assert_eq!(files.vm_options, format!("-Xmx2048m\n{EAP_LINE}\n-Dx=linux\n"));
    let info = &files.product_info;
    assert!(
        !info.ends_with('\n'),
        "product-info.json must not end with a newline, as kotlinx writes it"
    );
    serde_json::from_str::<Value>(info).unwrap_or_else(|error| panic!("product-info.json is not JSON: {error}\n{info}"));
    assert!(
        info.starts_with("{\n  \"name\": \"IntelliJ IDEA\",\n  \"version\": \"2026.3\",\n  \"versionSuffix\": \"EAP\",\n"),
        "product-info.json does not start with the fields in declaration order:\n{info}"
    );
    for fragment in [
        r#""startupWmClass": "jetbrains-idea""#,
        r#""launcherPath": "bin/idea""#,
        r#""vmOptionsFilePath": "bin/idea64.vmoptions""#,
        "\"commands\": [\n            \"stdioMcpServer\"",
    ] {
        assert!(info.contains(fragment), "product-info.json lacks {fragment}:\n{info}");
    }
    assert!(
        !info.contains("customProperties") && !info.contains("flavors"),
        "product-info.json states an empty default list:\n{info}"
    );
}

/// The goldens hold the bytes of each test model on each host platform. `DistProductLaunchModelTest` checks the tool
/// against the production writers.
#[test]
fn product_info_matches_the_recorded_bytes_on_every_platform() {
    let opened = read_text(testdata("opened-packages.txt"));
    for (fixture, golden_dir) in [(IDEA, "product-info"), (SERVER, "full-product-info")] {
        let model_name = fixture.model;
        let model = test_model(model_name);
        for platform in HOST_PLATFORMS {
            let files = fixture.render(&model, platform, &opened, "a=@@settings_dir@@\n").unwrap();
            let golden = read_text(testdata(&format!("{golden_dir}/{platform}.json")));
            // An editor can add a final newline to the golden. `rendered_files_of_one_model` pins that there is none.
            let expected = golden.strip_suffix('\n').unwrap_or(&golden);
            assert_eq!(files.product_info, expected, "{model_name} on {platform}");
        }
    }
}

/// The file without the runtime is the golden without its `javaExecutablePath` line, as the production writers write
/// it for a launch without a Java executable. `DistProductLaunchModelTest` checks it against those writers.
#[test]
fn product_info_without_runtime_drops_only_the_java_executable_path() {
    let opened = read_text(testdata("opened-packages.txt"));
    for (fixture, golden_dir) in [(IDEA, "product-info"), (SERVER, "full-product-info")] {
        let model = test_model(fixture.model);
        for platform in HOST_PLATFORMS {
            let files = fixture.render(&model, platform, &opened, "a=@@settings_dir@@\n").unwrap();
            let golden = read_text(testdata(&format!("{golden_dir}/{platform}.json")));
            let lines: Vec<&str> = golden.strip_suffix('\n').unwrap_or(&golden).split('\n').collect();
            let java_lines = lines
                .iter()
                .filter(|line| line.trim_start().starts_with("\"javaExecutablePath\": "))
                .count();
            assert_eq!(java_lines, 1, "{} on {platform} states one Java executable", fixture.model);
            let expected: Vec<&str> = lines
                .into_iter()
                .filter(|line| !line.trim_start().starts_with("\"javaExecutablePath\": "))
                .collect();
            assert_eq!(
                files.product_info_without_runtime,
                expected.join("\n"),
                "{} on {platform}",
                fixture.model
            );
        }
    }
}

/// Renders `product-info.json` of the IDEA model on Linux, with a custom property, a flavor and `builtin_modules`.
fn product_info_with(builtin_modules: Option<&str>) -> String {
    let mut model: Value = serde_json::from_str(&read_text(testdata(IDEA.model))).unwrap();
    model["customProperties"] = serde_json::json!([{"key": "k", "value": "v"}]);
    model["flavors"] = serde_json::json!(["minimal"]);
    let model = parse_launch_model(model.to_string().as_bytes()).unwrap();
    let builtin_modules = builtin_modules.map(|text| parse_builtin_modules(text.as_bytes()).unwrap());
    let application_info = IDEA.read_application_info();
    let core_class_path = crate::tests::test_core_class_path();
    let product = Product {
        model: &model,
        application_info: &application_info,
        build_number: "263.SNAPSHOT",
        build_date: "202601010000",
        core_class_path: Some(&core_class_path),
        git_revision: None,
        plugin_repository_artifacts_url: None,
        builtin_modules: builtin_modules.as_ref(),
    };
    render_product_info(&product, parse_platform("linux_x64").unwrap(), &[], true).unwrap()
}

/// `productInfoJsonWithBuiltinModules` puts `bundledPlugins`, `modules` and `fileExtensions` after `customProperties`
/// and before `flavors`, and `layout` last. `modules` names the plugin aliases of the layout. A layout item without a
/// class path states none.
#[test]
fn product_info_states_the_builtin_modules_at_the_kotlin_positions() {
    let lists = r#",
  "bundledPlugins": [
    "com.intellij",
    "Git4Idea"
  ],
  "modules": [
    "com.intellij.modules.platform",
    "com.intellij.modules.lang"
  ],
  "fileExtensions": [
    "*.java",
    "*.kt"
  ]"#;
    let layout = r#",
  "layout": [
    {
      "name": "com.intellij",
      "kind": "plugin",
      "classPath": [
        "lib/app.jar",
        "lib/util.jar"
      ]
    },
    {
      "name": "com.intellij.modules.platform",
      "kind": "pluginAlias"
    },
    {
      "name": "intellij.platform.vcs",
      "kind": "productModuleV2",
      "classPath": [
        "lib/modules/vcs.jar"
      ]
    },
    {
      "name": "com.intellij.modules.lang",
      "kind": "pluginAlias"
    },
    {
      "name": "intellij.git",
      "kind": "moduleV2"
    }
  ]"#;
    // The input layout is the expected one, with an empty class path on the item that states none.
    let mut items: Value = serde_json::from_str(layout.strip_prefix(",\n  \"layout\": ").unwrap()).unwrap();
    items[4]["classPath"] = serde_json::json!([]);
    let builtin_modules = serde_json::json!({
        "layout": items,
        "plugins": ["com.intellij", "Git4Idea"],
        "fileExtensions": ["*.java", "*.kt"],
    })
    .to_string();
    let without = product_info_with(None);
    let flavors = without.find(",\n  \"flavors\": ").expect("the model states a flavor");
    assert!(without[..flavors].contains("\n  \"customProperties\": "), "{without}");
    let end = without.strip_suffix("\n}").expect("the object ends the text");
    let expected = format!("{}{lists}{}{layout}\n}}", &without[..flavors], &end[flavors..]);
    assert_eq!(product_info_with(Some(&builtin_modules)), expected);
}

/// `productInfoJsonWithBuiltinModules` writes no key for an empty list.
#[test]
fn product_info_leaves_out_an_empty_list_of_the_builtin_modules() {
    let without = product_info_with(None);
    for text in ["{}", r#"{"layout": [], "plugins": [], "fileExtensions": []}"#] {
        assert_eq!(product_info_with(Some(text)), without, "{text}");
    }
    let info = product_info_with(Some(r#"{"layout": [{"name": "com.intellij", "kind": "plugin"}], "plugins": []}"#));
    let end = without.strip_suffix("\n}").unwrap();
    assert_eq!(
        info,
        format!("{end},\n  \"layout\": [\n    {{\n      \"name\": \"com.intellij\",\n      \"kind\": \"plugin\"\n    }}\n  ]\n}}")
    );
}

#[test]
fn full_model_renders_the_other_three_files() {
    // The server is a release build and a language server, so it gets no EAP line and no fatal error block.
    let model = test_model(SERVER.model);
    let windows = SERVER.render(&model, "windows_x64", "", "a=@@settings_dir@@\n").unwrap();
    assert_eq!(windows.build_txt, "IIS-263.1234");
    assert_eq!(windows.vm_options, "-Xmx4g\r\n-Dwindows=\"1\"\r\n-Djava.awt.headless=true\r\n");
    // Windows converts the line separators to CRLF.
    assert_eq!(windows.idea_properties, "a=IntelliJServer\r\n\r\nx=IntelliJServer/x\r\n");
    // The model states no Linux lines, so the file has the memory lines and the headless line.
    let linux = SERVER.render(&model, "linux_x64", "", "").unwrap();
    assert_eq!(linux.vm_options, "-Xmx4g\n-Djava.awt.headless=true\n");
}

/// The vmoptions file is the memory lines, the common lines, the product lines, then the lines of the OS.
#[test]
fn vm_options_compose_the_common_file_and_the_model() {
    let common = "# A note.\n\n-XX:+Common\n  \n-ea\n-Dsun.java2d.metal=true\n";
    assert_eq!(
        common_vm_options(common).collect::<Vec<_>>(),
        strings(&["-XX:+Common", "-ea", "-Dsun.java2d.metal=true"])
    );
    let mut model = test_model(RELEASE.model);
    model.vm_options.product = strings(&["-Dproduct=1"]);
    let mac = RELEASE.render_with_common(&model, "darwin_aarch64", "", "", common).unwrap();
    assert_eq!(
        mac.vm_options,
        "-Xmx2048m\n-XX:+Common\n-ea\n-Dsun.java2d.metal=true\n-Dproduct=1\n-Dx=mac\n"
    );
    // The model states no Windows lines.
    let windows = RELEASE.render_with_common(&model, "windows_x64", "", "", common).unwrap();
    assert_eq!(
        windows.vm_options,
        "-Xmx2048m\r\n-XX:+Common\r\n-ea\r\n-Dsun.java2d.metal=true\r\n-Dproduct=1\r\n"
    );
}

/// A language server drops the lines of a desktop toolkit after the EAP line goes in, then adds the headless line.
#[test]
fn language_server_vm_options_are_headless() {
    let mut model = test_model(IDEA.model);
    model.language_server = true;
    model.vm_options.product = strings(&["-Dawt.lock.fair=true", "-Dswing.x=1", "-Dskiko.y=2", "-Dkept=1"]);
    let files = IDEA
        .render_with_common(&model, "linux_x64", "", "", "-ea\n-Dsun.java2d.metal=true\n")
        .unwrap();
    assert_eq!(
        files.vm_options,
        format!("-Xmx2048m\n{EAP_LINE}\n-ea\n-Dkept=1\n-Dx=linux\n-Djava.awt.headless=true\n")
    );
}

/// The vmoptions file of the embedded frontend has its own parts, the common lines and the EAP flag of the product.
/// The headless rule of a language server applies to the file of the product only.
#[test]
fn frontend_vm_options_follow_the_pipeline_of_the_product() {
    let mut model = test_model(IDEA.model);
    let common = "-XX:+Common\n";
    let plain = IDEA.render_with_common(&model, "linux_x64", "", "", common).unwrap();
    assert_eq!(
        plain.frontend_vm_options, None,
        "a model without frontendVmOptions renders no frontend file"
    );
    model.frontend_vm_options = Some(VmOptions {
        memory: strings(&["-Xms256m", "-Xmx1024m"]),
        product: strings(&["-Dfrontend=1", "-Dawt.x=1"]),
        os: HashMap::from([(OS_MAC.to_owned(), strings(&["-Dmac=frontend"]))]),
    });
    let mac = IDEA.render_with_common(&model, "darwin_aarch64", "", "", common).unwrap();
    assert_eq!(mac.vm_options, format!("-Xmx2048m\n-XX:+Common\n{EAP_LINE}\n-Dx=mac\n"));
    assert_eq!(
        mac.frontend_vm_options,
        Some(format!(
            "-Xms256m\n-Xmx1024m\n-XX:+Common\n{EAP_LINE}\n-Dfrontend=1\n-Dawt.x=1\n-Dmac=frontend\n"
        ))
    );
    // A release product gets no EAP line, and the model states no Windows lines of the frontend.
    let windows = RELEASE.render_with_common(&model, "windows_x64", "", "", common).unwrap();
    assert_eq!(
        windows.frontend_vm_options.as_deref(),
        Some("-Xms256m\r\n-Xmx1024m\r\n-XX:+Common\r\n-Dfrontend=1\r\n-Dawt.x=1\r\n")
    );
    model.language_server = true;
    let server = RELEASE.render_with_common(&model, "linux_x64", "", "", common).unwrap();
    assert_eq!(server.vm_options, "-Xmx2048m\n-XX:+Common\n-Dx=linux\n-Djava.awt.headless=true\n");
    assert_eq!(
        server.frontend_vm_options.as_deref(),
        Some("-Xms256m\n-Xmx1024m\n-XX:+Common\n-Dfrontend=1\n-Dawt.x=1\n")
    );
}

/// A classic-loader launch takes the core classpath in the production order. The multi-routing file system puts
/// `nio-fs.jar` on `-Xbootclasspath/a:`, so the list drops it then.
#[test]
fn launch_boot_class_path_follows_the_production_order() {
    fn product<'a>(model: &'a LaunchModel, application_info: &'a ApplicationInfo, core: Option<&'a [String]>) -> Product<'a> {
        Product {
            model,
            application_info,
            build_number: "263.SNAPSHOT",
            build_date: "202601010000",
            core_class_path: core,
            git_revision: None,
            plugin_repository_artifacts_url: None,
            builtin_modules: None,
        }
    }
    let mut model = test_model(IDEA.model);
    let application_info = IDEA.read_application_info();
    let core = strings(&[
        "b.jar",
        "util.jar",
        "nio-fs.jar",
        "a.jar",
        "platform-loader.jar",
        "a.jar",
        "util-8.jar",
    ]);
    assert_eq!(
        launch_boot_class_path(&product(&model, &application_info, Some(&core))).unwrap(),
        strings(&["platform-loader.jar", "util-8.jar", "util.jar", "a.jar", "b.jar"])
    );

    model.launch.jvm_arguments.multi_routing_file_system = false;
    assert_eq!(
        launch_boot_class_path(&product(&model, &application_info, Some(&core))).unwrap(),
        strings(&["platform-loader.jar", "util-8.jar", "util.jar", "a.jar", "b.jar", "nio-fs.jar"])
    );

    // A modular-loader launch states its list and reads no core classpath.
    model.launch.boot_class_path_jar_names = Some(strings(&["platform-loader.jar"]));
    assert_eq!(
        launch_boot_class_path(&product(&model, &application_info, None)).unwrap(),
        strings(&["platform-loader.jar"])
    );
    let error = launch_boot_class_path(&product(&model, &application_info, Some(&core))).unwrap_err();
    assert_eq!(
        error.to_string(),
        "the launch states bootClassPathJarNames, so it reads no core classpath"
    );
    model.launch.boot_class_path_jar_names = None;
    let error = launch_boot_class_path(&product(&model, &application_info, None)).unwrap_err();
    assert_eq!(
        error.to_string(),
        "the launch states no bootClassPathJarNames, so it needs the core classpath"
    );
}

/// A command with additional jars takes the boot class path of the launch first. A frontend command keeps its own list.
#[test]
fn custom_commands_extend_the_boot_class_path_of_the_launch() {
    let mut model = test_model(IDEA.model);
    let files = IDEA.render(&model, "linux_x64", "", "").unwrap();
    let info: Value = serde_json::from_str(&files.product_info).unwrap();
    let launch = strings(&["platform-loader.jar", "util-8.jar", "util.jar", "product-backend.jar", "app.jar"]);
    assert_eq!(info["launch"][0]["bootClassPathJarNames"], serde_json::json!(launch));
    let mut stdio = launch;
    stdio.push("../plugins/mcpserver-plugin/lib/intellij.mcpserver.stdio.jar".to_owned());
    assert_eq!(
        info["launch"][0]["customCommands"][0]["bootClassPathJarNames"],
        serde_json::json!(stdio)
    );

    // A Qodana launch adds `nio-fs.jar` after the list, which has no `nio-fs.jar` with the multi-routing file system.
    let server = test_model(SERVER.model);
    let files = SERVER.render(&server, "linux_x64", "", "").unwrap();
    let info: Value = serde_json::from_str(&files.product_info).unwrap();
    assert_eq!(
        info["launch"][0]["customCommands"][0]["bootClassPathJarNames"],
        serde_json::json!(["platform-loader.jar", "nio-fs.jar"])
    );

    model.custom_commands[0].boot_class_path_jar_names = strings(&["own.jar"]);
    let error = IDEA.render(&model, "linux_x64", "", "").unwrap_err();
    assert_eq!(
        error.to_string(),
        r#"the custom command ["stdioMcpServer"] states both bootClassPathJarNames and additionalBootClassPathJarNames"#
    );
    model.custom_commands[0].additional_boot_class_path_jar_names.clear();
    let files = IDEA.render(&model, "linux_x64", "", "").unwrap();
    let info: Value = serde_json::from_str(&files.product_info).unwrap();
    assert_eq!(
        info["launch"][0]["customCommands"][0]["bootClassPathJarNames"],
        serde_json::json!(["own.jar"])
    );
}

/// A custom command renders the block it names, and the build number replaces the token in its extra arguments.
#[test]
fn custom_commands_resolve_the_jvm_arguments_block() {
    let mut model = test_model(SERVER.model);
    let qodana = &mut model.custom_commands[0];
    qodana.jvm_arguments = Some(JvmArgumentsRef::Launch);
    qodana.extra_jvm_arguments = strings(&["-Dqodana.build.number=QDJVM-@@build_number@@"]);
    let files = SERVER.render(&model, "linux_x64", "", "").unwrap();
    let info: Value = serde_json::from_str(&files.product_info).unwrap();
    let command = &info["launch"][0]["customCommands"][0];
    let arguments: Vec<&str> = command["additionalJvmArguments"]
        .as_array()
        .unwrap()
        .iter()
        .map(|argument| argument.as_str().unwrap())
        .collect();
    assert_eq!(arguments[0], "-Djava.system.class.loader=com.example.ServerClassLoader");
    assert!(
        arguments.contains(&"-Dintellij.platform.root.module=intellij.server.main"),
        "{arguments:?}"
    );
    assert_eq!(arguments.last(), Some(&"-Dqodana.build.number=QDJVM-263.1234"));
    assert_eq!(command["dataDirectoryName"], "IntelliJServer2026.3");
    // A command without an environment variable name states no data directory name.
    assert_eq!(info["launch"][0]["customCommands"][1]["dataDirectoryName"], Value::Null);

    model.frontend_jvm_arguments = None;
    model.custom_commands[0].jvm_arguments = Some(JvmArgumentsRef::Frontend);
    let error = SERVER.render(&model, "linux_x64", "", "").unwrap_err();
    assert_eq!(
        error.to_string(),
        r#"the custom command ["qodana", "inspect"] names the frontend JVM arguments, but the model states no frontendJvmArguments"#
    );
}

#[test]
fn qodana_custom_command_renders_the_pinned_build_date() {
    let mut model = test_model(SERVER.model);
    model.custom_commands[0].extra_jvm_arguments = strings(&["-Dqodana.build.date=@@build_date@@"]);
    let files = SERVER.render(&model, "linux_x64", "", "").unwrap();
    let info: Value = serde_json::from_str(&files.product_info).unwrap();
    let arguments = json_strings(&info, "/launch/0/customCommands/0/additionalJvmArguments");
    assert!(
        arguments.iter().any(|argument| argument == "-Dqodana.build.date=202601010000"),
        "{arguments:?}"
    );
}

/// Each system writes `idea.properties` as `osIdeaProperties` does: Linux as it is, Windows with CRLF, and macOS with its
/// own lines and the custom properties of the customizer. A language server on macOS gets no macOS lines.
#[test]
fn idea_properties_follow_the_system() {
    let mut model = test_model(IDEA.model);
    model.idea_properties.mac_additions = strings(&["ide.mac.custom=1"]);
    let text = format!("a=IntelliJIdea\n\nb=1{EAP_BLOCK}");
    let linux = IDEA.render(&model, "linux_x64", "", "a=@@settings_dir@@\n").unwrap();
    assert_eq!(linux.idea_properties, text);
    let windows = IDEA.render(&model, "windows_aarch64", "", "a=@@settings_dir@@\r\n").unwrap();
    assert_eq!(windows.idea_properties, text.replace('\n', "\r\n"));
    let mac = IDEA.render(&model, "darwin_x64", "", "a=@@settings_dir@@\n").unwrap();
    assert_eq!(mac.idea_properties, format!("{}\nide.mac.custom=1", mac_idea_properties(&text)));

    let server = test_model(SERVER.model);
    let mac = SERVER.render(&server, "darwin_aarch64", "", "a=@@settings_dir@@\n").unwrap();
    assert_eq!(mac.idea_properties, "a=IntelliJServer\n\nx=IntelliJServer/x\n");
}

/// The EAP flag of the application info decides the vmoptions line and the fatal error block. The model states neither.
#[test]
fn eap_parts_follow_the_application_info() {
    let mut model = test_model(IDEA.model);
    model
        .vm_options
        .os
        .insert(OS_MAC.to_owned(), strings(&["-XX:+A", "-ea", "-Dx=mac"]));
    let eap = IDEA.render(&model, "darwin_aarch64", "", "a=@@settings_dir@@\n").unwrap();
    assert_eq!(eap.vm_options, format!("-Xmx2048m\n-XX:+A\n{EAP_LINE}\n-ea\n-Dx=mac\n"));
    assert_eq!(
        eap.idea_properties,
        mac_idea_properties(&format!("a=IntelliJIdea\n\nb=1{EAP_BLOCK}"))
    );

    let release = RELEASE.render(&model, "darwin_aarch64", "", "a=@@settings_dir@@\n").unwrap();
    assert_eq!(release.vm_options, "-Xmx2048m\n-XX:+A\n-ea\n-Dx=mac\n");
    assert_eq!(
        release.idea_properties,
        mac_idea_properties(&format!("a=IntelliJIdea\n\nb=1{RELEASE_BLOCK}"))
    );
    let info: Value = serde_json::from_str(&release.product_info).unwrap();
    assert_eq!(
        (&info["versionSuffix"], &info["majorVersionReleaseDate"]),
        (&Value::Null, &Value::from("20261201"))
    );

    // A model without the flag gets no block, whatever the application info states.
    model.idea_properties.fatal_error_notification = false;
    let eap = IDEA.render(&model, "darwin_aarch64", "", "a=@@settings_dir@@\n").unwrap();
    assert_eq!(eap.idea_properties, mac_idea_properties("a=IntelliJIdea\n\nb=1"));

    // With neither `-ea` nor a `-D` line, the EAP line goes to the end.
    let mut lines = strings(&["-Xmx2048m", "-XX:+A"]);
    insert_eap_vm_options(&mut lines);
    assert_eq!(lines, strings(&["-Xmx2048m", "-XX:+A", EAP_LINE]));
}

#[test]
fn render_refusals() {
    let model = test_model(IDEA.model);
    let error = IDEA.render_with_common(&model, "darwin_x64", "", "", "-Dname=ü\n").unwrap_err();
    assert_eq!(error.to_string(), r#"the vmoptions line "-Dname=ü" is not ASCII"#);
    for name in ["darwin", "darwin_x86", "macos_x64", "linux-x64", ""] {
        let error = parse_platform(name).unwrap_err();
        assert_eq!(error.to_string(), format!("{name:?} is not a host platform such as darwin_aarch64"));
    }
    // The launch models of the distribution set none of these fields, so the model has no field for them.
    for (field, name) in [
        (r#""jbr17": true"#, "jbr17"),
        (
            r#""launch": {"jvmArguments": {"xBootClassPathJarNames": ["a.jar"]}}"#,
            "xBootClassPathJarNames",
        ),
        (
            r#""launch": {"jvmArguments": {"cdsArchiveFileName": "idea.jsa"}}"#,
            "cdsArchiveFileName",
        ),
        (r#""unknown": 1"#, "unknown"),
        // The action derives these from the application info and `build.txt`.
        (r#""buildNumber": "263.SNAPSHOT""#, "buildNumber"),
        (r#""productName": "IntelliJ IDEA""#, "productName"),
        (r#""version": "2026.3""#, "version"),
        (r#""versionSuffix": "EAP""#, "versionSuffix"),
        (r#""svgIcon": true"#, "svgIcon"),
        (r#""productVendor": "JetBrains""#, "productVendor"),
        (r#""majorVersionReleaseDate": "20260101""#, "majorVersionReleaseDate"),
        (r#""launch": {"linuxStartupWmClass": "jetbrains-idea"}"#, "linuxStartupWmClass"),
        // The EAP flag of the application info decides the fatal error block.
        (r#""ideaProperties": {"suffix": "x"}"#, "suffix"),
        // The action appends the version to the base name and reads the vendor from the application info.
        (r#""dataDirectoryName": "IntelliJIdea2026.3""#, "dataDirectoryName"),
        (
            r#""launch": {"jvmArguments": {"pathsSelector": "IntelliJIdea2026.3"}}"#,
            "pathsSelector",
        ),
        (r#""launch": {"jvmArguments": {"vendorName": "JetBrains"}}"#, "vendorName"),
        (r#""ideaProperties": {"settingsDir": "IntelliJIdea"}"#, "settingsDir"),
        (
            r#""customCommands": [{"commands": [], "dataDirectoryName": "IntelliJIdea2026.3"}]"#,
            "dataDirectoryName",
        ),
        // The model states the common vmoptions lines once, in a file of their own, not once per OS.
        (r#""vmOptions": {"macOS": ["-Xmx2048m"]}"#, "macOS"),
    ] {
        let error = parse_launch_model(format!(r#"{{"productCode": "IU", {field}}}"#).as_bytes()).unwrap_err();
        assert!(
            error
                .to_string()
                .starts_with(&format!("cannot read the launch model: unknown field `{name}`")),
            "{error}"
        );
    }
}
