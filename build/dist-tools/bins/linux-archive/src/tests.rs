// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::{Path, PathBuf};

use testkit::{TempDir, run_tool, write_file};

use crate::run;

fn write_export(directory: &Path) -> (PathBuf, PathBuf, PathBuf) {
    let export = directory.join("export");
    write_file(export.join("bin/idea"), "launcher");
    write_file(export.join("bin/idea.vmoptions"), "-Xmx1g\n");
    write_file(export.join("jbr/bin/java"), "java");
    write_file(export.join("lib/app.jar"), "jar");
    write_file(
        export.join("product-info.json"),
        r#"{"launch":[{"os":"Linux","launcherPath":"bin/idea","javaExecutablePath":"jbr/bin/java","vmOptionsFilePath":"bin/idea.vmoptions"}]}"#,
    );
    write_file(export.join("fingerprint.txt"), "v5:abc\n");
    let layout = directory.join("local-layout.json");
    write_file(
        &layout,
        r#"{
  "version": 1,
  "files": [
    {"path": "bin/idea", "runfile": "_main/bin/idea", "executable": true, "hash": 1},
    {"path": "bin/idea.vmoptions", "runfile": "_main/bin/idea.vmoptions", "executable": false, "hash": 1},
    {"path": "jbr/bin/java", "runfile": "_main/jbr/bin/java", "executable": true, "hash": 1},
    {"path": "lib/app.jar", "runfile": "_main/lib/app.jar", "executable": false, "hash": 1},
    {"path": "product-info.json", "runfile": "_main/product-info.json", "executable": false, "hash": 1}
  ],
  "metadata": ["fingerprint.txt"]
}"#,
    );
    let build_number = directory.join("build-number.txt");
    write_file(&build_number, "271.4694\n");
    (export, layout, build_number)
}

#[test]
fn write_and_check_modes_round_trip() {
    let temporary = TempDir::new();
    let (export, layout, build_number) = write_export(temporary.path());
    let archive = temporary.path().join("idea.tar.gz");
    let stamp = temporary.path().join("check.stamp");

    run_tool(
        run,
        &[
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--mtime=1700000000".to_owned(),
            format!("--out={}", archive.display()),
        ],
    )
    .assert_success();
    assert!(archive.is_file());

    run_tool(
        run,
        &[
            "check".to_owned(),
            format!("--archive={}", archive.display()),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            format!("--stamp={}", stamp.display()),
        ],
    )
    .assert_success();
    assert!(stamp.is_file());
}

#[test]
fn invalid_options_are_refused_in_write_and_check_modes() {
    let temporary = TempDir::new();
    let (export, layout, build_number) = write_export(temporary.path());
    let archive = temporary.path().join("idea.tar.gz");

    run_tool(
        run,
        &[
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--mtime=not-a-number".to_owned(),
            format!("--out={}", archive.display()),
        ],
    )
    .assert_error("is not a number of seconds");

    run_tool(
        run,
        &[
            "check".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
        ],
    )
    .assert_error("--archive is required");

    run_tool(
        run,
        &[
            "check".to_owned(),
            format!("--archive={}", archive.display()),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--stamp=".to_owned(),
        ],
    )
    .assert_error("--stamp must not be empty");

    run_tool(run, &["check-linux-archive", "--help"]).assert_success();
    run_tool(
        run,
        &[
            "check-linux-archive".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=idea-@BUILD_NUMBER@".to_owned(),
            format!("--build-number={}", build_number.display()),
            "--mtime=1700000000".to_owned(),
            format!("--out={}", archive.display()),
        ],
    )
    .assert_error("usage: linux-archive");
}

#[test]
fn help_succeeds_in_both_modes() {
    run_tool(run, &["--help"]).assert_success();
    run_tool(run, &["check", "--help"]).assert_success();
    run_tool(run, &["zip", "--help"]).assert_success();
    run_tool(run, &["check-zip", "--help"]).assert_success();
    run_tool(run, &["nsis", "--help"]).assert_success();
    run_tool(run, &["check-nsis-zip", "--help"]).assert_success();
    run_tool(run, &["sign-uninstaller", "--help"]).assert_success();
}

#[test]
fn sign_uninstaller_refuses_invalid_option_combinations() {
    let temporary = TempDir::new();
    let base = [
        "sign-uninstaller".to_owned(),
        format!("--target={}", temporary.path().join("u.exe").display()),
        format!("--copy-out={}", temporary.path().join("copy.exe").display()),
        format!("--work-dir={}", temporary.path().join("work").display()),
        format!("--sign-client={}", temporary.path().join("client").display()),
    ];

    run_tool(run, &base).assert_error("--sign-options or --content-type is required");

    let mut both = base.to_vec();
    both.push("--sign-options=opts".to_owned());
    both.push("--content-type=application/x-exe".to_owned());
    run_tool(run, &both).assert_error("mutually exclusive");

    let mut opts_with_ext = base.to_vec();
    opts_with_ext.push("--sign-options=opts".to_owned());
    opts_with_ext.push("--extension=jsign_replace=true".to_owned());
    run_tool(run, &opts_with_ext).assert_error("cannot be combined with --extension");
}

