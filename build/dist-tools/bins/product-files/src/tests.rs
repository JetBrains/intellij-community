// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::collections::{BTreeMap, HashMap};

use appinfo::{ApplicationInfo, Replacement};
use serde_json::Value;
use testkit::{Run, read_text, testdata, testdata_dir};

use crate::home_files::{HomeFacts, HomeFile, holds_placeholder, render_home_files};
use crate::model::{LaunchModel, TemplateFile, TemplateValue, parse_launch_model};
use crate::render::{LaunchFiles, OS_WINDOWS, Product, opened_packages, parse_platform, render_launch_files};
use crate::run;

/// `DIST_PINNED_BUILD_DATE_IN_SECONDS`: 2026-01-01T00:00:00Z.
const PINNED_BUILD_DATE_SECONDS: i64 = 1_767_225_600;

pub(crate) fn test_model(name: &str) -> LaunchModel {
    parse_launch_model(read_text(testdata(name)).as_bytes()).unwrap()
}

/// The core classpath of the test distribution, in the sorted order of the payload. It holds `nio-fs.jar`.
const CORE_CLASS_PATH_FILE: &str = "core-classpath.txt";

fn test_core_class_path() -> Vec<String> {
    read_text(testdata(CORE_CLASS_PATH_FILE)).lines().map(str::to_owned).collect()
}

/// One test product: a launch model, its application info, the markers of that application info and its build number.
pub(crate) struct Fixture {
    pub(crate) model: &'static str,
    pub(crate) application_info: &'static str,
    pub(crate) replacements: &'static [(&'static str, &'static str)],
    pub(crate) build_number: &'static str,
}

/// A plain EAP product without a release date.
pub(crate) const IDEA: Fixture = Fixture {
    model: "model.json",
    application_info: "idea",
    replacements: &[],
    build_number: "build.txt",
};

/// The fatal error block of an EAP build, as `ideaPropertiesFatalErrorNotification` writes it.
pub(crate) const EAP_BLOCK: &str = "\n#-----------------------------------------------------------------------\n\
# Change to 'disabled' if you don't want to receive instant visual notifications\n\
# about fatal errors that happen to an IDE or plugins installed.\n\
#-----------------------------------------------------------------------\n\
idea.fatal.error.notification=enabled\n";

/// The lines that `osIdeaProperties` appends on macOS, joined by a line feed.
const MAC_BLOCK: &str = "\n#---------------------------------------------------------------------\n\
# macOS-specific system properties\n\
#---------------------------------------------------------------------\n\
com.apple.mrj.application.live-resize=false\n\
apple.awt.fileDialogForDirectories=true\n\
apple.awt.graphics.UseQuartz=true\n\
apple.awt.fullscreencapturealldisplays=false";

/// The `idea.properties` of macOS for the text of the other systems: the lines of `text`, then the macOS lines.
pub(crate) fn mac_idea_properties(text: &str) -> String {
    format!("{text}\n{MAC_BLOCK}")
}

/// The line that an EAP build inserts into the vmoptions.
pub(crate) const EAP_LINE: &str = "-XX:MaxJavaStackTraceDepth=10000";

/// A language server whose markers state the EAP flag and the product name.
pub(crate) const SERVER: Fixture = Fixture {
    model: "full-model.json",
    application_info: "server",
    replacements: &[("BUNDLE_EAP", "false"), ("BUNDLE_NAME", "Server")],
    build_number: "server-build.txt",
};

impl Fixture {
    fn application_info_file(&self) -> String {
        testdata(&format!("application-info/{}.xml", self.application_info))
            .display()
            .to_string()
    }

    pub(crate) fn read_application_info(&self) -> ApplicationInfo {
        let replacements: Vec<Replacement> = self.replacements.iter().map(|(key, value)| Replacement::new(key, value)).collect();
        let file = testdata(&format!("application-info/{}.xml", self.application_info));
        ApplicationInfo::load(&file, &replacements, None, PINNED_BUILD_DATE_SECONDS).unwrap_or_else(|error| panic!("{error:#}"))
    }

    pub(crate) fn build_number(&self) -> String {
        read_text(testdata(self.build_number)).trim().to_owned()
    }

    pub(crate) fn render(&self, model: &LaunchModel, platform: &str, opened: &str, idea_properties: &str) -> anyhow::Result<LaunchFiles> {
        self.render_with_common(model, platform, opened, idea_properties, "")
    }

