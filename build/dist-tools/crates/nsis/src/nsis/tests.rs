// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::{Path, PathBuf};

use appinfo::ApplicationInfo;
use codesign::{ClientOptions, WindowsSignOptions};
use ziparchive::{DirectoryZipOptions, write_directory_zip};

use super::{
    ConfigNsiParams, NsisInput, ResolvedAppMeta, WindowsArch, amend_version_number, check_build_number, check_nsis_zip, collect_nsis_files,
    escape_nsis_oname, format_uninstaller_copy_cmd, format_uninstaller_sign_cmd, generate_nsis_file_lists, render_config_nsi,
    stage_placeholder_installer_list,
};
use crate::nsis_reader::NsisCompression;
use crate::nsis_reader::tests::write_synthetic_nsis_exe;
use crate::nsis_repack::encode_placeholder;

const PINNED_MTIME: u64 = 1_700_000_000;

fn write_win_files(dir: &Path, files: &[(&str, &[u8])]) -> Vec<(String, PathBuf)> {
    let mut entries = Vec::with_capacity(files.len());
    for &(rel, bytes) in files {
        let dest = dir.join(rel);
        fs::create_dir_all(dest.parent().unwrap()).unwrap();
        fs::write(&dest, bytes).unwrap();
        entries.push((rel.to_owned(), dest));
    }
    entries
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
    let loaded = ApplicationInfo::load(&app_info_path, &[], None, i64::try_from(PINNED_MTIME).unwrap()).unwrap();
    let app = ResolvedAppMeta {
        short_company_name: loaded.short_company_name,
        full_product_name: loaded.full_product_name,
        major_version: loaded.major_version,
        minor_version: loaded.minor_version,
        version: loaded.version,
        is_eap: loaded.is_eap,
    };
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
fn check_nsis_zip_detects_matches_and_differences() {
    let temp = testkit::TempDir::new();
    let export = temp.path().join("export");
    let files: &[(&str, &[u8])] = &[
        ("bin/goland64.exe", b"launcher-bytes"),
        ("lib/app.jar", b"jar-payload-0123456789"),
        (
            "product-info.json",
            br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#,
        ),
    ];
    write_win_files(&export, files);
    let zip = temp.path().join("goland.win.zip");
    write_directory_zip(&DirectoryZipOptions {
        dirs: &[export],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &zip,
    })
    .unwrap();

    let exe = temp.path().join("goland.exe");
    let matching: &[(&str, &[u8])] = &[
        ("bin/goland64.exe", b"launcher-bytes"),
        ("lib/app.jar", b"jar-payload-0123456789"),
        (
            "product-info.json",
            br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#,
        ),
    ];
    write_synthetic_nsis_exe(&exe, matching, NsisCompression::Zlib, false, 4096);
    assert_eq!(check_nsis_zip(&exe, &zip).unwrap(), 3);

    // Extra file in EXE fails.
    let with_extra: &[(&str, &[u8])] = &[
        ("bin/goland64.exe", b"launcher-bytes"),
        ("lib/app.jar", b"jar-payload-0123456789"),
        (
            "product-info.json",
            br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#,
        ),
        ("extra.txt", b"unexpected"),
    ];
    write_synthetic_nsis_exe(&exe, with_extra, NsisCompression::Zlib, false, 0);
    let err = check_nsis_zip(&exe, &zip).unwrap_err();
    assert!(err.to_string().contains("Files present only in EXE:\n  extra.txt"));

    // Modified file (including +1 extra byte in NSIS) fails.
    let with_modified: &[(&str, &[u8])] = &[
        ("bin/goland64.exe", b"launcher-bytes"),
        ("lib/app.jar", b"jar-payload-0123456789!"),
        (
            "product-info.json",
            br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#,
        ),
    ];
    write_synthetic_nsis_exe(&exe, with_modified, NsisCompression::Zlib, false, 0);
    let err = check_nsis_zip(&exe, &zip).unwrap_err();
    assert!(err.to_string().contains("Files with different content:\n  lib/app.jar"));

    // Missing file fails.
    let with_missing: &[(&str, &[u8])] = &[
        ("bin/goland64.exe", b"launcher-bytes"),
        (
            "product-info.json",
            br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#,
        ),
    ];
    write_synthetic_nsis_exe(&exe, with_missing, NsisCompression::Zlib, false, 0);
    let err = check_nsis_zip(&exe, &zip).unwrap_err();
    assert!(err.to_string().contains("Files present only in ZIP:\n  lib/app.jar"));

    // Real makensis LZMA installer matches matching ZIP archive.
    let lzma_export = temp.path().join("lzma-export");
    let hello_bytes = b"Hello NSIS world!\n".repeat(10);
    let nested_bytes: Vec<u8> = (0u8..=255).cycle().take(1024).collect();
    write_win_files(
        &lzma_export,
        &[
            ("hello.txt", &hello_bytes),
            ("empty.bin", b""),
            ("sub/$dir/nested.dat", &nested_bytes),
            ("product-info.json", br#"{"launch":[]}"#),
        ],
    );
    // Verify mismatch reporting on the real LZMA fixture too.
    let lzma_zip = temp.path().join("lzma.win.zip");
    write_directory_zip(&DirectoryZipOptions {
        dirs: &[lzma_export],
        root: "",
        mtime: PINNED_MTIME,
        compression_level: 6,
        out: &lzma_zip,
    })
    .unwrap();
    let fixture = testkit::testdata_dir().join("sample_nsis_lzma.exe");
    let err = check_nsis_zip(&fixture, &lzma_zip).unwrap_err();
    assert!(err.to_string().contains("Files present only in ZIP:\n  product-info.json"));
    assert!(!err.to_string().contains("Files with different content:"));
    assert!(!err.to_string().contains("Files present only in EXE:"));
}

#[cfg(unix)]
#[test]
fn build_nsis_installer_invokes_fake_makensis_and_signs_outputs() {
    use std::fs::File;
    use std::io::Read as _;
    use std::os::unix::fs::PermissionsExt as _;

    use super::{NsisAppInfo, NsisBuildNumber, NsisOptions, NsisSigning, NsisSigningMode, build_nsis_installer_with_self_exe};
    use crate::nsis_reader::NsisArchive;

    let temp = testkit::TempDir::new();
    let export = temp.path().join("export");
    let launcher_bytes = b"launcher-payload-".repeat(80);
    let product_info_bytes = br#"{"dataDirectoryName":"GoLand2027.1","launch":[{"launcherPath":"bin/goland64.exe"}]}"#;
    let file_list = write_win_files(
        &export,
        &[("bin/goland64.exe", &launcher_bytes), ("product-info.json", product_info_bytes)],
    );
    let product_info_path = export.join("product-info.json");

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

    let fake_self = temp.path().join("fake-linux-archive.sh");
    fs::write(
        &fake_self,
        r#"#!/bin/sh
set -eu
[ "$1" = "sign-uninstaller" ]
shift
target=""
copy_out=""
work_dir=""
client=""
opts=""
creds=""
for arg in "$@"; do
  case "$arg" in
    --target=*) target="${arg#--target=}" ;;
    --copy-out=*) copy_out="${arg#--copy-out=}" ;;
    --work-dir=*) work_dir="${arg#--work-dir=}" ;;
    --sign-client=*) client="${arg#--sign-client=}" ;;
    --sign-options=*) opts="${arg#--sign-options=}" ;;
    --sign-credentials=*) creds="${arg#--sign-credentials=}" ;;
    *) echo "unexpected arg: $arg" >&2; exit 1 ;;
  esac
