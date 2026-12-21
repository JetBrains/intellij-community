// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;
use std::fs;
#[cfg(unix)]
use std::fs::File;
#[cfg(unix)]
use std::io::Read as _;
#[cfg(unix)]
use std::path::Path;

#[cfg(unix)]
use nativesig::{Kind, State};
use serde_json::Value;
use testkit::TempDir;
#[cfg(unix)]
use testkit::native::{MH_DYLIB, MachOSignature, mac_signature, mach_o, pe, windows_signature};
#[cfg(unix)]
use testkit::write_file;
#[cfg(unix)]
use zip::ZipArchive;

use super::{run_json, write_jar};
use crate::run_with_output;

#[test]
fn sign_native_jar_rejects_cache_dir_with_out() {
    let temporary = TempDir::new();
    let jar = temporary.path().join("native.jar");
    write_jar(&jar, &[("com/example/Main.class", b"class")]);
    let out = temporary.path().join("out.jar");
    let cache_dir = temporary.path().join("cache");
    let client = temporary.path().join("client");
    let options = temporary.path().join("options.txt");
    let credentials = temporary.path().join("creds.txt");

    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--out={}", out.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    let error = report["error"].as_str().unwrap();
    assert!(
        error.contains("--cache-dir") && error.contains("--overlay") && error.contains("--out"),
        "{error}"
    );
}

#[test]
fn sign_uninstaller_validates_cli_option_combinations() {
    let temporary = TempDir::new();
    let base = vec![
        "sign-uninstaller".to_owned(),
        format!("--target={}", temporary.path().join("t.exe").display()),
        format!("--copy-out={}", temporary.path().join("out.exe").display()),
        format!("--work-dir={}", temporary.path().join("work").display()),
        format!("--sign-client={}", temporary.path().join("client").display()),
        "--format=json".to_owned(),
    ];

    // Neither --sign-options nor --content-type.
    let (code, report, stderr) = run_json(&base);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert!(report["error"].as_str().unwrap().contains("--sign-options or --content-type"));

    // Both --sign-options and --content-type.
    let mut both = base.clone();
    both.push(format!("--sign-options={}", temporary.path().join("opts.txt").display()));
    both.push("--content-type=application/x-exe".to_owned());
    let (code, report, _) = run_json(&both);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("mutually exclusive"));

    // --sign-options combined with --extension.
    let mut opts_and_ext = base.clone();
    opts_and_ext.push(format!("--sign-options={}", temporary.path().join("opts.txt").display()));
    opts_and_ext.push("--extension=jsign_replace=true".to_owned());
    let (code, report, _) = run_json(&opts_and_ext);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("--extension"));

    // Invalid --extension syntax (missing '=' and comma in name).
    for bad in ["missing-equals", "a,b=true", "key=a,b"] {
        let mut invalid = base.clone();
        invalid.push("--content-type=application/x-exe".to_owned());
        invalid.push(format!("--extension={bad}"));
        let (code, report, _) = run_json(&invalid);
        assert_eq!(code, 1, "bad={bad}");
        assert_eq!(report["ok"], Value::Bool(false));
    }

    // --help works in text mode.
    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output(
        [OsString::from("sign-uninstaller"), OsString::from("--help")],
        &mut stdout,
        &mut stderr,
    );
    assert_eq!(code, 0);
    assert_eq!(stderr, b"");
    assert!(String::from_utf8(stdout).unwrap().contains("dist-installer sign-uninstaller"));
}

#[cfg(unix)]
fn write_executable(path: &Path, content: &str) {
    use std::os::unix::fs::PermissionsExt as _;
    write_file(path, content);
    fs::set_permissions(path, fs::Permissions::from_mode(0o755)).unwrap();
}

#[cfg(unix)]
fn count_lines(path: &Path) -> usize {
    if !path.exists() {
        return 0;
    }
    fs::read_to_string(path).unwrap().lines().count()
}

#[cfg(unix)]
fn write_sign_options_file(path: &Path, entitlements: &Path, client_version: &str) {
    write_file(
        path,
        format!(
            "client-version={client_version}\n\
             mac-content-type=application/x-mac-app-bin\n\
             mac-entitlements={}\n\
             mac-certificate={}\n\
             mac-certificate-property=codesignMacCertificate\n\
             windows-content-type=application/x-exe\n\
             windows-certificate={}\n\
             windows-certificate-property=codesignWindowsCertificate\n",
            entitlements.display(),
            testkit::native::MAC_FINGERPRINT,
            testkit::native::WINDOWS_FINGERPRINT,
        ),
    );
}