    /// Renders with `common` as the text of `bin/common.vmoptions`.
    pub(crate) fn render_with_common(
        &self,
        model: &LaunchModel,
        platform: &str,
        opened: &str,
        idea_properties: &str,
        common: &str,
    ) -> anyhow::Result<LaunchFiles> {
        let application_info = self.read_application_info();
        let build_number = self.build_number();
        let build_date = appinfo::format_build_date_time(PINNED_BUILD_DATE_SECONDS);
        // A classic-loader launch reads the core classpath, as the action passes it for such a model only.
        let core_class_path = test_core_class_path();
        let product = Product {
            model,
            application_info: &application_info,
            build_number: &build_number,
            build_date: &build_date,
            core_class_path: model
                .launch
                .boot_class_path_jar_names
                .is_none()
                .then_some(core_class_path.as_slice()),
            git_revision: None,
            plugin_repository_artifacts_url: None,
        };
        render_launch_files(&product, parse_platform(platform)?, opened, idea_properties, common)
    }

    /// The options of the tool, without the model and the outputs.
    fn inputs(&self) -> Vec<String> {
        let mut args = vec![
            format!("--application-info={}", self.application_info_file()),
            format!("--build-number={}", testdata(self.build_number).display()),
            format!("--build-date-seconds={PINNED_BUILD_DATE_SECONDS}"),
        ];
        args.extend(self.replacements.iter().map(|(key, value)| format!("--replacement={key}={value}")));
        args
    }
}

pub(crate) fn strings(values: &[&str]) -> Vec<String> {
    values.iter().map(|value| (*value).to_owned()).collect()
}

/// The JVM arguments of a JSON array at `pointer`, or none when the field is absent.
pub(crate) fn json_strings(info: &Value, pointer: &str) -> Vec<String> {
    info.pointer(pointer)
        .and_then(Value::as_array)
        .map(|values| values.iter().map(|value| value.as_str().unwrap().to_owned()).collect())
        .unwrap_or_default()
}

fn run_tool(args: &[String]) -> Run {
    testkit::run_tool(run, args)
}

#[test]
fn the_tool_writes_the_four_files() {
    let dir = tempfile::tempdir().unwrap();
    let write = |name: &str, content: &str| {
        let path = dir.path().join(name);
        std::fs::write(&path, content).unwrap();
        path.display().to_string()
    };
    let out = |name: &str| dir.path().join(name).display().to_string();
    let model = write("model.json", &read_text(testdata("model.json")));
    let mut args = vec![
        format!("--model={model}"),
        "--platform=darwin_aarch64".to_owned(),
        format!(
            "--opened-packages={}",
            write("opened.txt", "--add-opens=java.base/java.lang=ALL-UNNAMED\n")
        ),
        format!("--idea-properties={}", write("idea.properties", "a=@@settings_dir@@\n")),
        format!("--common-vmoptions={}", write("common.vmoptions", "# A note.\n-XX:+Common\n")),
        format!("--build-txt-out={}", out("build.txt")),
        format!("--idea-properties-out={}", out("out.properties")),
        format!("--vmoptions-out={}", out("out.vmoptions")),
        format!("--product-info-out={}", out("product-info.json")),
        format!("--core-classpath-jar-names={}", testdata(CORE_CLASS_PATH_FILE).display()),
    ];
    args.extend(IDEA.inputs());
    let result = run_tool(&args);
    assert_eq!((result.code, result.errors.as_str()), (0, ""), "a run that succeeds writes nothing");
    assert_eq!(
        std::fs::read_to_string(out("out.vmoptions")).unwrap(),
        format!("-Xmx2048m\n-XX:+Common\n{EAP_LINE}\n-Dx=mac\n")
    );
    assert_eq!(std::fs::read_to_string(out("build.txt")).unwrap(), "IU-263.SNAPSHOT");
    assert_eq!(
        std::fs::read_to_string(out("out.properties")).unwrap(),
        mac_idea_properties(&format!("a=IntelliJIdea\n\nb=1{EAP_BLOCK}"))
    );

    let result = run_tool(&args[..1]);
    assert_eq!(result.code, 2, "a missing option must fail with exit code 2");
    assert_eq!(result.errors, "ERROR: --platform is required\n");

    let mut broken = args;
    broken[1] = "--platform=solaris_x64".to_owned();
    let result = run_tool(&broken);
    assert_eq!(result.code, 1);
    assert_eq!(
        result.errors,
        "ERROR: \"solaris_x64\" is not a host platform such as darwin_aarch64\n"
    );
}