done
[ -n "$target" ] && [ -n "$copy_out" ] && [ -n "$work_dir" ] && [ -n "$client" ] && [ -f "$opts" ] && [ -f "$creds" ]
mkdir -p "$work_dir/signed"
mv -f "$target" "$work_dir/Uninstall.exe"
# Load credentials from file since makensis must not receive secrets in its env.
while IFS='=' read -r k v; do
  case "$k" in
    SERVICE_ACCOUNT_NAME) export SERVICE_ACCOUNT_NAME="$v" ;;
    SERVICE_ACCOUNT_TOKEN) export SERVICE_ACCOUNT_TOKEN="$v" ;;
  esac
done < "$creds"
"$client" "-signed-files-dir=$work_dir/signed" "$work_dir/Uninstall.exe"
cp -f "$work_dir/signed/Uninstall.exe" "$copy_out"
mv -f "$work_dir/signed/Uninstall.exe" "$target"
"#,
    )
    .unwrap();
    fs::set_permissions(&fake_self, fs::Permissions::from_mode(0o755)).unwrap();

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
    let fake_exe_template = temp.path().join("fake-makensis-output.exe");
    let ph0 = encode_placeholder(0);
    let ph1 = encode_placeholder(1);
    write_synthetic_nsis_exe(
        &fake_exe_template,
        &[
            // Directory "" comes before "bin" in BTreeMap order, so product-info.json is placeholder 0 and bin/goland64.exe is 1.
            ("product-info.json", &ph0),
            ("bin/goland64.exe", &ph1),
        ],
        NsisCompression::Uncompressed,
        false,
        0,
    );

    let fake_makensis = nsis_dir.join("Bin").join(format!("makensis-{os}-{arch}"));
    fs::write(
        &fake_makensis,
        format!(
            r#"#!/bin/sh
set -eu
if env | grep -Eq '^(SERVICE_ACCOUNT_NAME=test-user|SERVICE_ACCOUNT_TOKEN=test-secret)$'; then
  echo "secrets leaked into makensis env" >&2
  exit 1
fi
out_dir=""
out_file=""
script=""
for arg in "$@"; do
  case "$arg" in
    -DOUT_DIR=*) out_dir="${{arg#-DOUT_DIR=}}" ;;
    -DOUT_FILE=*) out_file="${{arg#-DOUT_FILE=}}" ;;
    *.nsi) script="$arg" ;;
  esac
