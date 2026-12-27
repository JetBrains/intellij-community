// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The selection of signing candidates of an installer home, signing, certificate check, and overlay
//! materialization through `run`.

use std::fs::{self, File};
#[cfg(unix)]
use std::io::Read as _;
use std::io::Write as _;
use std::path::Path;

use testkit::TempDir;
use testkit::native::{MH_DYLIB, MH_EXECUTE, MH_OBJECT, MachOSignature, mac_signature, mach_o, pe, powershell_script, windows_signature};
#[cfg(unix)]
use zip::ZipArchive;
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use crate::run;
#[cfg(unix)]
use crate::test_support::{fake_client, options_text};

fn write(path: &Path, data: &[u8]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    fs::write(path, data).unwrap();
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

fn entries(zip: &Path) -> Vec<(String, Vec<u8>)> {
    let jar = jarpack::Jar::open(zip).unwrap();
    jar.entries()
        .map(|entry| (entry.name.to_owned(), jar.data(&entry).unwrap().into_owned()))
        .collect()
}

fn content_name(data: &[u8], name: &str) -> String {
    use sha2::Digest as _;
    use std::fmt::Write as _;
    let hex = sha2::Sha256::digest(data).iter().fold(String::with_capacity(64), |mut text, byte| {
        let _ = write!(text, "{byte:02x}");
        text
    });
    format!("{hex}/{name}")
}

#[test]
fn home_selection_splits_bin_and_stable_buckets_and_selects_unsigned_jar_entries() {
    let dir = TempDir::new();
    let home = dir.path().join("home");

    let launcher_exe = pe(None);
    let mac_launcher = mach_o(MH_EXECUTE, &MachOSignature::CmsWithoutHardenedRuntime(&mac_signature()));
    let defender_ps1 = powershell_script("Write-Host defend\n", None);
    let dlv_exe = {
        let mut bytes = pe(None);
        bytes.extend(b"dlv");
        bytes
    };
    let air_dll = {
        let mut bytes = pe(None);
        bytes.extend(b"air");
        bytes
    };
    let jar_dll = {
        let mut bytes = pe(None);
        bytes.extend(b"jansi");
        bytes
    };
    let mac_helper = mach_o(MH_EXECUTE, &MachOSignature::AdHoc);

    // Unsigned bin/ and MacOS/ files -> bin bucket.
    write(&home.join("bin/goland64.exe"), &launcher_exe);
    write(&home.join("bin/defender-exclusions.ps1"), &defender_ps1);
    write(&home.join("MacOS/goland"), &mac_launcher);

    // Already signed bin/ files -> skipped.
    write(&home.join("bin/signed.exe"), &pe(Some(&windows_signature())));
    write(
        &home.join("bin/signed.ps1"),
        &powershell_script("Write-Host ok\n", Some(&windows_signature())),
    );

    // Unsigned loose plugin / jbr files and unsigned jar entries -> stable bucket (deduplicated by content hash).
    write(&home.join("plugins/go/lib/dlv/windows/dlv.exe"), &dlv_exe);
    write(&home.join("plugins/air/bin/air_ide.dll"), &air_dll);
    write(&home.join("plugins/air/bin/helper"), &mac_helper);
    write(&home.join("jbr/bin/helper"), &mac_helper);
    write_jar(
        &home.join("lib/app.jar"),
        &[
            ("org/App.class", &mach_o(MH_DYLIB, &MachOSignature::AdHoc)),
            ("win/jansi.dll", &jar_dll),
            ("win/signed.dll", &pe(Some(&windows_signature()))),
        ],
    );

    // Already signed / non-signable / non-bin ps1 -> skipped.
    write(
        &home.join("jbr/lib/libjli.dylib"),
        &mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature())),
    );
    write(
        &home.join("jbr/bin/java"),
        &mach_o(MH_EXECUTE, &MachOSignature::Cms(&mac_signature())),
    );
    write(&home.join("plugins/go/lib/obj.o"), &mach_o(MH_OBJECT, &MachOSignature::None));
    write(&home.join("plugins/python/Activate.ps1"), b"Write-Host venv\n");
    write(&home.join("plugins/go/lib/Foo.class"), &mach_o(MH_DYLIB, &MachOSignature::AdHoc));
    write_jar(&home.join("lib/signed.jar"), &[("win/ok.dll", &pe(Some(&windows_signature())))]);

    #[cfg(unix)]
    {
        std::os::unix::fs::symlink(home.join("plugins/air/bin/helper"), home.join("plugins/air/bin/helper-link")).unwrap();
    }

    testkit::run_tool(
        run,
        &[
            format!("--home={}", home.display()),
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--bin-candidates={}", dir.join("bin.zip")),
            format!("--bin-candidate-index={}", dir.join("bin.tsv")),
        ],
    )
    .assert_success();

    let helper_key = content_name(&mac_helper, "helper");
    let air_key = content_name(&air_dll, "air_ide.dll");
    let dlv_key = content_name(&dlv_exe, "dlv.exe");
    let jar_dll_key = content_name(&jar_dll, "jansi.dll");
    assert_eq!(
        fs::read_to_string(dir.path().join("stable.tsv")).unwrap(),
        format!(
            "jbr/bin/helper\t{helper_key}\n\
             lib/app.jar!/win/jansi.dll\t{jar_dll_key}\n\
             plugins/air/bin/air_ide.dll\t{air_key}\n\
             plugins/air/bin/helper\t{helper_key}\n\
             plugins/go/lib/dlv/windows/dlv.exe\t{dlv_key}\n"
        )
    );
    let mut expected_stable = vec![
        (helper_key, mac_helper),
        (air_key, air_dll),
        (dlv_key, dlv_exe),
        (jar_dll_key, jar_dll),
    ];
    expected_stable.sort();
    assert_eq!(entries(&dir.path().join("stable.zip")), expected_stable);

    let mac_key = content_name(&mac_launcher, "goland");
    let ps1_key = content_name(&defender_ps1, "defender-exclusions.ps1");
    let exe_key = content_name(&launcher_exe, "goland64.exe");
    assert_eq!(
        fs::read_to_string(dir.path().join("bin.tsv")).unwrap(),
        format!(
            "MacOS/goland\t{mac_key}\n\
             bin/defender-exclusions.ps1\t{ps1_key}\n\
             bin/goland64.exe\t{exe_key}\n"
        )
    );
    let mut expected_bin = vec![(mac_key, mac_launcher), (ps1_key, defender_ps1), (exe_key, launcher_exe)];
    expected_bin.sort();
    assert_eq!(entries(&dir.path().join("bin.zip")), expected_bin);
}