/// An installer build passes the commit hash and the artifacts URL of its TeamCity build. `product-info.json` states the
/// first 13 characters of the hash as the first custom property. The vmoptions file states the plugin repository of the
/// product code below the artifacts URL, after the product lines. The distribution of an installer platform composes the
/// runtime module repository, and the launch names it.
#[test]
fn the_tool_writes_the_values_of_an_installer_build() {
    let dir = tempfile::tempdir().unwrap();
    let write = |name: &str, content: &str| {
        let path = dir.path().join(name);
        std::fs::write(&path, content).unwrap();
        path.display().to_string()
    };
    let out = |name: &str| dir.path().join(name).display().to_string();
    let mut model: Value = serde_json::from_str(&read_text(testdata("model.json"))).unwrap();
    model["customProperties"] = serde_json::json!([{"key": "product.property", "value": "1"}]);
    let model = write("model.json", &model.to_string());
    let urls = "https://example.com/1:id/IU-plugins/plugins.xml,https://example.com/1:id/IU-plugins/auto-uploading/plugins.xml";
    let mut args = vec![
        format!("--model={model}"),
        "--platform=linux_x64".to_owned(),
        format!("--opened-packages={}", write("opened.txt", "")),
        format!("--idea-properties={}", write("idea.properties", "a=@@settings_dir@@\n")),
        format!("--common-vmoptions={}", write("common.vmoptions", "-XX:+Common\n")),
        format!("--build-txt-out={}", out("build.txt")),
        format!("--idea-properties-out={}", out("out.properties")),
        format!("--vmoptions-out={}", out("out.vmoptions")),
        format!("--product-info-out={}", out("product-info.json")),
        format!("--core-classpath-jar-names={}", testdata(CORE_CLASS_PATH_FILE).display()),
        "--git-revision=897abcac7e67d9c3f2b0a1e4d5c6b7a8f9e0d1c2".to_owned(),
        "--plugin-repository-artifacts-url=https://example.com/1:id".to_owned(),
        "--runtime-module-repository".to_owned(),
        format!("--third-party-libraries={}", testdata("third-party-libraries/table.json").display()),
        format!("--third-party-libraries-html-out={}", out("third-party-libraries.html")),
        format!("--third-party-libraries-json-out={}", out("third-party-libraries.json")),
    ];
    args.extend(IDEA.inputs());
    let result = run_tool(&args);
    assert_eq!((result.code, result.errors.as_str()), (0, ""));
    // The table is the JSON of the installer, and the HTML renders its entries.
    assert_eq!(
        std::fs::read_to_string(out("third-party-libraries.json")).unwrap(),
        read_text(testdata("third-party-libraries/table.json"))
    );
    // A final line feed of the checked-in table does not reach the installer, which has none.
    let table = write(
        "table.json",
        &format!("{}\n", read_text(testdata("third-party-libraries/table.json"))),
    );
    let mut with_line_feed = args.clone();
    let index = with_line_feed
        .iter()
        .position(|arg| arg.starts_with("--third-party-libraries="))
        .unwrap();
    with_line_feed[index] = format!("--third-party-libraries={table}");
    assert_eq!(run_tool(&with_line_feed).code, 0);
    assert_eq!(
        std::fs::read_to_string(out("third-party-libraries.json")).unwrap(),
        read_text(testdata("third-party-libraries/table.json"))
    );
    assert_eq!(
        std::fs::read_to_string(out("third-party-libraries.html")).unwrap(),
        read_text(testdata("third-party-libraries/table.html"))
    );
    assert_eq!(
        std::fs::read_to_string(out("out.vmoptions")).unwrap(),
        format!("-Xmx2048m\n-XX:+Common\n{EAP_LINE}\n-Dintellij.plugins.custom.built.in.repository.url={urls}\n-Dx=linux\n")
    );
    let info: Value = serde_json::from_str(&std::fs::read_to_string(out("product-info.json")).unwrap()).unwrap();
    assert_eq!(
        info["customProperties"],
        serde_json::json!([{"key": "source.git.revision", "value": "897abcac7e67d"}, {"key": "product.property", "value": "1"}])
    );
    // The distribution composes the runtime module repository, so the launch names it.
    assert!(
        json_strings(&info, "/launch/0/additionalJvmArguments")
            .contains(&"-Dintellij.platform.runtime.repository.path=$IDE_HOME/modules/module-descriptors.dat".to_owned()),
        "{info}"
    );

    // A product without `prepareCustomPluginRepositoryForPublishedPlugins` gets no repository line.
    let mut model: Value = serde_json::from_str(&read_text(testdata("model.json"))).unwrap();
    model["customPluginRepository"] = Value::Bool(false);
    let mut without_repository = args.clone();
    without_repository[0] = format!("--model={}", write("no-repository.json", &model.to_string()));
    assert_eq!(run_tool(&without_repository).code, 0);
    assert_eq!(
        std::fs::read_to_string(out("out.vmoptions")).unwrap(),
        format!("-Xmx2048m\n-XX:+Common\n{EAP_LINE}\n-Dx=linux\n")
    );

    let url_error = "ERROR: --plugin-repository-artifacts-url must be a URL that does not start with http: and does not end with /";
    let revision_error = "ERROR: --git-revision must be a commit hash of at least 13 lowercase hex digits";
    for (option, message) in [
        (
            "--plugin-repository-artifacts-url=http://example.com/1:id",
            format!("{url_error}: \"http://example.com/1:id\"\n"),
        ),
        (
            "--plugin-repository-artifacts-url=https://example.com/1:id/",
            format!("{url_error}: \"https://example.com/1:id/\"\n"),
        ),
        ("--git-revision=897abcac7e67", format!("{revision_error}: \"897abcac7e67\"\n")),
        ("--git-revision=897ABCAC7E67D", format!("{revision_error}: \"897ABCAC7E67D\"\n")),
    ] {
        let mut refused = args.clone();
        let index = refused
            .iter()
            .position(|arg| arg.starts_with(option.split('=').next().unwrap()))
            .unwrap();
        refused[index] = option.to_owned();
        let result = run_tool(&refused);
        assert_eq!((result.code, result.errors.as_str()), (2, message.as_str()), "{option}");
    }
}

