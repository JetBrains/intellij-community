// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::{Path, PathBuf};
#[cfg(unix)]
use std::sync::Mutex;
use std::time::Duration;

use appinfo::ApplicationInfo;
use component::layout::LocalLayout;

use super::{
    CheckNsisZipOutcome, ConfigNsiParams, MAX_RETRY_JITTER_MS, RETRY_BASE_DELAYS, WindowsArch, WindowsSignConfig, amend_version_number,
    check_build_number, check_nsis_zip, compare_zip_with_extracted_dir, generate_nsis_file_lists, is_transient_client_failure,
    render_config_nsi, render_windows_uninstaller_sign_script, retry_delay,
};
#[cfg(unix)]
use super::{
    Credentials, render_unix_uninstaller_sign_script, render_unix_uninstaller_sign_script_with_delays, sign_windows_exe_with_sleep,
};
use crate::test_support::runfile;
use crate::zip_archive::{ZipArchiveOptions, write_zip_archive};

const PINNED_MTIME: u64 = 1_700_000_000;

fn write_win_export(export: &Path, layout_path: &Path, files: &[(&str, &[u8], bool)]) {
    let mut layout_files = Vec::with_capacity(files.len());
    for &(rel, bytes, executable) in files {
        let dest = export.join(rel);
        fs::create_dir_all(dest.parent().unwrap()).unwrap();
        fs::write(&dest, bytes).unwrap();
        layout_files.push(runfile(rel, executable, None));
    }
    let layout = LocalLayout {
        version: 1,
        files: layout_files,
        metadata: Vec::new(),
    };
    fs::write(layout_path, serde_json::to_string(&layout).unwrap()).unwrap();
}

#[test]
fn generates_installer_and_uninstaller_lists_matching_nsis_generator() {
    let files = vec![
        ("bin/goland64.exe".to_owned(), PathBuf::from("/abs/bin/goland64.exe")),
        (
            "plugins/python/helpers/run.py".to_owned(),
            PathBuf::from("/abs/plugins/python/helpers/run.py"),
        ),
        ("product-info.json".to_owned(), PathBuf::from("/abs/product-info.json")),
    ];
    let (installer, uninstaller) = generate_nsis_file_lists(&files);

    assert!(installer.contains("SetOutPath \"$INSTDIR\"\nFile \"/abs/product-info.json\"\n"));
    assert!(installer.contains("SetOutPath \"$INSTDIR\\bin\"\nFile \"/abs/bin/goland64.exe\"\n"));
    assert!(installer.contains("SetOutPath \"$INSTDIR\\plugins\\python\\helpers\"\nFile \"/abs/plugins/python/helpers/run.py\"\n"));

    assert!(uninstaller.contains("Delete \"$INSTDIR\\bin\\goland64.exe\"\n"));
    assert!(
        uninstaller
            .contains("Delete \"$INSTDIR\\plugins\\python\\helpers\\run.py\"\nDelete \"$INSTDIR\\plugins\\python\\helpers\\run.pyc\"\n")
    );
    assert!(
        uninstaller
            .contains("RMDir /R \"$INSTDIR\\plugins\\python\\helpers\\__pycache__\"\nRMDir \"$INSTDIR\\plugins\\python\\helpers\"\n")
    );
    assert!(uninstaller.contains("RMDir /R \"$INSTDIR\\plugins\\python\\__pycache__\"\nRMDir \"$INSTDIR\\plugins\\python\"\n"));
    assert!(uninstaller.contains("RMDir /R \"$INSTDIR\\plugins\\__pycache__\"\nRMDir \"$INSTDIR\\plugins\"\n"));
    assert!(uninstaller.ends_with("RMDir \"$INSTDIR\"\n"));
}

#[test]
fn long_paths_wrap_with_extended_path_prefix_and_escape_dollar() {
    let long_segment = "a".repeat(160);
    let rel = format!("plugins/$weird/{long_segment}/file.txt");
    let files = vec![(rel, PathBuf::from("/abs/file.txt"))];
    let (installer, uninstaller) = generate_nsis_file_lists(&files);

    assert!(installer.contains("Push $INSTDIR\nGetFullPathName $INSTDIR \"$INSTDIR\"\nStrCpy $INSTDIR \"\\\\?\\$INSTDIR\"\n"));
    assert!(installer.contains("SetOutPath \"$INSTDIR\\plugins\\$$weird\\"));
    assert!(installer.contains("Pop $INSTDIR\n"));
    assert!(uninstaller.contains("Push $INSTDIR\n"));
    assert!(uninstaller.contains("Delete \"$INSTDIR\\plugins\\$$weird\\"));
}

#[test]
fn renders_config_nsi_for_eap_and_release() {
    let temp = testkit::TempDir::new();
    let app_info_path = temp.path().join("ApplicationInfo.xml");
    fs::write(
        &app_info_path,
        r#"<component>
            <version major="2027" minor="1" full="{0}.{1}" eap="false"/>
            <company name="JetBrains s.r.o." shortName="JetBrains"/>
            <build number="PY-271.5655" date="20261218"/>
            <names product="PyCharm" fullname="PyCharm"/>
        </component>"#,
    )
    .unwrap();
    let app = ApplicationInfo::load(&app_info_path, &[], None, i64::try_from(PINNED_MTIME).unwrap()).unwrap();
    let config = render_config_nsi(&ConfigNsiParams {
        arch: WindowsArch::Aarch64,
        images_dir: temp.path(),
        app: &app,
        build_number: "271.5655",
        base_file_name: "pycharm",
        product_code: "PY",
        file_associations: &["py".to_owned(), ".ipynb".to_owned()],
        full_name_override: None,
        alternative_full_name: Some("PyCharm Community Edition"),
        uninstall_feedback_url: Some("https://www.jetbrains.com/pycharm/uninstall/?version={productCode}-{majorVersion}.{minorVersion}"),
        install_dir_name_override: None,
        system_selector: "PyCharm2027.1",
        uninstaller_sign_cmd: "echo uninstaller not published",
    });

    assert!(config.contains("!define INSTALLER_ARCH 43620\n"));
    assert!(config.contains("!define MUI_PRODUCT \"PyCharm\"\n"));
    assert!(config.contains("!define MUI_PRODUCT_ALT \"PyCharm Community Edition\"\n"));
    assert!(config.contains("!define PRODUCT_EXE_FILE \"pycharm64.exe\"\n"));
    assert!(config.contains("!define ASSOCIATION \".py,.ipynb\"\n"));
    assert!(config.contains("!define UNINSTALL_WEB_PAGE \"https://www.jetbrains.com/pycharm/uninstall/?version=PY-2027.1\"\n"));
    assert!(config.contains("!define FILE_VERSION_NUM 271.5655.0.0\n"));
    assert!(config.contains("!define PRODUCT_VERSION_NUM 2027.1.0.0\n"));
    assert!(config.contains("!define INSTALL_DIR_AND_SHORTCUT_NAME \"PyCharm 2027.1\"\n"));
    assert!(config.contains("!define PRODUCT_WITH_VER \"${MUI_PRODUCT} 2027.1\"\n"));
    assert!(config.contains("!define PRODUCT_PATHS_SELECTOR \"PyCharm2027.1\"\n"));
}