/// The Apple notarization opens a Python egg, and it refuses each unsigned library in it.
#[test]
fn home_selection_selects_the_unsigned_native_entries_of_an_egg() {
    let dir = TempDir::new();
    let home = dir.path().join("home");
    let library = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    write_jar(
        &home.join("plugins/python/debugger-eggs-output/pydevd-pycharm.egg"),
        &[
            ("pydevd.py", b"import sys\n"),
            ("_pydevd_bundle/cython.cpython-39-darwin.so", &library),
            (
                "pydevd_attach_to_process/attach.dylib",
                &mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature())),
            ),
        ],
    );

    testkit::run_tool(
        run,
        &[
            format!("--home={}", home.display()),
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--bin-candidates={}", dir.join("bin.zip")),
            format!("--bin-candidate-index={}", dir.join("bin.tsv")),
        ],
    )
    .assert_success();

    let candidate = content_name(&library, "cython.cpython-39-darwin.so");
    assert_eq!(
        fs::read_to_string(dir.path().join("stable.tsv")).unwrap(),
        format!("plugins/python/debugger-eggs-output/pydevd-pycharm.egg!/_pydevd_bundle/cython.cpython-39-darwin.so\t{candidate}\n")
    );
    assert_eq!(entries(&dir.path().join("stable.zip")), vec![(candidate, library)]);
}

/// A Windows signature in a signed framework breaks the seal of the framework, so only its Mach-O binaries are candidates.
#[test]
fn home_selection_skips_the_windows_files_of_a_framework() {
    let dir = TempDir::new();
    let home = dir.path().join("home");
    let script = powershell_script("Write-Host ok\n", None);
    let binary = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    for root in ["bin/lldb/mac/aarch64", "plugins/python"] {
        let framework = home.join(root).join("Python.framework");
        write(&framework.join("lib/python3.12/venv/scripts/common/Activate.ps1"), &script);
        write(&framework.join("lib/t64.exe"), &pe(None));
        write(&framework.join("lib/tool.dll"), &pe(None));
        write(&framework.join("Python"), &binary);
    }
    write(&home.join("bin/defender-exclusions.ps1"), &script);

    testkit::run_tool(
        run,
        &[
            format!("--home={}", home.display()),
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--bin-candidates={}", dir.join("bin.zip")),
            format!("--bin-candidate-index={}", dir.join("bin.tsv")),
        ],
    )
    .assert_success();

    let binary_key = content_name(&binary, "Python");
    let script_key = content_name(&script, "defender-exclusions.ps1");
    assert_eq!(
        fs::read_to_string(dir.path().join("bin.tsv")).unwrap(),
        format!(
            "bin/defender-exclusions.ps1\t{script_key}\n\
             bin/lldb/mac/aarch64/Python.framework/Python\t{binary_key}\n"
        )
    );
    assert_eq!(
        fs::read_to_string(dir.path().join("stable.tsv")).unwrap(),
        format!("plugins/python/Python.framework/Python\t{binary_key}\n")
    );
}