/// A model with `frontendVmOptions` needs `--frontend-vmoptions-out`, and a model without it refuses the option.
#[test]
fn the_tool_writes_the_frontend_vmoptions_file_when_the_model_states_it() {
    let tool = ToolRun::new();
    let mut model: Value = serde_json::from_str(&read_text(testdata("model.json"))).unwrap();
    model["frontendVmOptions"] = serde_json::json!({"memory": ["-Xmx1024m"], "os": {"Linux": ["-Dx=frontend"]}});
    let frontend_model = tool.write("frontend-model.json", &model.to_string());
    let plain_model = testdata("model.json").display().to_string();
    let args_of = |model: &str, extra: &[String]| -> Vec<String> {
        let mut args = tool.base_args();
        args[0] = format!("--model={model}");
        args.extend(IDEA.inputs());
        args.extend(extra.iter().cloned());
        args
    };
    let frontend_out = format!("--frontend-vmoptions-out={}", tool.out("frontend.vmoptions"));

    let result = run_tool(&args_of(&frontend_model, std::slice::from_ref(&frontend_out)));
    assert_eq!(result.code, 0, "{}", result.errors);
    assert_eq!(
        std::fs::read_to_string(tool.out("frontend.vmoptions")).unwrap(),
        format!("-Xmx1024m\n{EAP_LINE}\n-Dx=frontend\n")
    );

    // An installer build names the repository of the frontend product code in the frontend file, as the frontend
    // context does, and the repository of the product in the product file.
    model["frontendPluginRepositoryProductCode"] = Value::from("JBC");
    let repository_model = tool.write("repository-model.json", &model.to_string());
    let artifacts = "--plugin-repository-artifacts-url=https://example.com/1:id".to_owned();
    let result = run_tool(&args_of(&repository_model, &[frontend_out.clone(), artifacts]));
    assert_eq!(result.code, 0, "{}", result.errors);
    let line = |code: &str| {
        format!(
            "-Dintellij.plugins.custom.built.in.repository.url=https://example.com/1:id/{code}-plugins/plugins.xml,https://example.com/1:id/{code}-plugins/auto-uploading/plugins.xml"
        )
    };
    assert_eq!(
        std::fs::read_to_string(tool.out("frontend.vmoptions")).unwrap(),
        format!("-Xmx1024m\n{EAP_LINE}\n{}\n-Dx=frontend\n", line("JBC"))
    );
    assert!(std::fs::read_to_string(tool.out("out.vmoptions")).unwrap().contains(&line("IU")));

    for (model, extra, want) in [
        (
            &frontend_model,
            Vec::new(),
            (
                1,
                format!("ERROR: {frontend_model} states frontendVmOptions, so --frontend-vmoptions-out is required\n"),
            ),
        ),
        (
            &plain_model,
            vec![frontend_out],
            (
                1,
                format!("ERROR: --frontend-vmoptions-out is set, but {plain_model} states no frontendVmOptions\n"),
            ),
        ),
        (
            &frontend_model,
            strings(&["--frontend-vmoptions-out="]),
            (2, "ERROR: --frontend-vmoptions-out must not be empty\n".to_owned()),
        ),
    ] {
        let result = run_tool(&args_of(model, &extra));
        assert_eq!((result.code, result.errors), want, "{extra:?}");
    }
}

/// The files of the macOS app template of the repository, which Bazel puts in the runfiles five directories above
/// `testdata/`.
fn mac_template_files() -> Vec<String> {
    let root = testdata_dir().join("../../../../../platform/build-scripts/resources/mac/Contents");
    let mut files = vec![root.join("Info.plist").display().to_string()];
    for language in ["en", "ja", "ko", "zh-Hans", "zh-Hant"] {
        files.push(
            root.join(format!("Resources/{language}.lproj/InfoPlist.strings"))
                .display()
                .to_string(),
        );
    }
    files
}