#[cfg(unix)]
#[test]
fn sign_uninstaller_round_trips_with_options_file_and_inline_flags() {
    let temporary = TempDir::new();
    let client = temporary.path().join("codesign-client.sh");
    write_file(
        &client,
        "#!/bin/sh\n\
         set -eu\n\
         out=''\n\
         for arg in \"$@\"; do\n\
           case \"$arg\" in\n\
             -signed-files-dir=*) out=\"${arg#-signed-files-dir=}\" ;;\n\
             -*) ;;\n\
             *) file=\"$arg\" ;;\n\
           esac\n\
         done\n\
         printf 'SIGNED:' > \"$out/$(basename \"$file\")\"\n\
         cat \"$file\" >> \"$out/$(basename \"$file\")\"\n",
    );
    testkit::set_mode(&client, 0o755);

    let options = temporary.path().join("sign-options.txt");
    write_file(
        &options,
        "windows-content-type=application/x-exe\nwindows-extension=jsign_replace=true\n",
    );
    let credentials = temporary.path().join("creds.txt");
    write_file(&credentials, "SERVICE_ACCOUNT_NAME=u\nSERVICE_ACCOUNT_TOKEN=t\n");

    let target_file = temporary.path().join("tmp-uninst-1.exe");
    write_file(&target_file, "RAW-1");
    let copy_out = temporary.path().join("out/Uninstall-1.exe");
    run_tool(
        run,
        &[
            "sign-uninstaller".to_owned(),
            format!("--target={}", target_file.display()),
            format!("--copy-out={}", copy_out.display()),
            format!("--work-dir={}", temporary.path().join("work-1").display()),
            format!("--sign-client={}", client.display()),
            format!("--sign-options={}", options.display()),
            format!("--sign-credentials={}", credentials.display()),
        ],
    )
    .assert_success();
    assert_eq!(std::fs::read(&target_file).unwrap(), b"SIGNED:RAW-1");
    assert_eq!(std::fs::read(&copy_out).unwrap(), b"SIGNED:RAW-1");

    let target_inline = temporary.path().join("tmp-uninst-2.exe");
    write_file(&target_inline, "RAW-2");
    let copy_inline = temporary.path().join("out/Uninstall-2.exe");
    run_tool(
        run,
        &[
            "sign-uninstaller".to_owned(),
            format!("--target={}", target_inline.display()),
            format!("--copy-out={}", copy_inline.display()),
            format!("--work-dir={}", temporary.path().join("work-2").display()),
            format!("--sign-client={}", client.display()),
            "--content-type=application/x-exe".to_owned(),
            "--extension=jsign_replace=true".to_owned(),
        ],
    )
    .assert_success();
    assert_eq!(std::fs::read(&target_inline).unwrap(), b"SIGNED:RAW-2");
    assert_eq!(std::fs::read(&copy_inline).unwrap(), b"SIGNED:RAW-2");
}