#[cfg(unix)]
#[test]
fn home_overlay_signs_powershell_with_powershell_content_type_and_materializes_tree() {
    let dir = TempDir::new();
    let home = dir.path().join("home");
    let ps1 = powershell_script("Write-Host ok\n", None);
    let exe = pe(None);
    let helper = mach_o(MH_EXECUTE, &MachOSignature::AdHoc);
    write(&home.join("bin/defender-exclusions.ps1"), &ps1);
    write(&home.join("bin/goland64.exe"), &exe);
    write(&home.join("plugins/go/dlv"), &helper);

    testkit::run_tool(
        run,
        &[
            format!("--home={}", home.display()),
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--bin-candidates={}", dir.join("bin.zip")),
            format!("--bin-candidate-index={}", dir.join("bin.tsv")),
        ],
    )
    .assert_success();

    let root = dir.path();
    fs::write(root.join("entitlements.xml"), "<plist/>\n").unwrap();
    fs::write(root.join("options.txt"), options_text(&root.join("entitlements.xml"))).unwrap();
    fs::write(
        root.join("credentials"),
        "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\n",
    )
    .unwrap();
    fake_client(root, false);

    for bucket in ["stable", "bin"] {
        testkit::run_tool(
            run,
            &[
                format!("--candidates={}", dir.join(&format!("{bucket}.zip"))),
                format!("--overlay={}", dir.join(&format!("{bucket}.signed.zip"))),
                format!("--sign-client={}", dir.join("codesign-client")),
                format!("--sign-options={}", dir.join("options.txt")),
                format!("--sign-credentials={}", dir.join("credentials")),
                format!("--signed-files={}", dir.join(&format!("{bucket}.signed.txt"))),
            ],
        )
        .assert_success();
    }

    let log = fs::read_to_string(root.join("client.log")).unwrap();
    assert!(
        log.contains("-denoted-content-type=application/x-powershell -extensions=jsign_replace=true defender-exclusions.ps1"),
        "expected powershell content type in client log:\n{log}"
    );
    assert!(
        log.contains("-denoted-content-type=application/x-exe -extensions=jsign_replace=true goland64.exe"),
        "expected exe content type in client log:\n{log}"
    );
    assert!(
        log.contains("-denoted-content-type=application/x-mac-app-bin") && log.contains(" dlv"),
        "expected mac content type in client log:\n{log}"
    );

    let out_tree = root.join("overlay-tree");
    testkit::run_tool(
        run,
        &[
            format!("--materialize-overlay={}", out_tree.display()),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--overlay={}", dir.join("stable.signed.zip")),
            format!("--candidate-index={}", dir.join("bin.tsv")),
            format!("--overlay={}", dir.join("bin.signed.zip")),
        ],
    )
    .assert_success();

    let mut expected_ps1 = ps1;
    expected_ps1.extend(b" signed");
    let mut expected_exe = exe;
    expected_exe.extend(b" signed");
    let mut expected_helper = helper;
    expected_helper.extend(b" signed");

    assert_eq!(fs::read(out_tree.join("bin/defender-exclusions.ps1")).unwrap(), expected_ps1);
    assert_eq!(fs::read(out_tree.join("bin/goland64.exe")).unwrap(), expected_exe);
    assert_eq!(fs::read(out_tree.join("plugins/go/dlv")).unwrap(), expected_helper);
}