/// On macOS, a model with `macBundle` needs `--mac-bundle-out` and the template. Any other run refuses both.
#[test]
fn the_tool_writes_the_mac_bundle_on_macos() {
    let tool = ToolRun::new();
    let mut model: Value = serde_json::from_str(&read_text(testdata("model.json"))).unwrap();
    model["macBundle"] = serde_json::json!({"bundleIdentifier": "com.example", "minOSXVersion": "10.13"});
    let mac_model = tool.write("mac-model.json", &model.to_string());
    let plain_model = testdata("model.json").display().to_string();
    let args_of = |model: &str, platform: &str, extra: &[String]| -> Vec<String> {
        let mut args = tool.base_args();
        args[0] = format!("--model={model}");
        args[1] = format!("--platform={platform}");
        args.extend(IDEA.inputs());
        args.extend(extra.iter().cloned());
        args
    };
    let mut mac_options: Vec<String> = mac_template_files()
        .iter()
        .map(|file| format!("--mac-bundle-template={file}"))
        .collect();
    mac_options.push(format!("--mac-bundle-icon=idea.icns={}", tool.write("product.icns", "release")));
    mac_options.push(format!("--mac-bundle-eap-icon=idea.icns={}", tool.write("product_EAP.icns", "eap")));
    mac_options.push(format!("--mac-bundle-out={}", tool.out("Contents")));

    let result = run_tool(&args_of(&mac_model, "darwin_x64", &mac_options));
    assert_eq!((result.code, result.errors.as_str()), (0, ""), "a run that succeeds writes nothing");
    // The test product is EAP, so it takes the EAP icon.
    assert_eq!(std::fs::read_to_string(tool.out("Contents/Resources/idea.icns")).unwrap(), "eap");
    let plist = std::fs::read_to_string(tool.out("Contents/Info.plist")).unwrap();
    assert!(
        plist.contains("<string>com.example-EAP</string>") && plist.contains("<string>x86_64</string>"),
        "{plist}"
    );
    for language in ["en", "ja", "ko", "zh-Hans", "zh-Hant"] {
        let strings = std::fs::read_to_string(tool.out(&format!("Contents/Resources/{language}.lproj/InfoPlist.strings"))).unwrap();
        assert!(
            strings.contains("IntelliJ IDEA") && !strings.contains("@@"),
            "{language}: {strings}"
        );
    }

    // A Linux run of the same model writes no bundle and needs no option.
    let result = run_tool(&args_of(&mac_model, "linux_x64", &[]));
    assert_eq!((result.code, result.errors.as_str()), (0, ""));

    for (model, platform, extra, want) in [
        (
            &mac_model,
            "darwin_aarch64",
            Vec::new(),
            (
                1,
                format!("ERROR: {mac_model} states macBundle, so --mac-bundle-out is required on darwin_aarch64\n"),
            ),
        ),
        (
            &mac_model,
            "linux_x64",
            mac_options.clone(),
            (
                1,
                "ERROR: --mac-bundle-out is set, but linux_x64 is not a macOS platform\n".to_owned(),
            ),
        ),
        (
            &plain_model,
            "darwin_aarch64",
            mac_options.clone(),
            (
                1,
                format!("ERROR: --mac-bundle-out is set, but {plain_model} states no macBundle\n"),
            ),
        ),
        (
            &mac_model,
            "darwin_aarch64",
            mac_options[..1].to_vec(),
            (2, "ERROR: --mac-bundle-out and --mac-bundle-template go together\n".to_owned()),
        ),
        (
            &mac_model,
            "linux_x64",
            vec![mac_options[6].clone()],
            (
                2,
                "ERROR: --mac-bundle-icon and --mac-bundle-eap-icon need --mac-bundle-out\n".to_owned(),
            ),
        ),
        (
            &mac_model,
            "darwin_aarch64",
            vec![
                mac_options[0].clone(),
                "--mac-bundle-icon=idea.icns".to_owned(),
                mac_options.last().unwrap().clone(),
            ],
            (2, "ERROR: --mac-bundle-icon is not <name>=<path>: \"idea.icns\"\n".to_owned()),
        ),
        (
            &mac_model,
            "darwin_aarch64",
            vec![
                format!("--mac-bundle-template={}", tool.write("Info.plist", "")),
                mac_options.last().unwrap().clone(),
            ],
            (
                1,
                format!(
                    "ERROR: the macOS app template file {} is not below a Contents directory\n",
                    tool.out("Info.plist")
                ),
            ),
        ),
    ] {
        let result = run_tool(&args_of(model, platform, &extra));
        assert_eq!((result.code, result.errors), want, "{platform} {extra:?}");
    }
}