done
conf_dir="$(dirname "$script")"
grep -q '${{IMAGES_LOCATION}}/' "$script"
grep -q '; overridden' "$conf_dir/customInstallActions.nsi"
grep -q '!define INSTALLER_ARCH 34404' "$conf_dir/config.nsi"
grep -q '^SetDatablockOptimize off$' "$conf_dir/config.nsi"
grep -q '^SetCompress off$' "$conf_dir/idea_win.nsh"
grep -q '^SetCompress auto$' "$conf_dir/idea_win.nsh"
[ ! -e "$conf_dir/sign-uninstaller.sh" ]
[ ! -e "$conf_dir/sign-uninstaller.cmd" ]
uninst_cmd="$(sed -n 's/^!uninstfinalize "\(.*\)"$/\1/p' "$conf_dir/config.nsi")"
tmp_uninst="$conf_dir/temp-uninst.exe"
printf 'UNINST-RAW' > "$tmp_uninst"
run_cmd="$(printf '%s' "$uninst_cmd" | sed "s|%1|$tmp_uninst|g")"
sh -c "$run_cmd"
cp -f '{}' "$out_dir/$out_file.exe"
"#,
            fake_exe_template.display()
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_makensis, fs::Permissions::from_mode(0o755)).unwrap();

    let out_exe = temp.path().join("result/goland.exe");
    let out_uninst = temp.path().join("result/Uninstall-GO-amd64.exe");
    let exe_signed_list = temp.path().join("result/exe.signed.txt");
    let uninst_signed_list = temp.path().join("result/uninst.signed.txt");

    build_nsis_installer_with_self_exe(
        &NsisOptions {
            input: NsisInput::FileList {
                files: &file_list,
                product_info: Some(&product_info_path),
            },
            nsis_dir: &nsis_dir,
            nsis_conf_dir: &nsis_conf_dir,
            community_dir: None,
            images: &[images_dir],
            custom_nsi_files: &[custom_nsi],
            app_info: NsisAppInfo::XmlFile(&app_info),
            build_number: NsisBuildNumber::File(&build_number),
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
            log_dir: None,
            out: &out_exe,
            uninstaller_out: Some(&out_uninst),
            signing: Some(NsisSigningMode::Full(NsisSigning {
                client: &fake_signer,
                options: &sign_options,
                credentials: &credentials,
                signed_files_out: Some(&exe_signed_list),
                uninstaller_signed_files_out: Some(&uninst_signed_list),
            })),
        },
        &fake_self,
    )
    .unwrap();

    assert_eq!(fs::read(&out_uninst).unwrap(), b"SIGNED:UNINST-RAW");
    let signed_exe_bytes = fs::read(&out_exe).unwrap();
    let repacked_exe_bytes = signed_exe_bytes.strip_prefix(b"SIGNED:").expect("expected fake signer prefix");
    let repacked_copy = temp.path().join("repacked-stripped.exe");
    fs::write(&repacked_copy, repacked_exe_bytes).unwrap();
    let archive = NsisArchive::open(&repacked_copy).unwrap();
    let names: Vec<&str> = archive.files().iter().map(|entry| entry.path.as_str()).collect();
    assert_eq!(names, ["bin/goland64.exe", "product-info.json"]);
    let mut handle = File::open(&repacked_copy).unwrap();
    for (expected_path, expected_bytes) in [
        ("bin/goland64.exe", launcher_bytes.as_slice()),
        ("product-info.json", product_info_bytes.as_slice()),
    ] {
        let entry = archive.files().iter().find(|item| item.path == expected_path).unwrap();
        let mut actual = Vec::new();
        archive
            .open_entry_reader(&mut handle, entry, expected_bytes.len() as u64)
            .unwrap()
            .read_to_end(&mut actual)
            .unwrap();
        assert_eq!(actual, expected_bytes, "mismatch for {expected_path}");
    }
    assert_eq!(fs::read_to_string(&exe_signed_list).unwrap(), "goland.exe\n");
    assert_eq!(fs::read_to_string(&uninst_signed_list).unwrap(), "Uninstall-GO-amd64.exe\n");
}