#[test]
fn build_number_and_version_amendment() {
    assert_eq!(amend_version_number("271.5655"), "271.5655.0.0");
    assert_eq!(amend_version_number("271.5655.1"), "271.5655.1.0");
    assert_eq!(amend_version_number("271.5655.1.2"), "271.5655.1.2");
    check_build_number("271.5655.1").unwrap();
    check_build_number("271.70000").unwrap_err();
}

#[test]
fn compare_zip_with_extracted_dir_detects_matches_and_differences() {
    let temp = testkit::TempDir::new();
    let export = temp.path().join("export");
    let layout = temp.path().join("local-layout.json");
    write_win_export(
        &export,
        &layout,
        &[
            ("bin/goland64.exe", b"launcher-bytes", true),
            ("lib/app.jar", b"jar-payload-0123456789", false),
            (
                "product-info.json",
                br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#,
                false,
            ),
        ],
    );
    let zip = temp.path().join("goland.win.zip");
    write_zip_archive(&ZipArchiveOptions {
        export: &export,
        layout: &layout,
        root: "",
        mtime: PINNED_MTIME,
        without_runtime: None,
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &zip,
    })
    .unwrap();

    let extracted = temp.path().join("extracted");
    fs::create_dir_all(extracted.join("bin")).unwrap();
    fs::create_dir_all(extracted.join("lib")).unwrap();
    fs::write(extracted.join("bin/goland64.exe"), b"launcher-bytes").unwrap();
    fs::write(extracted.join("lib/app.jar"), b"jar-payload-0123456789").unwrap();
    fs::write(
        extracted.join("product-info.json"),
        br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#,
    )
    .unwrap();

    assert_eq!(compare_zip_with_extracted_dir(&zip, &extracted).unwrap(), 3);

    // Extra file in EXE fails.
    fs::write(extracted.join("extra.txt"), b"unexpected").unwrap();
    let err = compare_zip_with_extracted_dir(&zip, &extracted).unwrap_err();
    assert!(err.to_string().contains("Files present only in EXE:\n  extra.txt"));
    fs::remove_file(extracted.join("extra.txt")).unwrap();

    // Modified file fails.
    fs::write(extracted.join("lib/app.jar"), b"different-payload-1234").unwrap();
    let err = compare_zip_with_extracted_dir(&zip, &extracted).unwrap_err();
    assert!(err.to_string().contains("Files with different content:\n  lib/app.jar"));

    // Missing file fails.
    fs::remove_file(extracted.join("lib/app.jar")).unwrap();
    let err = compare_zip_with_extracted_dir(&zip, &extracted).unwrap_err();
    assert!(err.to_string().contains("Files present only in ZIP:\n  lib/app.jar"));
}

#[test]
fn check_nsis_zip_respects_allow_missing_7z_flag() {
    let temp = testkit::TempDir::new();
    let exe = temp.path().join("fake.exe");
    let zip = temp.path().join("fake.zip");
    fs::write(&exe, b"mz").unwrap();
    fs::write(&zip, b"pk").unwrap();

    if super::find_seven_zip().is_none() {
        assert_eq!(
            check_nsis_zip(&exe, &zip, None, true).unwrap(),
            CheckNsisZipOutcome::SkippedMissing7z
        );
        check_nsis_zip(&exe, &zip, None, false).unwrap_err();
    }
}