/// A classic-loader launch needs `--core-classpath-jar-names`, and a modular-loader launch refuses it.
#[test]
fn the_tool_reads_the_core_classpath_for_a_classic_launch() {
    let tool = ToolRun::new();
    let mut model: Value = serde_json::from_str(&read_text(testdata("model.json"))).unwrap();
    model["launch"]["bootClassPathJarNames"] = serde_json::json!(["platform-loader.jar"]);
    let modular_model = tool.write("modular-model.json", &model.to_string());
    let classic_model = testdata("model.json").display().to_string();
    let args_of = |model: &str, core_class_path: Option<String>| -> Vec<String> {
        let mut args: Vec<String> = tool
            .base_args()
            .into_iter()
            .filter(|arg| !arg.starts_with("--core-classpath-jar-names="))
            .collect();
        args[0] = format!("--model={model}");
        args.extend(IDEA.inputs());
        args.extend(core_class_path.map(|file| format!("--core-classpath-jar-names={file}")));
        args
    };
    let core_file = testdata(CORE_CLASS_PATH_FILE).display().to_string();

    let result = run_tool(&args_of(&modular_model, None));
    assert_eq!(result.code, 0, "{}", result.errors);
    assert_eq!(
        tool.product_info()["launch"][0]["customCommands"][0]["bootClassPathJarNames"],
        serde_json::json!([
            "platform-loader.jar",
            "../plugins/mcpserver-plugin/lib/intellij.mcpserver.stdio.jar"
        ])
    );

    for (model, core_class_path, want) in [
        (
            classic_model.as_str(),
            None,
            (
                1,
                format!(
                    "ERROR: {classic_model} states no bootClassPathJarNames of the launch, so --core-classpath-jar-names is required\n"
                ),
            ),
        ),
        (
            modular_model.as_str(),
            Some(core_file),
            (
                1,
                format!("ERROR: --core-classpath-jar-names is set, but {modular_model} states the bootClassPathJarNames of the launch\n"),
            ),
        ),
        (
            classic_model.as_str(),
            Some(String::new()),
            (2, "ERROR: --core-classpath-jar-names must not be empty\n".to_owned()),
        ),
    ] {
        let result = run_tool(&args_of(model, core_class_path.clone()));
        assert_eq!((result.code, result.errors), want, "{model} {core_class_path:?}");
    }

    for (name, content, want) in [
        ("empty.txt", "", "the core classpath names no jar"),
        ("gap.txt", "a.jar\n\nb.jar\n", "the core classpath has an empty line"),
    ] {
        let file = tool.write(name, content);
        let result = run_tool(&args_of(&classic_model, Some(file.clone())));
        assert_eq!((result.code, result.errors), (1, format!("ERROR: {want}: {file}\n")), "{name}");
    }
}

