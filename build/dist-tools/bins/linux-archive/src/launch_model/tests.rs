// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use testkit::{TempDir, require_error, write_file};

use crate::launch_model::{LaunchModel, WindowsInstallerModel, read_launch_model};

#[test]
fn reads_windows_installer_and_mac_root_directory_with_defaults() {
    let temporary = TempDir::new();
    let model_path = temporary.path().join("launch-model.json");
    write_file(
        &model_path,
        r#"{
  "productCode": "PY",
  "baseFileName": "pycharm",
  "macBundle": {
    "bundleIdentifier": "com.jetbrains.pycharm",
    "rootDirectoryName": "PyCharm OSS.app"
  },
  "windowsInstaller": {
    "fileAssociations": ["py", "ipynb"],
    "associateIpr": false,
    "uninstallFeedbackUrl": "https://example.com/uninstall",
    "fullName": "PyCharm",
    "alternativeFullName": "PyCharm Community Edition",
    "installDirName": "PyCharm Custom",
    "publishUninstaller": false,
    "useBigNsis": true
  },
  "unrelatedField": 123
}"#,
    );

    let model = read_launch_model(&model_path).unwrap();
    assert_eq!(
        model,
        LaunchModel {
            base_file_name: Some("pycharm".to_owned()),
            product_code: Some("PY".to_owned()),
            language_server: false,
            mac_root_directory_name: Some("PyCharm OSS.app".to_owned()),
            mac_eap_root_directory_name: None,
            windows_installer: Some(WindowsInstallerModel {
                file_associations: vec!["py".to_owned(), "ipynb".to_owned()],
                associate_ipr: false,
                uninstall_feedback_url: Some("https://example.com/uninstall".to_owned()),
                full_name: Some("PyCharm".to_owned()),
                alternative_full_name: Some("PyCharm Community Edition".to_owned()),
                install_dir_name: Some("PyCharm Custom".to_owned()),
                publish_uninstaller: false,
                use_big_nsis: true,
            }),
        }
    );
}

#[test]
fn applies_kotlin_defaults_when_optional_fields_are_omitted() {
    let temporary = TempDir::new();
    let model_path = temporary.path().join("minimal.json");
    write_file(
        &model_path,
        r#"{
  "productCode": "GO",
  "baseFileName": "goland",
  "macBundle": {
    "bundleIdentifier": "com.jetbrains.goland"
  },
  "windowsInstaller": {}
}"#,
    );

    let model = read_launch_model(&model_path).unwrap();
    assert_eq!(model.mac_root_directory_name, None);
    assert_eq!(
        model.windows_installer,
        Some(WindowsInstallerModel {
            file_associations: Vec::new(),
            associate_ipr: true,
            uninstall_feedback_url: None,
            full_name: None,
            alternative_full_name: None,
            install_dir_name: None,
            publish_uninstaller: true,
            use_big_nsis: false,
        })
    );
}

#[test]
fn refuses_invalid_field_types() {
    let temporary = TempDir::new();
    let bad_bool = temporary.path().join("bad-bool.json");
    write_file(&bad_bool, r#"{"windowsInstaller": {"associateIpr": "yes"}}"#);
    require_error(read_launch_model(&bad_bool), "associateIpr must be a boolean");

    let bad_mac = temporary.path().join("bad-mac.json");
    write_file(&bad_mac, r#"{"macBundle": {"rootDirectoryName": 42}}"#);
    require_error(read_launch_model(&bad_mac), "rootDirectoryName must be a string");
}