#[cfg(unix)]
#[test]
fn build_nsis_installer_invokes_fake_makensis_and_signs_outputs() {
    use std::os::unix::fs::PermissionsExt as _;

    use super::{NsisOptions, NsisSigning, build_nsis_installer};

    let temp = testkit::TempDir::new();
    let export = temp.path().join("export");
    let layout = temp.path().join("local-layout.json");
    write_win_export(
        &export,
        &layout,
        &[
            ("bin/goland64.exe", b"launcher", true),
            (
                "product-info.json",
                br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#,
                false,
            ),
        ],
    );

    let nsis_conf_dir = temp.path().join("nsis-conf");
    fs::create_dir_all(&nsis_conf_dir).unwrap();
    fs::write(
        nsis_conf_dir.join("idea.nsi"),
        "!define MUI_ICON \"${IMAGES_LOCATION}\\${PRODUCT_ICON_FILE}\"\n",
    )
    .unwrap();
    fs::write(nsis_conf_dir.join("customInstallActions.nsi"), "; default\n").unwrap();

    let custom_nsi = temp.path().join("customInstallActions.nsi");
    fs::write(&custom_nsi, "; overridden\n").unwrap();

    let images_dir = temp.path().join("images");
    fs::create_dir_all(&images_dir).unwrap();
    for img in ["install.ico", "uninstall.ico", "logo.bmp", "headerlogo.bmp"] {
        fs::write(images_dir.join(img), img.as_bytes()).unwrap();
    }

    let app_info = temp.path().join("ApplicationInfo.xml");
    fs::write(
        &app_info,
        r#"<component>
            <version major="2027" minor="1" full="{0}.{1}" eap="true"/>
            <company name="JetBrains s.r.o." shortName="JetBrains"/>
            <build number="GO-271.5655" date="20261218"/>
            <names product="GoLand" fullname="GoLand"/>
        </component>"#,
    )
    .unwrap();

    let build_number = temp.path().join("build-number.txt");
    fs::write(&build_number, "271.5655\n").unwrap();

    let sign_options = temp.path().join("sign-options.txt");
    fs::write(
        &sign_options,
        "client-version=1\nwindows-content-type=application/x-exe\nwindows-extension=jsign_replace=true\n",
    )
    .unwrap();
    let credentials = temp.path().join("creds.txt");
    fs::write(&credentials, "SERVICE_ACCOUNT_NAME=test-user\nSERVICE_ACCOUNT_TOKEN=test-secret\n").unwrap();

    let fake_signer = temp.path().join("fake-signer.sh");
    fs::write(
        &fake_signer,
        r#"#!/bin/sh
set -eu
[ "$SERVICE_ACCOUNT_NAME" = "test-user" ]
[ "$SERVICE_ACCOUNT_TOKEN" = "test-secret" ]
signed_dir=""
for arg in "$@"; do
  case "$arg" in
    -signed-files-dir=*) signed_dir="${arg#-signed-files-dir=}" ;;
  esac
  last="$arg"
done
name="$(basename "$last")"
printf 'SIGNED:' > "$signed_dir/$name"
cat "$last" >> "$signed_dir/$name"
"#,
    )
    .unwrap();
    fs::set_permissions(&fake_signer, fs::Permissions::from_mode(0o755)).unwrap();

    let nsis_dir = temp.path().join("nsis");
    fs::create_dir_all(nsis_dir.join("Bin")).unwrap();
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
    let fake_makensis = nsis_dir.join("Bin").join(format!("makensis-{os}-{arch}"));
    fs::write(
        &fake_makensis,
        r#"#!/bin/sh
set -eu
out_dir=""
out_file=""
script=""
for arg in "$@"; do
  case "$arg" in
    -DOUT_DIR=*) out_dir="${arg#-DOUT_DIR=}" ;;
    -DOUT_FILE=*) out_file="${arg#-DOUT_FILE=}" ;;
    *.nsi) script="$arg" ;;
  esac
done
conf_dir="$(dirname "$script")"
grep -q '${IMAGES_LOCATION}/' "$script"
grep -q '; overridden' "$conf_dir/customInstallActions.nsi"
grep -q '!define INSTALLER_ARCH 34404' "$conf_dir/config.nsi"
uninst_cmd="$(sed -n 's/^!uninstfinalize "\(.*\)"$/\1/p' "$conf_dir/config.nsi")"
tmp_uninst="$conf_dir/temp-uninst.exe"
printf 'UNINST-RAW' > "$tmp_uninst"
run_cmd="$(printf '%s' "$uninst_cmd" | sed "s|%1|$tmp_uninst|g")"
sh -c "$run_cmd"
printf 'EXE-RAW:' > "$out_dir/$out_file.exe"
cat "$tmp_uninst" >> "$out_dir/$out_file.exe"
"#,
    )
    .unwrap();
    fs::set_permissions(&fake_makensis, fs::Permissions::from_mode(0o755)).unwrap();

    let out_exe = temp.path().join("result/goland.exe");
    let out_uninst = temp.path().join("result/Uninstall-GO-amd64.exe");
    let exe_signed_list = temp.path().join("result/exe.signed.txt");
    let uninst_signed_list = temp.path().join("result/uninst.signed.txt");

    build_nsis_installer(&NsisOptions {
        export: &export,
        layout: &layout,
        nsis_dir: &nsis_dir,
        nsis_conf_dir: &nsis_conf_dir,
        images: &[images_dir],
        custom_nsi_files: &[custom_nsi],
        application_info: &app_info,
        build_number_file: &build_number,
        mtime: PINNED_MTIME,
        arch: WindowsArch::X64,
        base_file_name: "goland",
        product_code: "GO",
        associate_ipr: false,
        file_associations: &["go".to_owned()],
        full_name_override: None,
        alternative_full_name: None,
        uninstall_feedback_url: None,
        install_dir_name_override: None,
        system_selector_override: None,
        excluded_runtime_paths: &[],
        out: &out_exe,
        uninstaller_out: Some(&out_uninst),
        signing: Some(NsisSigning {
            client: &fake_signer,
            options: &sign_options,
            credentials: &credentials,
            signed_files_out: Some(&exe_signed_list),
            uninstaller_signed_files_out: Some(&uninst_signed_list),
        }),
    })
    .unwrap();

    assert_eq!(fs::read(&out_uninst).unwrap(), b"SIGNED:UNINST-RAW");
    assert_eq!(fs::read(&out_exe).unwrap(), b"SIGNED:EXE-RAW:SIGNED:UNINST-RAW");
    assert_eq!(fs::read_to_string(&exe_signed_list).unwrap(), "goland.exe\n");
    assert_eq!(fs::read_to_string(&uninst_signed_list).unwrap(), "Uninstall-GO-amd64.exe\n");
}