#[test]
fn options_refuse_every_other_form() {
    for (args, expected) in [
        (vec!["--model"], "ERROR: --model takes a value, as in --model=<value>"),
        (vec!["-m"], r#"ERROR: expected an option in the form --key=value, but got "-m""#),
        (vec!["--model=a", "--model=b"], "ERROR: --model must be specified at most once"),
        (vec!["--model="], "ERROR: --model is required"),
        (vec![], "ERROR: --model is required"),
    ] {
        let result = run_tool(&strings(&args));
        assert_eq!(
            (result.code, result.errors.as_str()),
            (2, format!("{expected}\n").as_str()),
            "{args:?}"
        );
    }
    // A request with every required option refuses what no option takes.
    let tool = ToolRun::new();
    for (extra, expected) in [
        ("--unknown=x", "ERROR: unknown option: --unknown"),
        (
            "model.json",
            r#"ERROR: expected an option in the form --key=value, but got "model.json""#,
        ),
    ] {
        let mut args = tool.base_args();
        args.extend(IDEA.inputs());
        args.push(extra.to_owned());
        let result = run_tool(&args);
        assert_eq!(
            (result.code, result.errors.as_str()),
            (2, format!("{expected}\n").as_str()),
            "{extra}"
        );
    }
}

/// The facts of `product-info.json` that the application info and `build.txt` give, on Linux.
fn derived_facts(files: &LaunchFiles) -> Vec<(String, Value)> {
    let info: Value = serde_json::from_str(&files.product_info).unwrap();
    let mut facts: Vec<(String, Value)> = [
        "name",
        "version",
        "versionSuffix",
        "buildNumber",
        "svgIconPath",
        "productVendor",
        "majorVersionReleaseDate",
    ]
    .into_iter()
    .map(|key| (key.to_owned(), info[key].clone()))
    .collect();
    facts.push(("startupWmClass".to_owned(), info["launch"][0]["startupWmClass"].clone()));
    facts
}

fn facts(values: &[(&str, Value)]) -> Vec<(String, Value)> {
    values.iter().map(|(key, value)| ((*key).to_owned(), value.clone())).collect()
}

/// A plain product without a release date takes the pinned build date. A language server applies its markers before
/// the XML is read, and its `yyyyMMddHHmm` release date loses the time.
#[test]
fn product_info_takes_the_facts_of_the_application_info() {
    let idea = IDEA.render(&test_model(IDEA.model), "linux_x64", "", "").unwrap();
    assert_eq!(
        derived_facts(&idea),
        facts(&[
            ("name", "IntelliJ IDEA".into()),
            ("version", "2026.3".into()),
            ("versionSuffix", "EAP".into()),
            ("buildNumber", "263.SNAPSHOT".into()),
            ("svgIconPath", "bin/idea.svg".into()),
            ("productVendor", "JetBrains".into()),
            ("majorVersionReleaseDate", "20260101".into()),
            ("startupWmClass", "jetbrains-idea".into()),
        ])
    );
    let server = SERVER.render(&test_model(SERVER.model), "linux_x64", "", "").unwrap();
    assert_eq!(
        derived_facts(&server),
        facts(&[
            ("name", "Server \"Q\"\\\t\u{1}\u{7f} ü".into()),
            ("version", "2026.3".into()),
            ("versionSuffix", Value::Null),
            ("buildNumber", "263.1234".into()),
            ("svgIconPath", "bin/server.svg".into()),
            ("productVendor", "JetBrains".into()),
            ("majorVersionReleaseDate", "20261231".into()),
            ("startupWmClass", "jetbrains-server-\"q\"\\\t\u{1}\u{7f}-ü".into()),
        ])
    );
}

/// The files of the tool in a temporary directory, with the model and the platform of [`IDEA`].
struct ToolRun {
    dir: tempfile::TempDir,
}

impl ToolRun {
    fn new() -> Self {
        Self {
            dir: tempfile::tempdir().unwrap(),
        }
    }

    fn write(&self, name: &str, content: &str) -> String {
        let path = self.dir.path().join(name);
        std::fs::write(&path, content).unwrap();
        path.display().to_string()
    }

    fn out(&self, name: &str) -> String {
        self.dir.path().join(name).display().to_string()
    }

    /// Runs the tool with the base arguments, `options`, the build number of `testdata/build.txt` and the pinned build
    /// date.
    fn run(&self, options: &[String]) -> Run {
        let mut args = self.base_args();
        args.extend_from_slice(options);
        args.extend([
            format!("--build-number={}", testdata("build.txt").display()),
            format!("--build-date-seconds={PINNED_BUILD_DATE_SECONDS}"),
        ]);
        run_tool(&args)
    }

    /// Runs the tool as [`ToolRun::run`] does, requires a success and returns `product-info.json`.
    #[track_caller]
    fn product_info_of(&self, options: &[String]) -> Value {
        let result = self.run(options);
        assert_eq!(result.code, 0, "{}", result.errors);
        self.product_info()
    }

    /// The model, the platform, the base files and the outputs, without the application info options.
    fn base_args(&self) -> Vec<String> {
        vec![
            format!("--model={}", testdata("model.json").display()),
            "--platform=linux_x64".to_owned(),
            format!("--opened-packages={}", self.write("opened.txt", "")),
            format!("--idea-properties={}", self.write("idea.properties", "")),
            format!("--common-vmoptions={}", self.write("common.vmoptions", "")),
            format!("--build-txt-out={}", self.out("build.txt")),
            format!("--idea-properties-out={}", self.out("out.properties")),
            format!("--vmoptions-out={}", self.out("out.vmoptions")),
            format!("--product-info-out={}", self.out("product-info.json")),
            format!("--core-classpath-jar-names={}", testdata(CORE_CLASS_PATH_FILE).display()),
        ]
    }

    fn product_info(&self) -> Value {
        serde_json::from_str(&std::fs::read_to_string(self.out("product-info.json")).unwrap()).unwrap()
    }
}

/// A frontend takes the names, the version and the release date of its host. A part that the host does not state
/// comes from the frontend.
#[test]
fn the_tool_reads_the_host_of_a_frontend() {
    let info = ToolRun::new().product_info_of(&[
        format!("--application-info={}", testdata("application-info/client.xml").display()),
        format!("--host-application-info={}", testdata("application-info/host.xml").display()),
    ]);
    assert_eq!(
        (
            &info["name"],
            &info["version"],
            &info["versionSuffix"],
            &info["majorVersionReleaseDate"],
            &info["svgIconPath"],
            &info["launch"][0]["startupWmClass"],
        ),
        (
            &Value::from("JetBrains Rider"),
            &Value::from("2026.4.9"),
            &Value::from("EAP 6 D"),
            &Value::from("20261001"),
            &Value::from("bin/idea.svg"),
            &Value::from("jetbrains-rider"),
        )
    );
}

/// The tool replaces the markers in their order, and a later marker sees the text of an earlier one.
#[test]
fn the_tool_applies_the_replacements() {
    let tool = ToolRun::new();
    let xml = read_text(testdata("application-info/server.xml")).replace("__BUNDLE_EAP__", "__FIRST__");
    let info = tool.product_info_of(&[
        format!("--application-info={}", tool.write("server.xml", &xml)),
        "--replacement=FIRST=__SECOND__".to_owned(),
        "--replacement=SECOND=true".to_owned(),
        "--replacement=BUNDLE_NAME=".to_owned(),
    ]);
    assert_eq!(info["versionSuffix"], "EAP");
}

/// A release product without a release date takes the pinned build date, as an EAP product does. A release build
/// takes the date from a system property, and a distribution that Bazel builds sets none.
#[test]
fn the_tool_accepts_a_release_without_a_release_date() {
    let tool = ToolRun::new();
    let xml = read_text(testdata("application-info/idea.xml")).replace(r#"eap="true""#, r#"eap="false""#);
    let info = tool.product_info_of(&[format!("--application-info={}", tool.write("idea.xml", &xml))]);
    assert_eq!(
        (&info["versionSuffix"], &info["majorVersionReleaseDate"]),
        (&Value::Null, &Value::from("20260101"))
    );
}

/// A render error of the application info exits with code 1 and names the file.
#[test]
fn the_tool_refuses_an_application_info_it_cannot_read() {
    let idea = read_text(testdata("application-info/idea.xml"));
    for (name, content, want) in [
        (
            "pattern",
            idea.replace(r#"minor="3""#, r#"minor="3" full="{0}'{1}'""#),
            r#"the version pattern "{0}'{1}'" is not literal text with the elements {0} to {3}"#,
        ),
        (
            "date",
            idea.replace(r#"date="__BUILD_DATE__""#, r#"majorReleaseDate="2026-10-01""#),
            r#"the major release date "2026-10-01" is neither yyyyMMdd nor yyyyMMddHHmm"#,
        ),
        ("marker", idea.replace(r#"minor="3""#, r#"minor="3" suffix="__SUFFIX__""#), ""),
    ] {
        let tool = ToolRun::new();
        let file = tool.write("idea.xml", &content);
        let result = tool.run(&[format!("--application-info={file}")]);
        if want.is_empty() {
            // A marker without a replacement stays in the text, as `BuildUtils.replaceAll` leaves it.
            assert_eq!(result.code, 0, "{name}: {}", result.errors);
            assert_eq!(tool.product_info()["versionSuffix"], "__SUFFIX__", "{name}");
            continue;
        }
        assert_eq!(result.code, 1, "{name}: {}", result.errors);
        assert!(result.errors.contains(want), "{name}: {}", result.errors);
        assert!(
            result.errors.contains(&file),
            "{name}: the error must name the file: {}",
            result.errors
        );
    }

    let tool = ToolRun::new();
    let mut args = tool.base_args();
    args.extend([
        format!("--application-info={}", testdata("application-info/idea.xml").display()),
        format!("--build-number={}", tool.write("empty.txt", " \n")),
        format!("--build-date-seconds={PINNED_BUILD_DATE_SECONDS}"),
    ]);
    let result = run_tool(&args);
    assert_eq!(result.code, 1);
    assert!(result.errors.starts_with("ERROR: the build number is empty: "), "{}", result.errors);
}

/// The application info options are required, except the host and the replacements.
#[test]
fn the_application_info_options_are_checked() {
    let tool = ToolRun::new();
    let inputs = IDEA.inputs();
    for (skipped, want) in [
        (0, "ERROR: --application-info is required"),
        (1, "ERROR: --build-number is required"),
        (2, "ERROR: --build-date-seconds is required"),
    ] {
        let mut args = tool.base_args();
        args.extend(
            inputs
                .iter()
                .enumerate()
                .filter(|(index, _)| *index != skipped)
                .map(|(_, arg)| arg.clone()),
        );
        let result = run_tool(&args);
        assert_eq!(
            (result.code, result.errors.as_str()),
            (2, format!("{want}\n").as_str()),
            "{skipped}"
        );
    }
    for (extra, want) in [
        (
            "--build-date-seconds=soon",
            r#"ERROR: --build-date-seconds is not a number of seconds: "soon""#,
        ),
        ("--host-application-info=", "ERROR: --host-application-info must not be empty"),
        (
            "--replacement=VALUE",
            r#"ERROR: a replacement is '<key>=<value>', and "VALUE" is not"#,
        ),
        (
            "--replacement==value",
            r#"ERROR: a replacement is '<key>=<value>', and "=value" is not"#,
        ),
        ("--replacement=A=1", r#"ERROR: the replacement "A" is stated more than once"#),
    ] {
        let mut args = tool.base_args();
        args.extend(
            inputs
                .iter()
                .filter(|arg| !(extra.starts_with("--build-date") && arg.starts_with("--build-date")))
                .cloned(),
        );
        args.push("--replacement=A=0".to_owned());
        args.push(extra.to_owned());
        let result = run_tool(&args);
        assert_eq!((result.code, result.errors.as_str()), (2, format!("{want}\n").as_str()), "{extra}");
    }
}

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
    model["customCommands"][0]["commands"] = serde_json::json!(["ijLight"]);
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