#[cfg(unix)]
fn write_counting_mock_client(path: &Path, fixture_dir: &Path, counter_log: &Path, sleep_seconds: Option<&str>) {
    let sleep_line = sleep_seconds.map_or_else(String::new, |secs| format!("sleep {secs}\n"));
    write_executable(
        path,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             printf 'call\\n' >> '{counter}'\n\
             {sleep_line}\
             out_dir=\"\"\n\
             file=\"\"\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out_dir=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) ;;\n\
                 *) file=\"$arg\" ;;\n\
               esac\n\
             done\n\
             mkdir -p \"$out_dir\"\n\
             base=\"$(basename \"$file\")\"\n\
             case \"$base\" in\n\
               *.dylib) cp '{}' \"$out_dir/$base\" ;;\n\
               *.dll) cp '{}' \"$out_dir/$base\" ;;\n\
               *) cp \"$file\" \"$out_dir/$base\" ;;\n\
             esac\n",
            fixture_dir.join("signed.dylib").display(),
            fixture_dir.join("signed.dll").display(),
            counter = counter_log.display(),
        ),
    );
}

#[cfg(unix)]
fn read_zip_file_entries(path: &Path) -> Vec<(String, Vec<u8>)> {
    let mut archive = ZipArchive::new(File::open(path).unwrap()).unwrap();
    let mut entries = Vec::with_capacity(archive.len());
    for index in 0..archive.len() {
        let mut entry = archive.by_index(index).unwrap();
        if entry.is_dir() {
            continue;
        }
        let mut bytes = Vec::new();
        entry.read_to_end(&mut bytes).unwrap();
        entries.push((entry.name().unwrap().into_owned(), bytes));
    }
    entries
}