#[cfg(unix)]
#[test]
fn check_nsis_zip_strips_nsis_metadata_using_7z() {
    use std::os::unix::fs::PermissionsExt as _;

    let temp = testkit::TempDir::new();
    let export = temp.path().join("export");
    let layout = temp.path().join("local-layout.json");
    write_win_export(
        &export,
        &layout,
        &[
            ("bin/goland64.exe", b"launcher", true),
            ("product-info.json", br#"{"launch":[]}"#, false),
        ],
    );
    let zip = temp.path().join("goland.win.zip");
    write_zip_archive(&ZipArchiveOptions {
        export: &export,
        layout: &layout,
        root: "",
        mtime: PINNED_MTIME,
        without_runtime: None,
        excluded_runtime_paths: &[],
        compression_level: 6,
        out: &zip,
    })
    .unwrap();

    let fake_exe = temp.path().join("goland.exe");
    fs::write(&fake_exe, b"exe").unwrap();

    let fake_7z = temp.path().join("fake-7z.sh");
    fs::write(
        &fake_7z,
        r#"#!/bin/sh
set -eu
mkdir -p '$PLUGINSDIR' bin
printf 'plugin' > '$PLUGINSDIR/UAC.dll'
printf 'uninst' > bin/Uninstall.exe
printf 'uninst-nsis' > bin/Uninstall.exe.nsis
printf 'launcher' > bin/goland64.exe
printf '{"launch":[]}' > product-info.json
"#,
    )
    .unwrap();
    fs::set_permissions(&fake_7z, fs::Permissions::from_mode(0o755)).unwrap();

    let outcome = check_nsis_zip(&fake_exe, &zip, Some(&fake_7z), false).unwrap();
    assert_eq!(outcome, CheckNsisZipOutcome::Checked(2));
}

#[test]
fn uninstfinalize_command_uses_nsis_windows_quotes_on_windows_and_posix_quotes_on_unix() {
    use super::{format_uninstaller_copy_cmd, format_uninstaller_sign_cmd};

    let win_script = Path::new(r"C:\work dir\sign-uninstaller.cmd");
    assert_eq!(
        format_uninstaller_sign_cmd(win_script, true),
        r#"$\"C:\work dir\sign-uninstaller.cmd$\" $\"%1$\""#,
    );

    let unix_script = Path::new("/tmp/it's $dir/sign-uninstaller.sh");
    assert_eq!(
        format_uninstaller_sign_cmd(unix_script, false),
        "'/tmp/it'\\''s $dir/sign-uninstaller.sh' '%1'",
    );

    let win_copy = Path::new(r"C:\out dir\Uninstall.exe");
    assert_eq!(
        format_uninstaller_copy_cmd(win_copy, true),
        r#"COPY /B /Y $\"%1$\" $\"C:\out dir\Uninstall.exe$\""#,
    );

    let unix_copy = Path::new("/tmp/o'ut $dir/Uninstall.exe");
    assert_eq!(
        format_uninstaller_copy_cmd(unix_copy, false),
        "cp -f '%1' '/tmp/o'\\''ut $dir/Uninstall.exe'",
    );
}

#[cfg(unix)]
#[test]
fn unix_uninstaller_sign_script_safely_quotes_special_characters() {
    use std::os::unix::fs::PermissionsExt as _;
    use std::process::Command;

    let temp = testkit::TempDir::new();
    let tricky_dir = temp.path().join("dir with $VAR `id` 'quote'");
    let conf_dir = tricky_dir.join("conf");
    let signed_dir = conf_dir.join("_signed");
    let out_dir = tricky_dir.join("out");
    fs::create_dir_all(&signed_dir).unwrap();
    fs::create_dir_all(&out_dir).unwrap();

    let args_log = temp.path().join("args.log");
    let fake_client = tricky_dir.join("client 'bin' $X.sh");
    fs::write(
        &fake_client,
        format!(
            "#!/bin/sh\nset -eu\nprintf '%s\\n' \"$@\" > '{}'\nsigned_dir=\"\"\nfor arg in \"$@\"; do\n  case \"$arg\" in\n    -signed-files-dir=*) signed_dir=\"${{arg#-signed-files-dir=}}\" ;;\n  esac\n  last=\"$arg\"\ndone\nprintf 'SIGNED:' > \"$signed_dir/$(basename \"$last\")\"\ncat \"$last\" >> \"$signed_dir/$(basename \"$last\")\"\n",
            args_log.display(),
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_client, fs::Permissions::from_mode(0o755)).unwrap();

    let sign_config = WindowsSignConfig {
        content_type: "application/x-exe; name=$foo".to_owned(),
        extensions: vec![
            ("jsign_replace".to_owned(), "true".to_owned()),
            ("note".to_owned(), "a $b 'c' d".to_owned()),
        ],
    };
    let uninstaller_copy = out_dir.join("Uninstall 'GO'.exe");
    let server_url = "https://sign.example.test/api?a=1&b=$2&c='3'";
    let script_body = render_unix_uninstaller_sign_script(
        &conf_dir,
        &fake_client,
        &sign_config,
        Some(server_url),
        &signed_dir,
        &uninstaller_copy,
    );
    assert!(script_body.contains("'-server-url=https://sign.example.test/api?a=1&b=$2&c='\\''3'\\'''"));
    assert!(script_body.contains("'-denoted-content-type=application/x-exe; name=$foo'"));
    assert!(script_body.contains("'-extensions=jsign_replace=true,note=a $b '\\''c'\\'' d'"));

    let script_path = conf_dir.join("sign-uninstaller.sh");
    fs::write(&script_path, script_body).unwrap();
    fs::set_permissions(&script_path, fs::Permissions::from_mode(0o755)).unwrap();

    let temp_uninst = temp.path().join("tmp uninst $1.exe");
    fs::write(&temp_uninst, b"RAW-UNINST").unwrap();

    let status = Command::new(&script_path).arg(&temp_uninst).status().unwrap();
    assert!(status.success(), "sign-uninstaller.sh failed with {status}");
    assert_eq!(fs::read(&temp_uninst).unwrap(), b"SIGNED:RAW-UNINST");
    assert_eq!(fs::read(&uninstaller_copy).unwrap(), b"SIGNED:RAW-UNINST");

    let recorded = fs::read_to_string(&args_log).unwrap();
    let lines: Vec<&str> = recorded.lines().collect();
    assert_eq!(
        lines,
        vec![
            "-log-format=text",
            "-server-url=https://sign.example.test/api?a=1&b=$2&c='3'",
            "-extensions=jsign_replace=true,note=a $b 'c' d",
            "-denoted-content-type=application/x-exe; name=$foo",
            &format!("-signed-files-dir={}", signed_dir.display()),
            &conf_dir.join("Uninstall.exe").display().to_string(),
        ]
    );
}

#[test]
fn transient_client_failure_classifier_matches_transient_http_and_network_errors() {
    for transient in [
        "level=error msg=\"failed to login: POST https://codesign.labs.jb.gg/login returned status 502 Bad Gateway\"",
        "500 Internal Server Error",
        "502 Bad Gateway",
        "503 Service Unavailable",
        "504 Gateway Timeout",
        "504 Gateway Time-out",
        "429 Too Many Requests",
        "HTTP/1.1 502",
        "HTTP/2 503",
        "HTTP 500",
        "unexpected status code: 502",
        "status=503",
        "status_code=429",
        "statusCode: 504",
        "server returned 502",
        "response code 500",
        "<title>502</title>",
        "read tcp 10.0.0.1:54321->10.0.0.2:443: read: connection reset by peer",
        "dial tcp 10.0.0.2:443: connect: connection refused",
        "unexpected EOF",
        "Post \"https://codesign.labs.jb.gg/login\": EOF",
        "net/http: TLS handshake timeout",
        "dial tcp 10.0.0.2:443: i/o timeout",
        "Client.Timeout exceeded while awaiting headers",
        "context deadline exceeded",
        "request timed out",
        "request timeout while signing",
        "write tcp 10.0.0.1:1234->10.0.0.2:443: broken pipe",
        "dial tcp: lookup codesign.labs.jb.gg: temporary failure in name resolution",
        "dial tcp: lookup codesign.labs.jb.gg: no such host",
        "dial tcp: lookup codesign.labs.jb.gg: server misbehaving",
        "http2: client connection lost",
        "http2: server sent GOAWAY",
    ] {
        assert!(is_transient_client_failure(transient), "expected transient: {transient}");
    }

    for fatal in [
        "",
        "400 Bad Request",
        "401 Unauthorized",
        "403 Forbidden",
        "404 Not Found",
        "HTTP/1.1 401",
        "status code 403",
        "flag provided but not defined: -timeout",
        "invalid credentials",
        "401 Unauthorized while signing /tmp/homearchive-nsis-502-0/installer500.exe",
        "403 Forbidden for C:\\work\\503\\Uninstall.exe",
        "400 Bad Request: file size 504 bytes invalid",
        "404 Not Found: build 429 not found",
        "401 Unauthorized: timeout.exe",
        "401 Unauthorized: C:\\tools\\timeout.exe",
        "401 Unauthorized: /tmp/timeout.dylib",
        "400 Bad Request: invalid my_timeout parameter",
        "400 Bad Request: invalid timeout_ms value",
        "400 Bad Request: invalid foo.timeout value",
        "error: eof_marker",
        "error—502",
    ] {
        assert!(!is_transient_client_failure(fatal), "expected non-transient: {fatal}");
    }
}

#[cfg(unix)]
#[test]
fn unix_transient_ere_matches_rust_classifier() {
    use std::io::Write as _;
    use std::process::{Command, Stdio};

    let grep_matches = |text: &str| -> bool {
        let mut child = Command::new("grep")
            .args(["-Eiq", super::UNIX_TRANSIENT_ERE])
            .stdin(Stdio::piped())
            .stdout(Stdio::null())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        child.stdin.take().unwrap().write_all(text.as_bytes()).unwrap();
        let output = child.wait_with_output().unwrap();
        assert!(
            output.status.code() == Some(0) || output.status.code() == Some(1),
            "grep failed for {text:?}: {} {}",
            output.status,
            String::from_utf8_lossy(&output.stderr)
        );
        output.status.success()
    };

    for transient in [
        "level=error msg=\"failed to login: POST https://codesign.labs.jb.gg/login returned status 502 Bad Gateway\"",
        "500 Internal Server Error",
        "502 Bad Gateway",
        "503 Service Unavailable",
        "504 Gateway Timeout",
        "504 Gateway Time-out",
        "429 Too Many Requests",
        "HTTP/1.1 502",
        "HTTP/2 503",
        "HTTP 500",
        "unexpected status code: 502",
        "status=503",
        "status_code=429",
        "statusCode: 504",
        "server returned 502",
        "response code 500",
        "<title>502</title>",
        "read tcp 10.0.0.1:54321->10.0.0.2:443: read: connection reset by peer",
        "dial tcp 10.0.0.2:443: connect: connection refused",
        "unexpected EOF",
        "Post \"https://codesign.labs.jb.gg/login\": EOF",
        "net/http: TLS handshake timeout",
        "dial tcp 10.0.0.2:443: i/o timeout",
        "Client.Timeout exceeded while awaiting headers",
        "context deadline exceeded",
        "request timed out",
        "request timeout while signing",
        "write tcp 10.0.0.1:1234->10.0.0.2:443: broken pipe",
        "dial tcp: lookup codesign.labs.jb.gg: temporary failure in name resolution",
        "dial tcp: lookup codesign.labs.jb.gg: no such host",
        "dial tcp: lookup codesign.labs.jb.gg: server misbehaving",
        "http2: client connection lost",
        "http2: server sent GOAWAY",
    ] {
        assert!(grep_matches(transient), "expected UNIX_TRANSIENT_ERE match: {transient}");
    }

    for fatal in [
        "",
        "400 Bad Request",
        "401 Unauthorized",
        "403 Forbidden",
        "404 Not Found",
        "HTTP/1.1 401",
        "status code 403",
        "flag provided but not defined: -timeout",
        "invalid credentials",
        "401 Unauthorized while signing /tmp/homearchive-nsis-502-0/installer500.exe",
        "403 Forbidden for C:\\work\\503\\Uninstall.exe",
        "400 Bad Request: file size 504 bytes invalid",
        "404 Not Found: build 429 not found",
        "401 Unauthorized: timeout.exe",
        "401 Unauthorized: C:\\tools\\timeout.exe",
        "401 Unauthorized: /tmp/timeout.dylib",
        "400 Bad Request: invalid my_timeout parameter",
        "400 Bad Request: invalid timeout_ms value",
        "400 Bad Request: invalid foo.timeout value",
        "status502",
        "error: eof_marker",
        "error—502",
    ] {
        assert!(!grep_matches(fatal), "expected UNIX_TRANSIENT_ERE non-match: {fatal}");
    }
}

#[test]
fn retry_delay_adds_bounded_jitter_to_base_backoff() {
    let max_jitter = Duration::from_millis(MAX_RETRY_JITTER_MS);
    for (index, base) in RETRY_BASE_DELAYS.iter().enumerate() {
        let delay = retry_delay(index);
        assert!(
            delay >= *base && delay < *base + max_jitter,
            "retry {index} delay {delay:?} out of range [{base:?}, {:?})",
            *base + max_jitter
        );
    }
}

#[cfg(unix)]
fn assert_delay_matches_retry(delay: Duration, retry_index: usize) {
    let base = RETRY_BASE_DELAYS[retry_index];
    let max = base + Duration::from_millis(MAX_RETRY_JITTER_MS);
    assert!(
        delay >= base && delay < max,
        "retry {retry_index} delay {delay:?} out of range [{base:?}, {max:?})"
    );
}

#[cfg(unix)]
fn test_sign_config() -> WindowsSignConfig {
    WindowsSignConfig {
        content_type: "application/x-exe".to_owned(),
        extensions: vec![("jsign_replace".to_owned(), "true".to_owned())],
    }
}

#[cfg(unix)]
fn test_credentials() -> Credentials {
    Credentials {
        name: "test-user".to_owned(),
        token: "test-secret".to_owned(),
        url: None,
    }
}

#[cfg(unix)]
#[test]
fn sign_windows_exe_retries_after_503_and_cleans_signed_dir() {
    use std::os::unix::fs::PermissionsExt as _;

    let temp = testkit::TempDir::new();
    let counter = temp.path().join("attempts");
    let exe_path = temp.path().join("installer.exe");
    fs::write(&exe_path, b"EXE-RAW").unwrap();

    let fake_client = temp.path().join("codesign-client.sh");
    fs::write(
        &fake_client,
        format!(
            "#!/bin/sh\n\
set -eu\n\
signed_dir=\"\"\n\
for arg in \"$@\"; do\n\
  case \"$arg\" in\n\
    -signed-files-dir=*) signed_dir=\"${{arg#-signed-files-dir=}}\" ;;\n\
  esac\n\
  last=\"$arg\"\n\
done\n\
count=0\n\
if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
count=$((count + 1))\n\
printf '%s' \"$count\" > '{counter}'\n\
name=$(basename \"$last\")\n\
if [ \"$count\" -eq 1 ]; then\n\
  printf 'STALE' > \"$signed_dir/stale.tmp\"\n\
  printf 'PARTIAL' > \"$signed_dir/$name\"\n\
  echo 'level=error msg=\"POST https://codesign.labs.jb.gg/login returned status 503 Service Unavailable\"' >&2\n\
  exit 1\n\
fi\n\
if [ -e \"$signed_dir/stale.tmp\" ] || [ -e \"$signed_dir/$name\" ]; then\n\
  echo '400 Bad Request: signed directory was not cleaned before retry' >&2\n\
  exit 1\n\
fi\n\
printf 'SIGNED:' > \"$signed_dir/$name\"\n\
cat \"$last\" >> \"$signed_dir/$name\"\n",
            counter = counter.display(),
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_client, fs::Permissions::from_mode(0o755)).unwrap();

    let delays = Mutex::new(Vec::new());
    let work_dir = temp.path().join("sign-work");
    let signed = sign_windows_exe_with_sleep(
        &fake_client,
        &test_sign_config(),
        &test_credentials(),
        &work_dir,
        &exe_path,
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap();

    assert_eq!(fs::read(&signed).unwrap(), b"SIGNED:EXE-RAW");
    assert_eq!(fs::read_to_string(&counter).unwrap(), "2");
    let recorded = delays.into_inner().unwrap();
    assert_eq!(recorded.len(), 1);
    assert_delay_matches_retry(recorded[0], 0);
}

#[cfg(unix)]
#[test]
fn sign_windows_exe_fails_fast_on_401_unauthorized() {
    use std::os::unix::fs::PermissionsExt as _;

    let temp = testkit::TempDir::new();
    let counter = temp.path().join("attempts");
    let exe_path = temp.path().join("installer.exe");
    fs::write(&exe_path, b"EXE-RAW").unwrap();

    let fake_client = temp.path().join("codesign-client.sh");
    fs::write(
        &fake_client,
        format!(
            "#!/bin/sh\n\
set -eu\n\
count=0\n\
if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
count=$((count + 1))\n\
printf '%s' \"$count\" > '{counter}'\n\
echo 'level=error msg=\"POST https://codesign.labs.jb.gg/login returned status 401 Unauthorized\"' >&2\n\
exit 1\n",
            counter = counter.display(),
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_client, fs::Permissions::from_mode(0o755)).unwrap();

    let delays = Mutex::new(Vec::new());
    let work_dir = temp.path().join("sign-work");
    let error = sign_windows_exe_with_sleep(
        &fake_client,
        &test_sign_config(),
        &test_credentials(),
        &work_dir,
        &exe_path,
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap_err();

    let message = format!("{error:#}");
    assert!(
        message.contains("signing client exited with") && message.contains("401 Unauthorized"),
        "{message}"
    );
    assert!(!message.contains("after "), "{message}");
    assert_eq!(fs::read_to_string(&counter).unwrap(), "1");
    assert_eq!(delays.into_inner().unwrap().as_slice(), &[]);
}

#[cfg(unix)]
#[test]
fn sign_windows_exe_exhausts_four_attempts_and_reports_diagnostics() {
    use std::os::unix::fs::PermissionsExt as _;

    let temp = testkit::TempDir::new();
    let counter = temp.path().join("attempts");
    let exe_path = temp.path().join("installer.exe");
    fs::write(&exe_path, b"EXE-RAW").unwrap();

    let fake_client = temp.path().join("codesign-client.sh");
    fs::write(
        &fake_client,
        format!(
            "#!/bin/sh\n\
set -eu\n\
count=0\n\
if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
count=$((count + 1))\n\
printf '%s' \"$count\" > '{counter}'\n\
echo \"attempt $count: 502 Bad Gateway\" >&2\n\
exit 1\n",
            counter = counter.display(),
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_client, fs::Permissions::from_mode(0o755)).unwrap();

    let delays = Mutex::new(Vec::new());
    let work_dir = temp.path().join("sign-work");
    let error = sign_windows_exe_with_sleep(
        &fake_client,
        &test_sign_config(),
        &test_credentials(),
        &work_dir,
        &exe_path,
        &|delay| delays.lock().unwrap().push(delay),
    )
    .unwrap_err();

    let message = format!("{error:#}");
    assert!(
        message.contains("after 4 attempts") && message.contains("attempt 4: 502 Bad Gateway"),
        "{message}"
    );
    assert_eq!(fs::read_to_string(&counter).unwrap(), "4");
    let recorded = delays.into_inner().unwrap();
    assert_eq!(recorded.len(), 3);
    for (index, delay) in recorded.into_iter().enumerate() {
        assert_delay_matches_retry(delay, index);
    }
}

#[cfg(unix)]
#[test]
fn unix_uninstaller_sign_script_retries_after_503_and_cleans_stale_output() {
    use std::os::unix::fs::PermissionsExt as _;
    use std::process::Command;

    let temp = testkit::TempDir::new();
    let conf_dir = temp.path().join("conf");
    let signed_dir = conf_dir.join("_signed");
    let out_dir = temp.path().join("out");
    fs::create_dir_all(&signed_dir).unwrap();
    fs::create_dir_all(&out_dir).unwrap();

    let counter = temp.path().join("attempts");
    let fake_client = temp.path().join("codesign-client.sh");
    fs::write(
        &fake_client,
        format!(
            "#!/bin/sh\n\
set -eu\n\
signed_dir=\"\"\n\
for arg in \"$@\"; do\n\
  case \"$arg\" in\n\
    -signed-files-dir=*) signed_dir=\"${{arg#-signed-files-dir=}}\" ;;\n\
  esac\n\
  last=\"$arg\"\n\
done\n\
count=0\n\
if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
count=$((count + 1))\n\
printf '%s' \"$count\" > '{counter}'\n\
name=$(basename \"$last\")\n\
if [ \"$count\" -eq 1 ]; then\n\
  printf 'STALE' > \"$signed_dir/stale.tmp\"\n\
  printf 'PARTIAL' > \"$signed_dir/$name\"\n\
  echo 'HTTP/1.1 503 Service Unavailable' >&2\n\
  exit 1\n\
fi\n\
if [ -e \"$signed_dir/stale.tmp\" ] || [ -e \"$signed_dir/$name\" ]; then\n\
  echo '400 Bad Request: stale signed output survived retry' >&2\n\
  exit 1\n\
fi\n\
printf 'SIGNED:' > \"$signed_dir/$name\"\n\
cat \"$last\" >> \"$signed_dir/$name\"\n",
            counter = counter.display(),
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_client, fs::Permissions::from_mode(0o755)).unwrap();

    let uninstaller_copy = out_dir.join("Uninstall.exe");
    let prod_script =
        render_unix_uninstaller_sign_script(&conf_dir, &fake_client, &test_sign_config(), None, &signed_dir, &uninstaller_copy);
    assert!(prod_script.contains("for delay in 2 5 10 ''; do"), "{prod_script}");

    let fast_script = render_unix_uninstaller_sign_script_with_delays(
        &conf_dir,
        &fake_client,
        &test_sign_config(),
        None,
        &signed_dir,
        &uninstaller_copy,
        &[0, 0, 0],
    );
    let script_path = conf_dir.join("sign-uninstaller.sh");
    fs::write(&script_path, fast_script).unwrap();
    fs::set_permissions(&script_path, fs::Permissions::from_mode(0o755)).unwrap();

    let temp_uninst = temp.path().join("tmp-uninst.exe");
    fs::write(&temp_uninst, b"RAW-UNINST").unwrap();

    let output = Command::new(&script_path).arg(&temp_uninst).output().unwrap();
    assert!(
        output.status.success(),
        "sign-uninstaller.sh failed with {}: {}",
        output.status,
        String::from_utf8_lossy(&output.stderr)
    );
    assert_eq!(fs::read(&temp_uninst).unwrap(), b"SIGNED:RAW-UNINST");
    assert_eq!(fs::read(&uninstaller_copy).unwrap(), b"SIGNED:RAW-UNINST");
    assert_eq!(fs::read_to_string(&counter).unwrap(), "2");

    let leftover_logs: Vec<_> = fs::read_dir(&conf_dir)
        .unwrap()
        .filter_map(Result::ok)
        .filter(|entry| entry.path().extension().is_some_and(|ext| ext == "log"))
        .collect();
    assert!(leftover_logs.is_empty(), "leftover log files: {leftover_logs:?}");
}

#[cfg(unix)]
#[test]
fn unix_uninstaller_sign_script_fails_fast_on_401_and_prints_output() {
    use std::os::unix::fs::PermissionsExt as _;
    use std::process::Command;

    let temp = testkit::TempDir::new();
    let conf_dir = temp.path().join("conf");
    let signed_dir = conf_dir.join("_signed");
    let out_dir = temp.path().join("out");
    fs::create_dir_all(&signed_dir).unwrap();
    fs::create_dir_all(&out_dir).unwrap();

    let counter = temp.path().join("attempts");
    let fake_client = temp.path().join("codesign-client.sh");
    fs::write(
        &fake_client,
        format!(
            "#!/bin/sh\n\
set -eu\n\
count=0\n\
if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
count=$((count + 1))\n\
printf '%s' \"$count\" > '{counter}'\n\
echo 'HTTP/1.1 401 Unauthorized for /tmp/timeout.exe (build 503)' >&2\n\
exit 3\n",
            counter = counter.display(),
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_client, fs::Permissions::from_mode(0o755)).unwrap();

    let uninstaller_copy = out_dir.join("Uninstall.exe");
    let script_body = render_unix_uninstaller_sign_script_with_delays(
        &conf_dir,
        &fake_client,
        &test_sign_config(),
        None,
        &signed_dir,
        &uninstaller_copy,
        &[0, 0, 0],
    );
    let script_path = conf_dir.join("sign-uninstaller.sh");
    fs::write(&script_path, script_body).unwrap();
    fs::set_permissions(&script_path, fs::Permissions::from_mode(0o755)).unwrap();

    let temp_uninst = temp.path().join("tmp-uninst.exe");
    fs::write(&temp_uninst, b"RAW-UNINST").unwrap();

    let output = Command::new(&script_path).arg(&temp_uninst).output().unwrap();
    assert_eq!(output.status.code(), Some(3));
    assert_eq!(fs::read_to_string(&counter).unwrap(), "1");
    let stderr = String::from_utf8_lossy(&output.stderr);
    assert!(stderr.contains("401 Unauthorized"), "{stderr}");

    let leftover_logs: Vec<_> = fs::read_dir(&conf_dir)
        .unwrap()
        .filter_map(Result::ok)
        .filter(|entry| entry.path().extension().is_some_and(|ext| ext == "log"))
        .collect();
    assert!(leftover_logs.is_empty(), "leftover log files: {leftover_logs:?}");
}

#[cfg(unix)]
#[test]
fn unix_uninstaller_sign_script_exhausts_four_attempts_on_persistent_502() {
    use std::os::unix::fs::PermissionsExt as _;
    use std::process::Command;

    let temp = testkit::TempDir::new();
    let conf_dir = temp.path().join("conf");
    let signed_dir = conf_dir.join("_signed");
    let out_dir = temp.path().join("out");
    fs::create_dir_all(&signed_dir).unwrap();
    fs::create_dir_all(&out_dir).unwrap();

    let counter = temp.path().join("attempts");
    let fake_client = temp.path().join("codesign-client.sh");
    fs::write(
        &fake_client,
        format!(
            "#!/bin/sh\n\
set -eu\n\
count=0\n\
if [ -f '{counter}' ]; then count=$(cat '{counter}'); fi\n\
count=$((count + 1))\n\
printf '%s' \"$count\" > '{counter}'\n\
echo \"attempt $count: 502 Bad Gateway\" >&2\n\
exit 2\n",
            counter = counter.display(),
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_client, fs::Permissions::from_mode(0o755)).unwrap();

    let uninstaller_copy = out_dir.join("Uninstall.exe");
    let script_body = render_unix_uninstaller_sign_script_with_delays(
        &conf_dir,
        &fake_client,
        &test_sign_config(),
        None,
        &signed_dir,
        &uninstaller_copy,
        &[0, 0, 0],
    );
    let script_path = conf_dir.join("sign-uninstaller.sh");
    fs::write(&script_path, script_body).unwrap();
    fs::set_permissions(&script_path, fs::Permissions::from_mode(0o755)).unwrap();

    let temp_uninst = temp.path().join("tmp-uninst.exe");
    fs::write(&temp_uninst, b"RAW-UNINST").unwrap();

    let output = Command::new(&script_path).arg(&temp_uninst).output().unwrap();
    assert_eq!(output.status.code(), Some(2));
    assert_eq!(fs::read_to_string(&counter).unwrap(), "4");
    let stderr = String::from_utf8_lossy(&output.stderr);
    assert!(stderr.contains("attempt 4: 502 Bad Gateway"), "{stderr}");
}

#[test]
fn windows_uninstaller_sign_script_retries_four_times_with_ping_backoff() {
    let sign_config = WindowsSignConfig {
        content_type: "application/x-exe".to_owned(),
        extensions: vec![
            ("jsign_replace".to_owned(), "true".to_owned()),
            ("timestamp".to_owned(), "sha256".to_owned()),
        ],
    };
    let script = render_windows_uninstaller_sign_script(
        Path::new(r"C:\work dir\nsi-conf"),
        Path::new(r"C:\tools\codesign-client.exe"),
        &sign_config,
        Some("https://codesign.labs.jb.gg"),
        Path::new(r"C:\work dir\nsi-conf\_signed"),
        Path::new(r"C:\out dir\Uninstall.exe"),
    );

    assert!(script.starts_with("@ECHO OFF\r\nSETLOCAL\r\n"), "{script}");
    assert!(
        script.contains("MOVE /Y \"%~1\" \"C:\\work dir\\nsi-conf\\Uninstall.exe\"\r\n"),
        "{script}"
    );
    assert!(
        script.contains("IF EXIST \"C:\\work dir\\nsi-conf\\_signed\" RD /S /Q \"C:\\work dir\\nsi-conf\\_signed\"\r\n"),
        "{script}"
    );
    assert!(script.contains("MKDIR \"C:\\work dir\\nsi-conf\\_signed\"\r\n"), "{script}");
    assert!(
        script.contains(
            "\"C:\\tools\\codesign-client.exe\" -log-format=text -server-url=https://codesign.labs.jb.gg -extensions=jsign_replace=true,timestamp=sha256 -denoted-content-type=application/x-exe -signed-files-dir=\"C:\\work dir\\nsi-conf\\_signed\" \"C:\\work dir\\nsi-conf\\Uninstall.exe\"\r\n"
        ),
        "{script}"
    );
    assert!(script.contains("IF %ATTEMPT% GEQ 4 EXIT /B %SIGN_EXIT%\r\n"), "{script}");
    assert!(script.contains("IF %ATTEMPT% EQU 1 SET WAIT_PINGS=3\r\n"), "{script}");
    assert!(script.contains("IF %ATTEMPT% EQU 2 SET WAIT_PINGS=6\r\n"), "{script}");
    assert!(script.contains("IF %ATTEMPT% EQU 3 SET WAIT_PINGS=11\r\n"), "{script}");
    assert!(
        script.contains("IF %WAIT_PINGS% GTR 0 ping -n %WAIT_PINGS% 127.0.0.1 >nul\r\n"),
        "{script}"
    );
    assert!(!script.to_ascii_lowercase().contains("timeout /t"), "{script}");
    assert!(
        script.contains("COPY /B /Y \"C:\\work dir\\nsi-conf\\_signed\\Uninstall.exe\" \"C:\\out dir\\Uninstall.exe\"\r\n"),
        "{script}"
    );
    assert!(
        script.contains("MOVE /Y \"C:\\work dir\\nsi-conf\\_signed\\Uninstall.exe\" \"%~1\"\r\n"),
        "{script}"
    );
}