#[test]
fn zip_and_check_zip_resolve_mac_root_directory_from_launch_model() {
    let temporary = TempDir::new();
    let (export, layout, _build_number) = write_export(temporary.path());
    let app_info = temporary.path().join("ApplicationInfo.xml");
    write_file(
        &app_info,
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="false"/>
  <company name="JetBrains s.r.o."/>
  <build number="IC-__BUILD__" date="__BUILD_DATE__"/>
  <names product="IDEA" fullname="IntelliJ IDEA" script="idea"/>
</component>"#,
    );

    let custom_model = temporary.path().join("custom-launch.json");
    write_file(
        &custom_model,
        r#"{"productCode":"IC","baseFileName":"idea","macBundle":{"rootDirectoryName":"IntelliJ IDEA OSS.app"}}"#,
    );
    let custom_zip = temporary.path().join("custom.mac.zip");
    run_tool(
        run,
        &[
            "zip".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            format!("--launch-model={}", custom_model.display()),
            format!("--mac-application-info={}", app_info.display()),
            "--mtime=1700000000".to_owned(),
            format!("--out={}", custom_zip.display()),
        ],
    )
    .assert_success();
    run_tool(
        run,
        &[
            "check-zip".to_owned(),
            format!("--archive={}", custom_zip.display()),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=IntelliJ IDEA OSS.app/Contents".to_owned(),
            "--mtime=1700000000".to_owned(),
        ],
    )
    .assert_success();
    run_tool(
        run,
        &[
            "check-zip".to_owned(),
            format!("--archive={}", custom_zip.display()),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            format!("--launch-model={}", custom_model.display()),
            format!("--mac-application-info={}", app_info.display()),
            "--mtime=1700000000".to_owned(),
        ],
    )
    .assert_success();

    // `eapRootDirectoryName` is the name of an EAP build, and the EAP flag comes from `--mac-application-info`.
    let eap_model = temporary.path().join("eap-launch.json");
    write_file(
        &eap_model,
        r#"{"productCode":"RD","baseFileName":"rider","macBundle":{"rootDirectoryName":"Rider.app","eapRootDirectoryName":"Rider EAP.app"}}"#,
    );
    let eap_info = temporary.path().join("EapApplicationInfo.xml");
    write_file(
        &eap_info,
        std::fs::read_to_string(&app_info)
            .unwrap()
            .replace(r#"eap="false""#, r#"eap="true""#),
    );
    for (info, root) in [(&app_info, "Rider.app"), (&eap_info, "Rider EAP.app")] {
        let zip = temporary.path().join(format!("{root}.zip"));
        run_tool(
            run,
            &[
                "zip".to_owned(),
                format!("--export={}", export.display()),
                format!("--layout={}", layout.display()),
                format!("--launch-model={}", eap_model.display()),
                format!("--mac-application-info={}", info.display()),
                "--mtime=1700000000".to_owned(),
                format!("--out={}", zip.display()),
            ],
        )
        .assert_success();
        run_tool(
            run,
            &[
                "check-zip".to_owned(),
                format!("--archive={}", zip.display()),
                format!("--export={}", export.display()),
                format!("--layout={}", layout.display()),
                format!("--root-directory={root}/Contents"),
                "--mtime=1700000000".to_owned(),
            ],
        )
        .assert_success();
    }

    // When `macBundle.rootDirectoryName` is absent, falls back to `--mac-application-info`.
    let default_model = temporary.path().join("default-launch.json");
    write_file(&default_model, r#"{"productCode":"IC","baseFileName":"idea","macBundle":{}}"#);
    let default_zip = temporary.path().join("default.mac.zip");
    run_tool(
        run,
        &[
            "zip".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            format!("--launch-model={}", default_model.display()),
            format!("--mac-application-info={}", app_info.display()),
            "--mtime=1700000000".to_owned(),
            format!("--out={}", default_zip.display()),
        ],
    )
    .assert_success();
    run_tool(
        run,
        &[
            "check-zip".to_owned(),
            format!("--archive={}", default_zip.display()),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=IntelliJ IDEA.app/Contents".to_owned(),
            "--mtime=1700000000".to_owned(),
        ],
    )
    .assert_success();

    // Without `--mac-application-info`, a launch model without `rootDirectoryName` fails cleanly.
    run_tool(
        run,
        &[
            "zip".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            format!("--launch-model={}", default_model.display()),
            "--mtime=1700000000".to_owned(),
            format!("--out={}", temporary.path().join("missing-app-info.zip").display()),
        ],
    )
    .assert_error("--mac-application-info is required");

    // `--root-directory` cannot be combined with `--launch-model`.
    run_tool(
        run,
        &[
            "zip".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            "--root-directory=Custom.app/Contents".to_owned(),
            format!("--launch-model={}", custom_model.display()),
            "--mtime=1700000000".to_owned(),
            format!("--out={}", temporary.path().join("conflict.zip").display()),
        ],
    )
    .assert_error("--root-directory cannot be combined");
}

#[test]
fn nsis_requires_base_file_name_and_product_code_from_cli_or_launch_model() {
    let temporary = TempDir::new();
    let (export, layout, build_number) = write_export(temporary.path());
    let app_info = temporary.path().join("ApplicationInfo.xml");
    write_file(&app_info, "");
    let empty_model = temporary.path().join("empty-launch.json");
    write_file(&empty_model, r"{}");

    run_tool(
        run,
        &[
            "nsis".to_owned(),
            format!("--export={}", export.display()),
            format!("--layout={}", layout.display()),
            format!("--nsis-dir={}", temporary.path().display()),
            format!("--nsis-conf-dir={}", temporary.path().display()),
            format!("--application-info={}", app_info.display()),
            format!("--build-number={}", build_number.display()),
            "--mtime=1700000000".to_owned(),
            "--arch=x64".to_owned(),
            format!("--launch-model={}", empty_model.display()),
            format!("--out={}", temporary.path().join("out.exe").display()),
        ],
    )
    .assert_error("--base-file-name is required");
}