#[cfg(unix)]
#[test]
fn sign_uninstaller_supports_sign_options_file_and_inline_options() {
    let temporary = TempDir::new();
    let args_log = temporary.path().join("args.log");
    let client = temporary.path().join("codesign-client.sh");
    write_executable(
        &client,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             printf '%s\\n' \"$@\" > '{args}'\n\
             out_dir=\"\"\n\
             file=\"\"\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out_dir=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) ;;\n\
                 *) file=\"$arg\" ;;\n\
               esac\n\
             done\n\
             mkdir -p \"$out_dir\"\n\
             name=\"$(basename \"$file\")\"\n\
             [ \"$name\" = \"Uninstall.exe\" ]\n\
             printf 'SIGNED:' > \"$out_dir/$name\"\n\
             cat \"$file\" >> \"$out_dir/$name\"\n",
            args = args_log.display(),
        ),
    );

    // 1. --sign-options + --sign-credentials in JSON mode.
    let sign_options = temporary.path().join("sign-options.txt");
    write_file(
        &sign_options,
        "windows-content-type=application/x-exe\nwindows-extension=jsign_replace=true\n",
    );
    let credentials = temporary.path().join("creds.txt");
    write_file(
        &credentials,
        "SERVICE_ACCOUNT_NAME=user\nSERVICE_ACCOUNT_TOKEN=secret\nSERVICE_URL=https://sign.example\n",
    );
    let target_1 = temporary.path().join("target-1.exe");
    write_file(&target_1, "RAW-1");
    let copy_out_1 = temporary.path().join("out/Uninstall-1.exe");
    let work_dir_1 = temporary.path().join("work-1");

    let (code, report, stderr) = run_json(&[
        "sign-uninstaller".to_owned(),
        format!("--target={}", target_1.display()),
        format!("--copy-out={}", copy_out_1.display()),
        format!("--work-dir={}", work_dir_1.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("sign-uninstaller".to_owned()));
    assert_eq!(report["target"], Value::String(target_1.display().to_string()));
    assert_eq!(report["copyOut"], Value::String(copy_out_1.display().to_string()));
    assert_eq!(fs::read(&target_1).unwrap(), b"SIGNED:RAW-1");
    assert_eq!(fs::read(&copy_out_1).unwrap(), b"SIGNED:RAW-1");
    assert!(!work_dir_1.join("Uninstall.exe").exists());
    let recorded = fs::read_to_string(&args_log).unwrap();
    assert!(recorded.contains("-server-url=https://sign.example"), "{recorded}");
    assert!(recorded.contains("-denoted-content-type=application/x-exe"), "{recorded}");
    assert!(recorded.contains("-extensions=jsign_replace=true"), "{recorded}");

    // 2. Inline --content-type + repeatable --extension without --sign-credentials in text mode.
    let target_2 = temporary.path().join("target-2.exe");
    write_file(&target_2, "RAW-2");
    let copy_out_2 = temporary.path().join("out/Uninstall-2.exe");
    let work_dir_2 = temporary.path().join("work-2");
    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output(
        [
            OsString::from("sign-uninstaller"),
            OsString::from(format!("--target={}", target_2.display())),
            OsString::from(format!("--copy-out={}", copy_out_2.display())),
            OsString::from(format!("--work-dir={}", work_dir_2.display())),
            OsString::from(format!("--sign-client={}", client.display())),
            OsString::from("--content-type=application/x-exe"),
            OsString::from("--extension=jsign_replace=true"),
            OsString::from("--extension=timestamp=sha256"),
        ],
        &mut stdout,
        &mut stderr,
    );
    assert_eq!(code, 0, "stderr={}", String::from_utf8_lossy(&stderr));
    assert_eq!(stdout, b"");
    assert_eq!(stderr, b"");
    assert_eq!(fs::read(&target_2).unwrap(), b"SIGNED:RAW-2");
    assert_eq!(fs::read(&copy_out_2).unwrap(), b"SIGNED:RAW-2");
    let recorded = fs::read_to_string(&args_log).unwrap();
    assert!(!recorded.contains("-server-url="), "{recorded}");
    assert!(recorded.contains("-denoted-content-type=application/x-exe"), "{recorded}");
    assert!(recorded.contains("-extensions=jsign_replace=true,timestamp=sha256"), "{recorded}");

    // 3. Signing failure leaves target absent and does not write copy_out.
    let failing_client = temporary.path().join("failing-client.sh");
    write_executable(&failing_client, "#!/bin/sh\necho 'HTTP/1.1 401 Unauthorized' >&2\nexit 1\n");
    let target_3 = temporary.path().join("target-3.exe");
    write_file(&target_3, "RAW-3");
    let copy_out_3 = temporary.path().join("out/Uninstall-3.exe");
    let (code, report, _) = run_json(&[
        "sign-uninstaller".to_owned(),
        format!("--target={}", target_3.display()),
        format!("--copy-out={}", copy_out_3.display()),
        format!("--work-dir={}", temporary.path().join("work-3").display()),
        format!("--sign-client={}", failing_client.display()),
        "--content-type=application/x-exe".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(report["ok"], Value::Bool(false));
    assert!(report["error"].as_str().unwrap().contains("401 Unauthorized"));
    assert!(!target_3.exists());
    assert!(!copy_out_3.exists());
}

#[cfg(unix)]
#[test]
fn sign_native_jar_cache_dir_hits_invalidates_and_recovers_from_errors() {
    let temporary = TempDir::new();
    let unsigned_mac = mach_o(MH_DYLIB, &MachOSignature::None);
    let signed_mac = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let unsigned_dll = pe(None);
    let signed_dll = pe(Some(&windows_signature()));

    let fixture_dir = temporary.path().join("signed-fixtures");
    fs::create_dir_all(&fixture_dir).unwrap();
    fs::write(fixture_dir.join("signed.dylib"), &signed_mac).unwrap();
    fs::write(fixture_dir.join("signed.dll"), &signed_dll).unwrap();

    let jar = temporary.path().join("native.jar");
    write_jar(
        &jar,
        &[
            ("com/example/Main.class", b"class-v1"),
            ("mac/libnative.dylib", &unsigned_mac),
            ("win/native.dll", &unsigned_dll),
        ],
    );

    let entitlements = temporary.path().join("entitlements.plist");
    write_file(&entitlements, "<plist version=\"1\"/>");
    let sign_options = temporary.path().join("sign-options.txt");
    write_sign_options_file(&sign_options, &entitlements, "2026.12.12");
    let credentials = temporary.path().join("creds.txt");
    write_file(&credentials, "SERVICE_ACCOUNT_NAME=test\nSERVICE_ACCOUNT_TOKEN=secret\n");

    let counter_log = temporary.path().join("sign-calls.log");
    let client = temporary.path().join("mock-sign-client.sh");
    write_counting_mock_client(&client, &fixture_dir, &counter_log, None);

    let cache_dir = temporary.path().join("cache");

    // 1. Error before any hit does not poison the cache.
    let failing_client = temporary.path().join("fail-client.sh");
    write_executable(&failing_client, "#!/bin/sh\necho 'HTTP/1.1 401 Unauthorized' >&2\nexit 1\n");
    let failed_overlay = temporary.path().join("failed-overlay.zip");
    let (code, report, _) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", failed_overlay.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", failing_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(report["ok"], Value::Bool(false));
    assert!(!failed_overlay.exists());
    let zip_entries_in_cache: Vec<_> = fs::read_dir(&cache_dir)
        .unwrap()
        .filter_map(|entry| {
            let path = entry.unwrap().path();
            (path.extension().and_then(|ext| ext.to_str()) == Some("zip")).then_some(path)
        })
        .collect();
    assert!(zip_entries_in_cache.is_empty(), "failed signing must not publish .zip");

    // 2. First successful call with working client signs once and populates cache.
    let overlay_1 = temporary.path().join("overlay-1.zip");
    let signed_list_1 = temporary.path().join("signed-1.txt");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", overlay_1.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        format!("--signed-files={}", signed_list_1.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["signedFiles"], serde_json::json!(["mac/libnative.dylib"]));
    assert_eq!(fs::read_to_string(&signed_list_1).unwrap(), "mac/libnative.dylib\n");
    assert_eq!(count_lines(&counter_log), 1);

    // 3. Second call with identical inputs hits cache, writes a new overlay & signed-files list, and overwrites existing overlay.
    let overlay_2 = temporary.path().join("nested/overlay-2.zip");
    write_file(&overlay_2, "stale-content");
    let signed_list_2 = temporary.path().join("nested/signed-2.txt");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", overlay_2.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        format!("--signed-files={}", signed_list_2.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["signedFiles"], serde_json::json!(["mac/libnative.dylib"]));
    assert_eq!(fs::read_to_string(&signed_list_2).unwrap(), "mac/libnative.dylib\n");
    assert_eq!(fs::read(&overlay_2).unwrap(), fs::read(&overlay_1).unwrap());
    assert_eq!(count_lines(&counter_log), 1, "cache hit must not re-run signing client");

    // 3b. --overlay equal to --library is still refused on a cache hit.
    let (code, report, _) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", jar.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("must not be the same file"));

    // 4. Key invalidation: --kinds change (`all` signs both mac & win -> +2 client calls).
    let overlay_all = temporary.path().join("overlay-all.zip");
    let (code, report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", overlay_all.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=all".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["signedFiles"], serde_json::json!(["mac/libnative.dylib", "win/native.dll"]));
    assert_eq!(count_lines(&counter_log), 3);

    // 5. Key invalidation: --allow-unsigned changes verify_signed (+1 client call).
    let overlay_allow = temporary.path().join("overlay-allow.zip");
    let (code, _, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", overlay_allow.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--allow-unsigned".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(count_lines(&counter_log), 4);

    // 6. Key invalidation: --candidates vs --library mode on the same archive bytes (+1 client call).
    let overlay_cand = temporary.path().join("overlay-cand.zip");
    let (code, _, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--candidates={}", jar.display()),
        format!("--overlay={}", overlay_cand.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(count_lines(&counter_log), 5);

    // 7. Key invalidation: changing sign-options bytes (+1 client call).
    write_sign_options_file(&sign_options, &entitlements, "2026.12.13");
    let overlay_opts = temporary.path().join("overlay-opts.zip");
    let (code, _, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", overlay_opts.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(count_lines(&counter_log), 6);

    // 8. Key invalidation: changing entitlements file content at the same path (+1 client call).
    write_file(&entitlements, "<plist version=\"2\"/>");
    let overlay_ent = temporary.path().join("overlay-ent.zip");
    let (code, _, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", overlay_ent.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(count_lines(&counter_log), 7);

    // 9. Key invalidation: changing input jar bytes (+1 client call).
    write_jar(
        &jar,
        &[("com/example/Main.class", b"class-v2"), ("mac/libnative.dylib", &unsigned_mac)],
    );
    let overlay_v2 = temporary.path().join("overlay-v2.zip");
    let (code, _, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", overlay_v2.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}");
    assert_eq!(count_lines(&counter_log), 8);
}

#[cfg(unix)]
#[test]
fn sign_native_jar_cache_dir_caches_empty_overlay_matching_uncached_behavior() {
    let temporary = TempDir::new();
    let signed_mac = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let jar = temporary.path().join("already-signed.jar");
    write_jar(
        &jar,
        &[
            ("com/example/Main.class", b"class-bytes"),
            ("mac/already-signed.dylib", &signed_mac),
        ],
    );

    let entitlements = temporary.path().join("entitlements.plist");
    write_file(&entitlements, "<plist/>");
    let sign_options = temporary.path().join("sign-options.txt");
    write_sign_options_file(&sign_options, &entitlements, "2026.12.12");
    let credentials = temporary.path().join("creds.txt");
    write_file(&credentials, "SERVICE_ACCOUNT_NAME=test\nSERVICE_ACCOUNT_TOKEN=secret\n");

    let client = temporary.path().join("never-called.sh");
    write_executable(&client, "#!/bin/sh\necho 'client should not run' >&2\nexit 1\n");

    // Uncached baseline.
    let uncached_overlay = temporary.path().join("uncached.zip");
    let uncached_list = temporary.path().join("uncached-signed.txt");
    let (code, uncached_report, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", uncached_overlay.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        format!("--signed-files={}", uncached_list.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={uncached_report}");
    assert_eq!(uncached_report["signedFiles"], serde_json::json!([]));
    assert!(uncached_overlay.is_file());
    assert_eq!(read_zip_file_entries(&uncached_overlay).len(), 0);
    assert_eq!(fs::read_to_string(&uncached_list).unwrap(), "");

    // Cached miss (writes empty overlay into cache) and cached hit.
    let cache_dir = temporary.path().join("cache");
    let cached_overlay_1 = temporary.path().join("cached-1.zip");
    let cached_list_1 = temporary.path().join("cached-signed-1.txt");
    let (code, report_1, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", cached_overlay_1.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        format!("--signed-files={}", cached_list_1.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report_1}");
    assert_eq!(report_1["signedFiles"], serde_json::json!([]));
    assert_eq!(fs::read(&cached_overlay_1).unwrap(), fs::read(&uncached_overlay).unwrap());
    assert_eq!(fs::read_to_string(&cached_list_1).unwrap(), "");

    // Verify cache files (<key>.lock, <key>.signed, <key>.zip) exist for empty overlay.
    let mut extensions: Vec<String> = fs::read_dir(&cache_dir)
        .unwrap()
        .map(|entry| entry.unwrap().path().extension().unwrap().to_string_lossy().into_owned())
        .collect();
    extensions.sort();
    assert_eq!(extensions, vec!["lock", "signed", "zip"]);

    // Second cached run hits cache even if credentials file is now invalid (never enters signing).
    let missing_creds = temporary.path().join("missing-creds.txt");
    let cached_overlay_2 = temporary.path().join("cached-2.zip");
    let cached_list_2 = temporary.path().join("cached-signed-2.txt");
    let (code, report_2, stderr) = run_json(&[
        "sign-native-jar".to_owned(),
        format!("--library={}", jar.display()),
        format!("--overlay={}", cached_overlay_2.display()),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", missing_creds.display()),
        format!("--signed-files={}", cached_list_2.display()),
        "--kinds=mac".to_owned(),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report_2}");
    assert_eq!(report_2["signedFiles"], serde_json::json!([]));
    assert_eq!(fs::read(&cached_overlay_2).unwrap(), fs::read(&uncached_overlay).unwrap());
    assert_eq!(fs::read_to_string(&cached_list_2).unwrap(), "");
}

#[cfg(unix)]
#[test]
fn sign_native_jar_cache_dir_single_flight_runs_signing_client_once_under_concurrency() {
    let temporary = TempDir::new();
    let unsigned_mac = mach_o(MH_DYLIB, &MachOSignature::None);
    let signed_mac = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let signed_dll = pe(Some(&windows_signature()));

    let fixture_dir = temporary.path().join("signed-fixtures");
    fs::create_dir_all(&fixture_dir).unwrap();
    fs::write(fixture_dir.join("signed.dylib"), &signed_mac).unwrap();
    fs::write(fixture_dir.join("signed.dll"), &signed_dll).unwrap();

    let jar = temporary.path().join("native.jar");
    write_jar(&jar, &[("mac/libnative.dylib", &unsigned_mac)]);

    let entitlements = temporary.path().join("entitlements.plist");
    write_file(&entitlements, "<plist/>");
    let sign_options = temporary.path().join("sign-options.txt");
    write_sign_options_file(&sign_options, &entitlements, "2026.12.12");
    let credentials = temporary.path().join("creds.txt");
    write_file(&credentials, "SERVICE_ACCOUNT_NAME=test\nSERVICE_ACCOUNT_TOKEN=secret\n");

    let counter_log = temporary.path().join("concurrent-calls.log");
    let client = temporary.path().join("slow-sign-client.sh");
    write_counting_mock_client(&client, &fixture_dir, &counter_log, Some("0.2"));

    let cache_dir = temporary.path().join("cache");
    let worker_count = 6_usize;
    let barrier = std::sync::Barrier::new(worker_count);

    let overlays: Vec<_> = (0..worker_count)
        .map(|index| temporary.path().join(format!("overlay-{index}.zip")))
        .collect();

    std::thread::scope(|scope| {
        let handles: Vec<_> = overlays
            .iter()
            .map(|overlay_path| {
                let jar = &jar;
                let cache_dir = &cache_dir;
                let client = &client;
                let sign_options = &sign_options;
                let credentials = &credentials;
                let barrier = &barrier;
                scope.spawn(move || {
                    barrier.wait();
                    let (code, report, stderr) = run_json(&[
                        "sign-native-jar".to_owned(),
                        format!("--library={}", jar.display()),
                        format!("--overlay={}", overlay_path.display()),
                        format!("--cache-dir={}", cache_dir.display()),
                        format!("--sign-client={}", client.display()),
                        format!("--sign-options={}", sign_options.display()),
                        format!("--sign-credentials={}", credentials.display()),
                        "--kinds=mac".to_owned(),
                        "--format=json".to_owned(),
                    ]);
                    assert_eq!(code, 0, "stderr={stderr}, report={report}");
                    assert_eq!(report["ok"], Value::Bool(true));
                    assert_eq!(report["signedFiles"], serde_json::json!(["mac/libnative.dylib"]));
                })
            })
            .collect();
        for handle in handles {
            handle.join().unwrap();
        }
    });

    assert_eq!(
        count_lines(&counter_log),
        1,
        "single-flight cache must invoke signing client exactly once across concurrent callers"
    );
    let expected_bytes = fs::read(&overlays[0]).unwrap();
    for overlay_path in &overlays {
        assert_eq!(fs::read(overlay_path).unwrap(), expected_bytes);
        let entries: Vec<_> = read_zip_file_entries(overlay_path)
            .into_iter()
            .filter(|(name, _)| name != "__index__")
            .collect();
        assert_eq!(entries.len(), 1, "entries={:?}", entries.iter().map(|(n, _)| n).collect::<Vec<_>>());
        assert_eq!(entries[0].0, "mac/libnative.dylib");
        assert!(matches!(nativesig::state(Kind::Mac, &entries[0].1).unwrap(), State::Signed(_)));
    }
}

#[test]
fn sign_home_validates_cli_options() {
    let temporary = TempDir::new();
    let dir = temporary.path().join("home");
    fs::create_dir_all(&dir).unwrap();
    let client = temporary.path().join("client");
    let options = temporary.path().join("options.txt");
    let credentials = temporary.path().join("creds.txt");

    // --help works in text mode.
    let mut stdout = Vec::new();
    let mut stderr = Vec::new();
    let code = run_with_output([OsString::from("sign-home"), OsString::from("--help")], &mut stdout, &mut stderr);
    assert_eq!(code, 0);
    assert_eq!(stderr, b"");
    assert!(String::from_utf8(stdout).unwrap().contains("dist-installer sign-home"));

    // Missing --kinds.
    let (code, report, stderr) = run_json(&[
        "sign-home".to_owned(),
        format!("--dir={}", dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert_eq!(stderr, "");
    assert_eq!(report["ok"], Value::Bool(false));
    assert!(report["error"].as_str().unwrap().contains("--kinds"));

    // Invalid --kinds=all (sign-home only accepts mac|windows).
    let (code, report, _) = run_json(&[
        "sign-home".to_owned(),
        format!("--dir={}", dir.display()),
        "--kinds=all".to_owned(),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("unsupported --kinds value"));

    // Empty --force-path.
    let (code, report, _) = run_json(&[
        "sign-home".to_owned(),
        format!("--dir={}", dir.display()),
        "--kinds=mac".to_owned(),
        "--force-path=".to_owned(),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("--force-path must not be empty"));
}

#[cfg(unix)]
#[test]
fn sign_home_cli_signs_mac_and_windows_with_cache_force_path_and_allow_unsigned() {
    use std::os::unix::fs::PermissionsExt as _;
    use std::time::{Duration, UNIX_EPOCH};
    use testkit::native::{MH_EXECUTE, powershell_script, windows_other_signature};

    let temporary = TempDir::new();
    let unsigned_mac_lib = mach_o(MH_DYLIB, &MachOSignature::None);
    let signed_mac_lib = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let unsigned_mac_exec = mach_o(MH_EXECUTE, &MachOSignature::AdHoc);
    let signed_mac_exec = mach_o(MH_EXECUTE, &MachOSignature::Cms(&mac_signature()));
    let unsigned_pe = pe(None);
    let signed_pe = pe(Some(&windows_signature()));
    let other_signed_pe = pe(Some(&windows_other_signature()));
    let unsigned_ps1 = powershell_script("Write-Host 'hi'\n", None);
    let signed_ps1 = powershell_script("Write-Host 'hi'\n", Some(&windows_signature()));

    let fixture_dir = temporary.path().join("fixtures");
    fs::create_dir_all(&fixture_dir).unwrap();
    fs::write(fixture_dir.join("signed.dylib"), &signed_mac_lib).unwrap();
    fs::write(fixture_dir.join("signed-exec"), &signed_mac_exec).unwrap();
    fs::write(fixture_dir.join("signed.dll"), &signed_pe).unwrap();
    fs::write(fixture_dir.join("signed.ps1"), &signed_ps1).unwrap();

    let counter_log = temporary.path().join("calls.log");
    let client = temporary.path().join("sign-client.sh");
    write_executable(
        &client,
        &format!(
            "#!/bin/sh\n\
             set -eu\n\
             printf 'call\\n' >> '{}'\n\
             out_dir=\"\"\n\
             file=\"\"\n\
             for arg in \"$@\"; do\n\
               case \"$arg\" in\n\
                 -signed-files-dir=*) out_dir=\"${{arg#-signed-files-dir=}}\" ;;\n\
                 -*) ;;\n\
                 *) file=\"$arg\" ;;\n\
               esac\n\
             done\n\
             mkdir -p \"$out_dir\"\n\
             base=\"$(basename \"$file\")\"\n\
             case \"$base\" in\n\
               idea) cp '{}' \"$out_dir/$base\" ;;\n\
               *.dylib) cp '{}' \"$out_dir/$base\" ;;\n\
               *.exe|*.dll) cp '{}' \"$out_dir/$base\" ;;\n\
               *.ps1) cp '{}' \"$out_dir/$base\" ;;\n\
               *) cp \"$file\" \"$out_dir/$base\" ;;\n\
             esac\n",
            counter_log.display(),
            fixture_dir.join("signed-exec").display(),
            fixture_dir.join("signed.dylib").display(),
            fixture_dir.join("signed.dll").display(),
            fixture_dir.join("signed.ps1").display(),
        ),
    );

    let entitlements = temporary.path().join("entitlements.plist");
    write_file(&entitlements, "<plist/>");
    let sign_options = temporary.path().join("sign-options.txt");
    write_sign_options_file(&sign_options, &entitlements, "2026.12.12");
    let credentials = temporary.path().join("creds.txt");
    write_file(&credentials, "SERVICE_ACCOUNT_NAME=test\nSERVICE_ACCOUNT_TOKEN=secret\n");
    let cache_dir = temporary.path().join("cache");

    // 1. macOS home with loose executable + loose dylib + jar + zip across two --dir roots.
    let mac_home = temporary.path().join("mac-home");
    let mac_runtime = temporary.path().join("mac-runtime");
    fs::create_dir_all(mac_home.join("MacOS")).unwrap();
    fs::create_dir_all(mac_runtime.join("lib")).unwrap();
    fs::write(mac_home.join("MacOS/idea"), &unsigned_mac_exec).unwrap();
    fs::set_permissions(mac_home.join("MacOS/idea"), fs::Permissions::from_mode(0o755)).unwrap();
    fs::write(mac_runtime.join("lib/libnative.dylib"), &unsigned_mac_lib).unwrap();
    write_jar(&mac_home.join("lib/app.jar"), &[("mac/libnative.dylib", &unsigned_mac_lib)]);
    write_jar(&mac_home.join("plugins/ext.zip"), &[("zip/libnative.dylib", &unsigned_mac_lib)]);

    let mtime = 1_710_000_000_u64;
    let (code, report, stderr) = run_json(&[
        "sign-home".to_owned(),
        format!("--dir={}", mac_home.display()),
        format!("--dir={}", mac_runtime.display()),
        "--kinds=mac".to_owned(),
        format!("--mtime={mtime}"),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["command"], Value::String("sign-home".to_owned()));
    // Only 2 unique candidates: `idea` and `libnative.dylib` (deduped across runtime, jar, and zip).
    assert_eq!(report["uniqueCandidates"], Value::from(2));
    assert_eq!(report["cacheHits"], Value::from(0));
    assert_eq!(report["signedLooseFiles"].as_array().unwrap().len(), 2);
    assert_eq!(report["rewrittenArchives"].as_array().unwrap().len(), 2);
    assert_eq!(report["signedArchiveEntries"].as_array().unwrap().len(), 2);
    assert_eq!(count_lines(&counter_log), 2);
    assert_eq!(
        fs::metadata(mac_home.join("MacOS/idea")).unwrap().permissions().mode() & 0o777,
        0o755
    );
    assert_eq!(
        fs::metadata(mac_home.join("lib/app.jar")).unwrap().modified().unwrap(),
        UNIX_EPOCH + Duration::from_secs(mtime)
    );

    // 2. Windows home with --force-path=bin and bin/tool.ps1.
    let win_home = temporary.path().join("win-home");
    fs::create_dir_all(win_home.join("bin")).unwrap();
    fs::create_dir_all(win_home.join("lib")).unwrap();
    fs::write(win_home.join("bin/idea64.exe"), &other_signed_pe).unwrap();
    fs::write(win_home.join("bin/tool.ps1"), &unsigned_ps1).unwrap();
    fs::write(win_home.join("lib/extra.dll"), &unsigned_pe).unwrap();

    let (code, report, stderr) = run_json(&[
        "sign-home".to_owned(),
        format!("--dir={}", win_home.display()),
        "--kinds=windows".to_owned(),
        "--force-path=bin".to_owned(),
        format!("--cache-dir={}", cache_dir.display()),
        format!("--sign-client={}", client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
    assert_eq!(report["signedLooseFiles"].as_array().unwrap().len(), 3);
    assert_eq!(fs::read(win_home.join("bin/idea64.exe")).unwrap(), signed_pe);
    assert_eq!(fs::read(win_home.join("bin/tool.ps1")).unwrap(), signed_ps1);
    assert_eq!(fs::read(win_home.join("lib/extra.dll")).unwrap(), signed_pe);

    // 3. Unsigned output from client fails without --allow-unsigned, succeeds with --allow-unsigned.
    let noop_client = temporary.path().join("noop-client.sh");
    write_executable(
        &noop_client,
        "#!/bin/sh\n\
         set -eu\n\
         out_dir=\"\"\n\
         file=\"\"\n\
         for arg in \"$@\"; do\n\
           case \"$arg\" in\n\
             -signed-files-dir=*) out_dir=\"${arg#-signed-files-dir=}\" ;;\n\
             -*) ;;\n\
             *) file=\"$arg\" ;;\n\
           esac\n\
         done\n\
         mkdir -p \"$out_dir\"\n\
         cp \"$file\" \"$out_dir/$(basename \"$file\")\"\n",
    );
    let unsigned_home = temporary.path().join("unsigned-home");
    fs::create_dir_all(unsigned_home.join("bin")).unwrap();
    fs::write(unsigned_home.join("bin/app.dll"), &unsigned_pe).unwrap();

    let (code, report, _) = run_json(&[
        "sign-home".to_owned(),
        format!("--dir={}", unsigned_home.display()),
        "--kinds=windows".to_owned(),
        format!("--sign-client={}", noop_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 1);
    assert!(report["error"].as_str().unwrap().contains("unsigned file"));

    let (code, report, stderr) = run_json(&[
        "sign-home".to_owned(),
        format!("--dir={}", unsigned_home.display()),
        "--kinds=windows".to_owned(),
        "--allow-unsigned".to_owned(),
        format!("--sign-client={}", noop_client.display()),
        format!("--sign-options={}", sign_options.display()),
        format!("--sign-credentials={}", credentials.display()),
        "--format=json".to_owned(),
    ]);
    assert_eq!(code, 0, "stderr={stderr}, report={report}");
    assert_eq!(report["ok"], Value::Bool(true));
}