#[test]
fn stage_placeholder_installer_list_computes_add_size_and_bypasses_empty_files() {
    let temp = testkit::TempDir::new();
    let files_dir = temp.path().join("files");
    fs::create_dir_all(&files_dir).unwrap();

    let specs = [("a.txt", 0usize), ("b.txt", 1), ("c.txt", 1024), ("d.txt", 1025)];
    let mut file_list = Vec::new();
    for (name, len) in specs {
        let path = files_dir.join(name);
        fs::write(&path, vec![b'x'; len]).unwrap();
        file_list.push((name.to_owned(), path));
    }

    let placeholders_dir = temp.path().join("placeholders");
    fs::create_dir_all(&placeholders_dir).unwrap();
    let (installer, replacements) = stage_placeholder_installer_list(&file_list, &placeholders_dir).unwrap();

    // 0 -> bypassed (0 KiB), 1 -> 0 KiB, 1024 -> 0 KiB, 1025 -> 1 KiB => summed AddSize 1.
    assert!(installer.starts_with("SetCompress off\nAddSize 1\n"), "installer:\n{installer}");
    assert!(installer.ends_with("\nSetCompress auto\n"), "installer:\n{installer}");
    assert_eq!(replacements.len(), 3);
    assert_eq!(replacements[0], files_dir.join("b.txt"));
    assert_eq!(replacements[1], files_dir.join("c.txt"));
    assert_eq!(replacements[2], files_dir.join("d.txt"));

    // 0-byte file bypasses placeholder staging and uses its real path directly.
    assert!(installer.contains(&format!("File \"{}\"\n", files_dir.join("a.txt").display())));
    assert!(!installer.contains("/oname=a.txt"));

    for (index, name) in ["b.txt", "c.txt", "d.txt"].into_iter().enumerate() {
        let placeholder_path = placeholders_dir.join("b0").join(format!("p{index}"));
        assert!(
            installer.contains(&format!("File \"/oname={name}\" \"{}\"\n", placeholder_path.display())),
            "missing placeholder command for {name} in:\n{installer}"
        );
        assert_eq!(fs::read(&placeholder_path).unwrap(), encode_placeholder(index));
    }

    // When all non-empty files are <= 1024 bytes, extra_size_kb is 0 and AddSize is omitted.
    let small_placeholders = temp.path().join("placeholders-small");
    fs::create_dir_all(&small_placeholders).unwrap();
    let (small_installer, small_replacements) = stage_placeholder_installer_list(&file_list[..3], &small_placeholders).unwrap();
    assert_eq!(small_replacements.len(), 2);
    assert!(!small_installer.contains("AddSize"), "installer:\n{small_installer}");
}