#[cfg(unix)]
#[test]
fn a_signed_mac_library_of_a_resigned_directory_is_signed_again() {
    let dir = TempDir::new();
    let root = dir.path();
    let home = root.join("home");
    let library = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let unsigned = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    write(&home.join("plugins/radler/DotFiles/libhostfxr.dylib"), &library);
    write(&home.join("plugins/radler/DotFiles/libown.dylib"), &unsigned);
    // An executable, a Windows library and a library of another directory keep their signatures.
    write(
        &home.join("plugins/radler/DotFiles/dotnet"),
        &mach_o(MH_EXECUTE, &MachOSignature::Cms(&mac_signature())),
    );
    write(&home.join("plugins/radler/DotFiles/hostfxr.dll"), &pe(Some(&windows_signature())));
    write(&home.join("plugins/radler/DotFilesOther/lib.dylib"), &library);

    testkit::run_tool(
        run,
        &[
            format!("--home={}", home.display()),
            "--resign-mac-libraries=plugins/radler/DotFiles".to_owned(),
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--bin-candidates={}", dir.join("bin.zip")),
            format!("--bin-candidate-index={}", dir.join("bin.tsv")),
        ],
    )
    .assert_success();
    assert_eq!(
        fs::read_to_string(dir.join("stable.tsv")).unwrap(),
        format!(
            "plugins/radler/DotFiles/libhostfxr.dylib\t{}\nplugins/radler/DotFiles/libown.dylib\t{}\n",
            content_name(&library, "libhostfxr.dylib"),
            content_name(&unsigned, "libown.dylib")
        )
    );

    fs::write(root.join("entitlements.xml"), "<plist/>\n").unwrap();
    fs::write(root.join("options.txt"), options_text(&root.join("entitlements.xml"))).unwrap();
    fs::write(
        root.join("credentials"),
        "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\n",
    )
    .unwrap();
    fake_client(root, false);
    testkit::run_tool(
        run,
        &[
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--overlay={}", dir.join("signed.zip")),
            format!("--sign-client={}", dir.join("codesign-client")),
            format!("--sign-options={}", dir.join("options.txt")),
            format!("--sign-credentials={}", dir.join("credentials")),
            format!("--signed-files={}", dir.join("signed.txt")),
        ],
    )
    .assert_success();
    assert!(
        fs::read_to_string(dir.join("signed.txt"))
            .unwrap()
            .contains(&content_name(&library, "libhostfxr.dylib"))
    );
}

#[test]
fn materialize_overlay_with_no_pairs_creates_empty_directory_and_checks_errors() {
    let dir = TempDir::new();
    let empty_tree = dir.path().join("empty");
    testkit::run_tool(run, &[format!("--materialize-overlay={}", empty_tree.display())]).assert_success();
    assert!(empty_tree.is_dir());
    assert!(fs::read_dir(&empty_tree).unwrap().next().is_none());

    testkit::run_tool(
        run,
        &[
            format!("--materialize-overlay={}", dir.join("bad")),
            format!("--candidate-index={}", dir.join("a.tsv")),
        ],
    )
    .assert_error("needs one --overlay for each --candidate-index");

    testkit::run_tool(
        run,
        &[
            format!("--materialize-overlay={}", dir.join("both")),
            format!("--home={}", dir.join("h")),
            format!("--home-spec={}", dir.join("s.json")),
        ],
    )
    .assert_error("--home and --home-spec are mutually exclusive");
}

#[test]
fn home_spec_selects_loose_native_files_from_local_layout_without_export() {
    let dir = TempDir::new();
    let exe = pe(None);
    let dlv = {
        let mut bytes = pe(None);
        bytes.extend(b"dlv");
        bytes
    };
    let exe_file = dir.path().join("artifacts/goland64.exe");
    write(&exe_file, &exe);
    let plugin_tree = dir.path().join("artifacts/go-tree");
    write(&plugin_tree.join("dlv/windows/dlv.exe"), &dlv);

    let local_layout = dir.path().join("local-layout.json");
    write(
        &local_layout,
        serde_json::json!({
            "version": 1,
            "files": [
                {"path": "bin/goland64.exe", "runfile": "_main/goland64.exe", "symlinkTarget": null, "executable": true, "mode": null},
                {"path": "plugins/go/dlv/windows/dlv.exe", "runfile": "_main/go-tree/dlv/windows/dlv.exe", "symlinkTarget": null, "executable": true, "mode": null},
                {"path": "bin/link", "runfile": null, "symlinkTarget": "goland64.exe", "executable": false, "mode": null}
            ],
            "metadata": []
        })
        .to_string()
        .as_bytes(),
    );
    let home_spec = dir.path().join("home.json");
    write(
        &home_spec,
        serde_json::json!({
            "layout": local_layout,
            "runfiles": {"_main/goland64.exe": exe_file},
            "directoryRunfiles": {"_main/go-tree": plugin_tree}
        })
        .to_string()
        .as_bytes(),
    );

    testkit::run_tool(
        run,
        &[
            format!("--home-spec={}", home_spec.display()),
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--bin-candidates={}", dir.join("bin.zip")),
            format!("--bin-candidate-index={}", dir.join("bin.tsv")),
        ],
    )
    .assert_success();

    assert_eq!(
        fs::read_to_string(dir.path().join("bin.tsv")).unwrap(),
        format!("bin/goland64.exe\t{}\n", content_name(&exe, "goland64.exe"))
    );
    assert_eq!(
        fs::read_to_string(dir.path().join("stable.tsv")).unwrap(),
        format!("plugins/go/dlv/windows/dlv.exe\t{}\n", content_name(&dlv, "dlv.exe"))
    );
}