#[test]
fn stage_placeholder_installer_list_escapes_oname_and_splits_buckets() {
    assert_eq!(escape_nsis_oname("plain.txt"), "plain.txt");
    assert_eq!(escape_nsis_oname(r#"cost$100"quote".txt"#), r#"cost$$100$\"quote$\".txt"#);

    let temp = testkit::TempDir::new();
    let files_dir = temp.path().join("files");
    fs::create_dir_all(&files_dir).unwrap();

    let mut file_list = Vec::new();
    for i in 0..10usize {
        let src = files_dir.join(format!("src_{i}.bin"));
        fs::write(&src, vec![b'a'; 2048]).unwrap();
        let rel = if i == 0 {
            "sub/item$0\"q\".bin".to_owned()
        } else {
            format!("sub/item_{i:02}.bin")
        };
        file_list.push((rel, src));
    }

    let placeholders_dir = temp.path().join("placeholders");
    fs::create_dir_all(&placeholders_dir).unwrap();
    let (installer, replacements) = stage_placeholder_installer_list(&file_list, &placeholders_dir).unwrap();

    assert_eq!(replacements.len(), 10);
    // Each 2048-byte file adds 2048/1024 - 1 = 1 KiB => 10 KiB total.
    assert!(installer.starts_with("SetCompress off\nAddSize 10\n"), "installer:\n{installer}");
    assert!(
        installer.contains(r#"File "/oname=item$$0$\"q$\".bin""#),
        "missing escaped /oname in:\n{installer}"
    );

    assert!(placeholders_dir.join("b0").is_dir());
    assert!(placeholders_dir.join("b1").is_dir());
    assert!(!placeholders_dir.join("b2").exists());
    for index in 0..10usize {
        let bucket = index / 8;
        let placeholder_path = placeholders_dir.join(format!("b{bucket}")).join(format!("p{index}"));
        let bytes = fs::read(&placeholder_path).unwrap();
        assert_eq!(bytes.len(), 24);
        assert_eq!(bytes, encode_placeholder(index));
    }
}

#[test]
fn uninstfinalize_command_invokes_sign_uninstaller_with_windows_cmd_quotes_and_unix_posix_quotes() {
    let win_cmd = format_uninstaller_sign_cmd(
        Path::new(r"C:\tools dir\linux-archive.exe"),
        Path::new(r"C:\out dir\Uninstall.exe"),
        Path::new(r"C:\work dir\sign-uninstaller\"),
        Path::new(r"C:\tools\codesign-client.exe"),
        &WindowsSignOptions::File(Path::new(r"C:\cfg\sign-options.txt")),
        Some(Path::new(r"C:\cfg\creds.txt")),
        true,
    );
    assert_eq!(
        win_cmd,
        r#"$\"$\"C:\tools dir\linux-archive.exe$\" sign-uninstaller $\"--target=%1$\" $\"--copy-out=C:\out dir\Uninstall.exe$\" $\"--work-dir=C:\work dir\sign-uninstaller\\$\" $\"--sign-client=C:\tools\codesign-client.exe$\" $\"--sign-options=C:\cfg\sign-options.txt$\" $\"--sign-credentials=C:\cfg\creds.txt$\"$\""#,
    );

    let unix_cmd = format_uninstaller_sign_cmd(
        Path::new("/tmp/it's $dir/linux-archive"),
        Path::new("/tmp/o'ut $dir/Uninstall.exe"),
        Path::new("/tmp/work dir/sign-uninstaller"),
        Path::new("/tmp/client 'bin'/codesign-client"),
        &WindowsSignOptions::File(Path::new("/tmp/cfg/sign-options.txt")),
        Some(Path::new("/tmp/cfg/creds.txt")),
        false,
    );
    assert_eq!(
        unix_cmd,
        "'/tmp/it'\\''s $dir/linux-archive' 'sign-uninstaller' '--target=%1' '--copy-out=/tmp/o'\\''ut $dir/Uninstall.exe' '--work-dir=/tmp/work dir/sign-uninstaller' '--sign-client=/tmp/client '\\''bin'\\''/codesign-client' '--sign-options=/tmp/cfg/sign-options.txt' '--sign-credentials=/tmp/cfg/creds.txt'",
    );

    let inline_cmd = format_uninstaller_sign_cmd(
        Path::new("/tmp/dist-installer"),
        Path::new("/tmp/Uninstall.exe"),
        Path::new("/tmp/work"),
        Path::new("/tmp/client"),
        &WindowsSignOptions::Inline(ClientOptions {
            content_type: "application/x-exe".to_owned(),
            extensions: vec![("jsign_replace".to_owned(), "true".to_owned())],
        }),
        None,
        false,
    );
    assert_eq!(
        inline_cmd,
        "'/tmp/dist-installer' 'sign-uninstaller' '--target=%1' '--copy-out=/tmp/Uninstall.exe' '--work-dir=/tmp/work' '--sign-client=/tmp/client' '--content-type=application/x-exe' '--extension=jsign_replace=true'",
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
fn unix_uninstfinalize_sign_uninstaller_command_preserves_special_characters_through_shell() {
    use std::os::unix::fs::PermissionsExt as _;
    use std::process::Command;

    let temp = testkit::TempDir::new();
    let tricky_dir = temp.path().join("dir with $VAR `id` 'quote'");
    fs::create_dir_all(&tricky_dir).unwrap();

    let args_log = temp.path().join("args.log");
    let fake_tool = tricky_dir.join("linux-archive 'bin' $X");
    fs::write(
        &fake_tool,
        format!("#!/bin/sh\nset -eu\nprintf '%s\\n' \"$@\" > '{}'\n", args_log.display()),
    )
    .unwrap();
    fs::set_permissions(&fake_tool, fs::Permissions::from_mode(0o755)).unwrap();

    let copy_out = tricky_dir.join("Uninstall 'GO'.exe");
    let work_dir = tricky_dir.join("work $1");
    let client = tricky_dir.join("codesign-client");
    let options = tricky_dir.join("sign-options.txt");
    let credentials = tricky_dir.join("creds.txt");

    let raw_cmd = format_uninstaller_sign_cmd(
        &fake_tool,
        &copy_out,
        &work_dir,
        &client,
        &WindowsSignOptions::File(&options),
        Some(&credentials),
        false,
    );
    let target = temp.path().join("tmp uninst $1.exe");
    let resolved_cmd = raw_cmd.replace("%1", &target.display().to_string());

    let status = Command::new("/bin/sh").args(["-c", &resolved_cmd]).status().unwrap();
    assert!(status.success(), "shell command failed with {status}");

    let recorded = fs::read_to_string(&args_log).unwrap();
    let lines: Vec<&str> = recorded.lines().collect();
    assert_eq!(
        lines,
        vec![
            "sign-uninstaller",
            &format!("--target={}", target.display()),
            &format!("--copy-out={}", copy_out.display()),
            &format!("--work-dir={}", work_dir.display()),
            &format!("--sign-client={}", client.display()),
            &format!("--sign-options={}", options.display()),
            &format!("--sign-credentials={}", credentials.display()),
        ]
    );
}

#[test]
fn multi_directory_input_orders_deterministically_and_later_dir_overrides_earlier() {
    let temp = testkit::TempDir::new();
    let dir_a = temp.path().join("a");
    let dir_b = temp.path().join("b");
    fs::create_dir_all(dir_a.join("bin")).unwrap();
    fs::create_dir_all(dir_b.join("bin")).unwrap();
    fs::write(dir_a.join("bin/idea64.exe"), b"old").unwrap();
    fs::write(dir_a.join("README.txt"), b"readme").unwrap();
    fs::write(dir_a.join(".DS_Store"), b"junk").unwrap();
    fs::write(dir_b.join("bin/idea64.exe"), b"new").unwrap();
    fs::write(dir_b.join("product-info.json"), br#"{"dataDirectoryName":"IdeaIC2027.1"}"#).unwrap();

    let collected = collect_nsis_files(&NsisInput::Directories(&[dir_a, dir_b.clone()]), &[]).unwrap();
    let rels: Vec<&str> = collected.files.iter().map(|(rel, _)| rel.as_str()).collect();
    assert_eq!(rels, vec!["README.txt", "bin/idea64.exe", "product-info.json"]);
    assert_eq!(collected.files[1].1, std::path::absolute(dir_b.join("bin/idea64.exe")).unwrap());
    assert_eq!(
        collected.product_info,
        Some(std::path::absolute(dir_b.join("product-info.json")).unwrap())
    );
}

#[cfg(unix)]
#[test]
fn build_nsis_installer_enables_parallel_repack_for_nsisbi_dir() {
    use std::os::unix::fs::PermissionsExt as _;

    use super::{NsisAppInfo, NsisBuildNumber, NsisOptions, build_nsis_installer_with_self_exe};
    use crate::nsis_reader::NsisArchive;

    let temp = testkit::TempDir::new();
    let dist_dir = temp.path().join("dist");
    let file_list = write_win_files(&dist_dir, &[("empty.bin", b"")]);

    let nsis_conf_dir = temp.path().join("conf");
    fs::create_dir_all(&nsis_conf_dir).unwrap();
    fs::write(nsis_conf_dir.join("idea.nsi"), "!include \"config.nsi\"\n").unwrap();

    let images_dir = temp.path().join("images");
    fs::create_dir_all(&images_dir).unwrap();
    for img in ["install.ico", "uninstall.ico", "logo.bmp", "headerlogo.bmp"] {
        fs::write(images_dir.join(img), img.as_bytes()).unwrap();
    }

    // Create an NSISBI-shaped directory (`Stubs/lzma-amd64-unicode`) and verify parallel repack is still enabled.
    let nsis_dir = temp.path().join("nsisbi");
    fs::create_dir_all(nsis_dir.join("Bin")).unwrap();
    fs::create_dir_all(nsis_dir.join("Stubs")).unwrap();
    fs::write(nsis_dir.join("Stubs/lzma-amd64-unicode"), b"nsisbi-stub").unwrap();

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
    let fixture = std::path::absolute(testkit::testdata_dir().join("sample_nsisbi_lzma.exe")).unwrap();
    let fake_makensis = nsis_dir.join("Bin").join(format!("makensis-{os}-{arch}"));
    fs::write(
        &fake_makensis,
        format!(
            r#"#!/bin/sh
set -eu
out_dir=""
out_file=""
script=""
for arg in "$@"; do
  case "$arg" in
    -DOUT_DIR=*) out_dir="${{arg#-DOUT_DIR=}}" ;;
    -DOUT_FILE=*) out_file="${{arg#-DOUT_FILE=}}" ;;
    *.nsi) script="$arg" ;;
  esac
done
conf_dir="$(dirname "$script")"
grep -q '^SetDatablockOptimize off$' "$conf_dir/config.nsi"
grep -q '^SetCompress off$' "$conf_dir/idea_win.nsh"
grep -q '^SetCompress auto$' "$conf_dir/idea_win.nsh"
cp -f '{}' "$out_dir/$out_file.exe"
"#,
            fixture.display()
        ),
    )
    .unwrap();
    fs::set_permissions(&fake_makensis, fs::Permissions::from_mode(0o755)).unwrap();

    let out_exe = temp.path().join("result/rider.exe");
    build_nsis_installer_with_self_exe(
        &NsisOptions {
            input: NsisInput::FileList {
                files: &file_list,
                product_info: None,
            },
            nsis_dir: &nsis_dir,
            nsis_conf_dir: &nsis_conf_dir,
            community_dir: None,
            images: &[images_dir],
            custom_nsi_files: &[],
            app_info: NsisAppInfo::Explicit {
                short_company_name: "JetBrains",
                full_product_name: "Rider",
                major_version: "2027",
                minor_version: "1",
                version: "2027.1",
                is_eap: false,
            },
            build_number: NsisBuildNumber::Value("271.5655"),
            mtime: PINNED_MTIME,
            arch: WindowsArch::X64,
            base_file_name: "rider",
            product_code: "RD",
            associate_ipr: false,
            file_associations: &[],
            full_name_override: None,
            alternative_full_name: None,
            uninstall_feedback_url: None,
            install_dir_name_override: None,
            system_selector_override: Some("Rider2027.1"),
            excluded_runtime_paths: &[],
            log_dir: None,
            out: &out_exe,
            uninstaller_out: None,
            signing: None,
        },
        Path::new("/bin/true"),
    )
    .unwrap();

    let archive = NsisArchive::open(&out_exe).unwrap();
    let names: Vec<&str> = archive.files().iter().map(|entry| entry.path.as_str()).collect();
    assert_eq!(names, ["empty.bin", "hello.txt", "raw.bin", "sub/$dir/nested.dat"]);
}