#[cfg(unix)]
#[test]
fn home_spec_signs_and_materializes_jar_entries_and_requires_source_for_jars() {
    let dir = TempDir::new();
    let dll = pe(None);
    let jar_file = dir.path().join("artifacts/kotlin-compiler.jar");
    write_jar(&jar_file, &[("META-INF/native/jansi.dll", &dll), ("keep.txt", b"keep")]);

    let local_layout = dir.path().join("local-layout.json");
    write(
        &local_layout,
        serde_json::json!({
            "version": 1,
            "files": [
                {"path": "plugins/Kotlin/kotlinc/lib/kotlin-compiler.jar", "runfile": "_main/kotlin-compiler.jar", "symlinkTarget": null, "executable": false, "mode": null}
            ],
            "metadata": []
        })
        .to_string()
        .as_bytes(),
    );
    let home_spec = dir.path().join("home.json");
    write(
        &home_spec,
        serde_json::json!({
            "layout": local_layout,
            "runfiles": {"_main/kotlin-compiler.jar": jar_file},
            "directoryRunfiles": {}
        })
        .to_string()
        .as_bytes(),
    );

    testkit::run_tool(
        run,
        &[
            format!("--home-spec={}", home_spec.display()),
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--bin-candidates={}", dir.join("bin.zip")),
            format!("--bin-candidate-index={}", dir.join("bin.tsv")),
        ],
    )
    .assert_success();

    let root = dir.path();
    fs::write(root.join("entitlements.xml"), "<plist/>\n").unwrap();
    fs::write(root.join("options.txt"), options_text(&root.join("entitlements.xml"))).unwrap();
    fs::write(
        root.join("credentials"),
        "SERVICE_ACCOUNT_NAME=intellij\nSERVICE_ACCOUNT_TOKEN=token\n",
    )
    .unwrap();
    fake_client(root, false);

    testkit::run_tool(
        run,
        &[
            format!("--candidates={}", dir.join("stable.zip")),
            format!("--overlay={}", dir.join("stable.signed.zip")),
            format!("--sign-client={}", dir.join("codesign-client")),
            format!("--sign-options={}", dir.join("options.txt")),
            format!("--sign-credentials={}", dir.join("credentials")),
            format!("--signed-files={}", dir.join("stable.signed.txt")),
        ],
    )
    .assert_success();

    // Without --home or --home-spec, materializing jar entries fails clearly.
    testkit::run_tool(
        run,
        &[
            format!("--materialize-overlay={}", dir.join("no-source")),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--overlay={}", dir.join("stable.signed.zip")),
        ],
    )
    .assert_error("requires --home or --home-spec");

    // With --home-spec, materializing rewrites the jar into the replacement tree.
    let out_tree = dir.path().join("overlay-tree");
    testkit::run_tool(
        run,
        &[
            format!("--materialize-overlay={}", out_tree.display()),
            format!("--home-spec={}", home_spec.display()),
            format!("--candidate-index={}", dir.join("stable.tsv")),
            format!("--overlay={}", dir.join("stable.signed.zip")),
        ],
    )
    .assert_success();

    let mut expected_dll = dll;
    expected_dll.extend_from_slice(b" signed");
    let rewritten_jar = out_tree.join("plugins/Kotlin/kotlinc/lib/kotlin-compiler.jar");
    let mut archive = ZipArchive::new(File::open(&rewritten_jar).unwrap()).unwrap();
    let mut signed_bytes = Vec::new();
    archive
        .by_name("META-INF/native/jansi.dll")
        .unwrap()
        .read_to_end(&mut signed_bytes)
        .unwrap();
    assert_eq!(signed_bytes, expected_dll);
    let mut kept_bytes = Vec::new();
    archive.by_name("keep.txt").unwrap().read_to_end(&mut kept_bytes).unwrap();
    assert_eq!(kept_bytes, b"keep");
}
