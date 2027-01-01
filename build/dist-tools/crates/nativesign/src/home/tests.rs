// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::{Cursor, Read as _, Write as _};
use std::path::Path;

use testkit::TempDir;
use testkit::native::{MH_DYLIB, MH_EXECUTE, MachOSignature, mac_signature, mach_o, pe, windows_signature};
use zip::write::SimpleFileOptions;
use zip::{CompressionMethod, ZipArchive, ZipWriter};

use super::{MaterializeSource, materialize_overlay, select, select_files};

fn write_compressed_jar(path: &Path, entries: &[(&str, &[u8])]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    let mut writer = ZipWriter::new(File::create(path).unwrap());
    for (name, data) in entries {
        let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
        writer.start_file(*name, options).unwrap();
        writer.write_all(data).unwrap();
    }
    writer.finish().unwrap();
}

fn write_distribution_jar(path: &Path, entries: &[(&str, &[u8])]) {
    fs::create_dir_all(path.parent().unwrap()).unwrap();
    let mut writer = jarpack::Writer::new(File::create(path).unwrap());
    for (name, data) in entries {
        writer.add(name, data, crc32fast::hash(data), true).unwrap();
    }
    writer.close().unwrap();
}

fn sign_candidates_zip(candidates: &Path, out: &Path) {
    let source = jarpack::Jar::open(candidates).unwrap();
    let mut writer = jarpack::Writer::new(File::create(out).unwrap());
    for entry in source.entries() {
        let mut data = source.data(&entry).unwrap().into_owned();
        data.extend_from_slice(b" signed");
        writer.add(entry.name, &data, crc32fast::hash(&data), false).unwrap();
    }
    writer.close().unwrap();
}

fn read_zip_entry(path: &Path, name: &str) -> (Vec<u8>, CompressionMethod) {
    let mut archive = ZipArchive::new(File::open(path).unwrap()).unwrap();
    let mut entry = archive.by_name(name).unwrap();
    let method = entry.compression();
    let mut data = Vec::new();
    entry.read_to_end(&mut data).unwrap();
    (data, method)
}

#[test]
fn select_and_materialize_compressed_and_distribution_jars() {
    let dir = TempDir::new();
    let home = dir.path().join("home");

    let unsigned_dll = pe(None);
    let unsigned_dylib = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
    let signed_dll = pe(Some(&windows_signature()));
    let signed_dylib = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
    let unsigned_bin = mach_o(MH_EXECUTE, &MachOSignature::AdHoc);

    // Compressed jar with unsigned native entry + class + nested jar (must not be opened).
    let mut nested = Vec::new();
    {
        let mut w = ZipWriter::new(Cursor::new(&mut nested));
        w.start_file("nested.dll", SimpleFileOptions::default()).unwrap();
        w.write_all(&unsigned_dll).unwrap();
        w.finish().unwrap();
    }
    write_compressed_jar(
        &home.join("plugins/Kotlin/kotlinc/lib/kotlin-compiler.jar"),
        &[
            ("org/Foo.class", &unsigned_dylib),
            ("META-INF/native/osx/libjansi.jnilib", &unsigned_dylib),
            ("META-INF/native/windows/jansi.dll", &unsigned_dll),
            ("inner.jar", &nested),
        ],
    );

    // Distribution jar (with __index__) containing an unsigned native entry.
    write_distribution_jar(
        &home.join("plugins/custom/lib/custom.jar"),
        &[("pkg/A.class", b"class-bytes"), ("native/win/tool.dll", &unsigned_dll)],
    );

    // Already-signed library jar: must produce no candidates and must not appear in materialized overlay.
    write_compressed_jar(
        &home.join("lib/already-signed.jar"),
        &[("win/ok.dll", &signed_dll), ("mac/ok.dylib", &signed_dylib)],
    );

    // Loose bin file.
    fs::create_dir_all(home.join("MacOS")).unwrap();
    fs::write(home.join("MacOS/idea"), &unsigned_bin).unwrap();

    let stable_zip = dir.path().join("stable.zip");
    let stable_tsv = dir.path().join("stable.tsv");
    let bin_zip = dir.path().join("bin.zip");
    let bin_tsv = dir.path().join("bin.tsv");

    select(&home, &[], &stable_zip, &stable_tsv, &bin_zip, &bin_tsv).unwrap();

    let stable_index = fs::read_to_string(&stable_tsv).unwrap();
    assert!(
        stable_index.contains("plugins/Kotlin/kotlinc/lib/kotlin-compiler.jar!/META-INF/native/osx/libjansi.jnilib\t"),
        "{stable_index}"
    );
    assert!(
        stable_index.contains("plugins/Kotlin/kotlinc/lib/kotlin-compiler.jar!/META-INF/native/windows/jansi.dll\t"),
        "{stable_index}"
    );
    assert!(
        stable_index.contains("plugins/custom/lib/custom.jar!/native/win/tool.dll\t"),
        "{stable_index}"
    );
    assert!(!stable_index.contains("already-signed.jar"), "{stable_index}");
    assert!(!stable_index.contains("Foo.class"), "{stable_index}");
    assert!(!stable_index.contains("nested.dll"), "{stable_index}");

    let stable_signed = dir.path().join("stable.signed.zip");
    let bin_signed = dir.path().join("bin.signed.zip");
    sign_candidates_zip(&stable_zip, &stable_signed);
    sign_candidates_zip(&bin_zip, &bin_signed);

    // Materializing jar entries without a home source must fail explicitly.
    let err_out = dir.path().join("no-source");
    let err = format!(
        "{:#}",
        materialize_overlay(&[(stable_tsv.clone(), stable_signed.clone())], None, &err_out).unwrap_err()
    );
    assert!(err.contains("requires --home or --home-spec"), "{err}");

    // Materializing with Directory source rewrites both compressed and distribution jars.
    let out_dir = dir.path().join("out");
    materialize_overlay(
        &[(stable_tsv, stable_signed), (bin_tsv, bin_signed)],
        Some(MaterializeSource::Directory(&home)),
        &out_dir,
    )
    .unwrap();

    assert!(!out_dir.join("lib/already-signed.jar").exists());

    let mut expected_dylib = unsigned_dylib;
    expected_dylib.extend_from_slice(b" signed");
    let mut expected_dll = unsigned_dll;
    expected_dll.extend_from_slice(b" signed");
    let mut expected_bin = unsigned_bin;
    expected_bin.extend_from_slice(b" signed");

    assert_eq!(fs::read(out_dir.join("MacOS/idea")).unwrap(), expected_bin);

    let compiler_jar = out_dir.join("plugins/Kotlin/kotlinc/lib/kotlin-compiler.jar");
    assert_eq!(
        read_zip_entry(&compiler_jar, "META-INF/native/osx/libjansi.jnilib"),
        (expected_dylib, CompressionMethod::Deflated)
    );
    assert_eq!(
        read_zip_entry(&compiler_jar, "META-INF/native/windows/jansi.dll"),
        (expected_dll.clone(), CompressionMethod::Deflated)
    );

    // Distribution jar must still be a valid jarpack jar with rebuilt __index__.
    let custom_jar = out_dir.join("plugins/custom/lib/custom.jar");
    let expected_custom = {
        let mut writer = jarpack::Writer::new(Cursor::new(Vec::new()));
        for (name, data) in [
            ("pkg/A.class", b"class-bytes".as_slice()),
            ("native/win/tool.dll", expected_dll.as_slice()),
        ] {
            writer.add(name, data, crc32fast::hash(data), true).unwrap();
        }
        writer.close().unwrap().0.into_inner()
    };
    assert_eq!(fs::read(&custom_jar).unwrap(), expected_custom);
}

/// A sandbox of Bazel makes each file of an input directory such a link, and the selection must not find an empty home.
#[cfg(unix)]
#[test]
fn select_refuses_an_absolute_link() {
    let dir = TempDir::new();
    let home = dir.path().join("home");
    let library = dir.path().join("a.dylib");
    fs::create_dir_all(home.join("lib")).unwrap();
    fs::write(&library, mach_o(MH_DYLIB, &MachOSignature::AdHoc)).unwrap();
    fs::write(home.join("lib/b.txt"), "text").unwrap();
    std::os::unix::fs::symlink("b.txt", home.join("lib/relative")).unwrap();
    let out = |name: &str| dir.path().join(name);
    let run = || select(&home, &[], &out("s.zip"), &out("s.tsv"), &out("b.zip"), &out("b.tsv"));
    run().unwrap();

    std::os::unix::fs::symlink(&library, home.join("lib/a.dylib")).unwrap();
    let error = run().unwrap_err().to_string();
    assert!(error.contains("a.dylib is an absolute link"), "{error}");
}

#[test]
fn materialize_with_files_source_and_loose_only_without_source() {
    let dir = TempDir::new();
    let jar_src = dir.path().join("src/tool.jar");
    let exe_src = dir.path().join("src/app.exe");
    let dll = pe(None);
    let exe = {
        let mut bytes = pe(None);
        bytes.extend_from_slice(b"exe");
        bytes
    };
    write_compressed_jar(&jar_src, &[("win/a.dll", &dll)]);
    fs::create_dir_all(exe_src.parent().unwrap()).unwrap();
    fs::write(&exe_src, &exe).unwrap();

    let files = vec![("plugins/x/lib/tool.jar".to_owned(), jar_src), ("bin/app.exe".to_owned(), exe_src)];

    let stable_zip = dir.path().join("stable.zip");
    let stable_tsv = dir.path().join("stable.tsv");
    let bin_zip = dir.path().join("bin.zip");
    let bin_tsv = dir.path().join("bin.tsv");
    select_files(&files, &[], &stable_zip, &stable_tsv, &bin_zip, &bin_tsv).unwrap();

    let stable_signed = dir.path().join("stable.signed.zip");
    let bin_signed = dir.path().join("bin.signed.zip");
    sign_candidates_zip(&stable_zip, &stable_signed);
    sign_candidates_zip(&bin_zip, &bin_signed);

    // Loose-only bin overlay succeeds with source = None.
    let loose_out = dir.path().join("loose-out");
    materialize_overlay(&[(bin_tsv, bin_signed)], None, &loose_out).unwrap();
    assert!(loose_out.join("bin/app.exe").is_file());

    // Jar overlay with Files source succeeds.
    let jar_out = dir.path().join("jar-out");
    materialize_overlay(
        &[(stable_tsv.clone(), stable_signed.clone())],
        Some(MaterializeSource::Files(&files)),
        &jar_out,
    )
    .unwrap();
    let mut expected_dll = dll;
    expected_dll.extend_from_slice(b" signed");
    assert_eq!(read_zip_entry(&jar_out.join("plugins/x/lib/tool.jar"), "win/a.dll").0, expected_dll);

    // Files source missing the jar fails with clear error.
    let missing_out = dir.path().join("missing-out");
    let err = format!(
        "{:#}",
        materialize_overlay(&[(stable_tsv, stable_signed)], Some(MaterializeSource::Files(&[])), &missing_out).unwrap_err()
    );
    assert!(err.contains("home source has no jar 'plugins/x/lib/tool.jar'"), "{err}");
}

#[cfg(unix)]
mod sign_home_tests {
    use std::fs::{self, File};
    use std::io::Write as _;
    use std::os::unix::fs::PermissionsExt as _;
    use std::path::Path;
    use std::time::{Duration, UNIX_EPOCH};

    use nativesig::{Kind, State};
    use testkit::TempDir;
    use testkit::native::{
        MH_DYLIB, MH_EXECUTE, MachOSignature, mac_signature, mach_o, pe, powershell_script, windows_other_signature, windows_signature,
    };
    use zip::CompressionMethod;

    use super::{read_zip_entry, write_compressed_jar, write_distribution_jar};
    use crate::home::{SignHomeRequest, sign_home};
    use crate::signing::KindFilter;
    use crate::test_support::options_text;

    fn write_executable(path: &Path, content: &str) {
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, content).unwrap();
        fs::set_permissions(path, fs::Permissions::from_mode(0o755)).unwrap();
    }

    fn write_credentials(path: &Path) {
        fs::write(path, "SERVICE_ACCOUNT_NAME=test\nSERVICE_ACCOUNT_TOKEN=secret\n").unwrap();
    }

    fn write_options(dir: &Path) -> std::path::PathBuf {
        let entitlements = dir.join("entitlements.xml");
        fs::write(&entitlements, "<plist/>").unwrap();
        let options = dir.join("sign-options.txt");
        fs::write(&options, options_text(&entitlements)).unwrap();
        options
    }

    fn count_lines(path: &Path) -> usize {
        if !path.exists() {
            return 0;
        }
        fs::read_to_string(path).unwrap().lines().count()
    }

    fn write_mock_client(
        client: &Path,
        fixture_dir: &Path,
        log_file: &Path,
        signed_exec: &[u8],
        signed_dylib: &[u8],
        signed_pe: &[u8],
        signed_ps1: &[u8],
    ) {
        fs::create_dir_all(fixture_dir).unwrap();
        let exec_fixture = fixture_dir.join("signed-exec");
        let dylib_fixture = fixture_dir.join("signed.dylib");
        let pe_fixture = fixture_dir.join("signed.pe");
        let ps1_fixture = fixture_dir.join("signed.ps1");
        fs::write(&exec_fixture, signed_exec).unwrap();
        fs::write(&dylib_fixture, signed_dylib).unwrap();
        fs::write(&pe_fixture, signed_pe).unwrap();
        fs::write(&ps1_fixture, signed_ps1).unwrap();

        write_executable(
            client,
            &format!(
                "#!/bin/sh\n\
                 set -eu\n\
                 out_dir=\"\"\n\
                 content_type=\"\"\n\
                 file=\"\"\n\
                 for arg in \"$@\"; do\n\
                   case \"$arg\" in\n\
                     -signed-files-dir=*) out_dir=\"${{arg#-signed-files-dir=}}\" ;;\n\
                     -denoted-content-type=*) content_type=\"${{arg#-denoted-content-type=}}\" ;;\n\
                     -*) ;;\n\
                     *) file=\"$arg\" ;;\n\
                   esac\n\
                 done\n\
                 base=\"$(basename \"$file\")\"\n\
                 printf '%s|%s\\n' \"$content_type\" \"$base\" >> '{}'\n\
                 mkdir -p \"$out_dir\"\n\
                 case \"$base\" in\n\
                   idea|launcher) cp '{}' \"$out_dir/$base\" ;;\n\
                   *.dylib|*.jnilib) cp '{}' \"$out_dir/$base\" ;;\n\
                   *.exe|*.dll) cp '{}' \"$out_dir/$base\" ;;\n\
                   *.ps1) cp '{}' \"$out_dir/$base\" ;;\n\
                   *) cp \"$file\" \"$out_dir/$base\" ;;\n\
                 esac\n",
                log_file.display(),
                exec_fixture.display(),
                dylib_fixture.display(),
                pe_fixture.display(),
                ps1_fixture.display(),
            ),
        );
    }

    #[test]
    fn sign_home_mac_signs_loose_jars_zips_preserves_permissions_mtime_and_uses_cache() {
        let dir = TempDir::new();
        let options = write_options(dir.path());
        let credentials = dir.path().join("creds.txt");
        write_credentials(&credentials);

        let unsigned_exec = mach_o(MH_EXECUTE, &MachOSignature::CmsWithoutHardenedRuntime(&mac_signature()));
        let signed_exec = mach_o(MH_EXECUTE, &MachOSignature::Cms(&mac_signature()));
        let unsigned_dylib = mach_o(MH_DYLIB, &MachOSignature::AdHoc);
        let signed_dylib = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
        let other_signed_dylib = {
            let mut bytes = mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature()));
            bytes.extend_from_slice(b"third-party-marker");
            bytes
        };
        let unsigned_dll = pe(None);

        let client = dir.path().join("mock-client.sh");
        let log_file = dir.path().join("calls.log");
        write_mock_client(
            &client,
            &dir.path().join("fixtures"),
            &log_file,
            &signed_exec,
            &signed_dylib,
            &pe(Some(&windows_signature())),
            &powershell_script("Write-Host ok\n", Some(&windows_signature())),
        );

        let populate_home = |root: &Path, extra_root: &Path| {
            // Loose executable without hardened runtime (0o755).
            let launcher = root.join("MacOS/idea");
            fs::create_dir_all(launcher.parent().unwrap()).unwrap();
            fs::write(&launcher, &unsigned_exec).unwrap();
            fs::set_permissions(&launcher, fs::Permissions::from_mode(0o755)).unwrap();

            // Loose unsigned dylib (0o644) + identical copy in extra_root to test SHA-256 deduplication.
            let lib1 = root.join("lib/libfoo.dylib");
            fs::create_dir_all(lib1.parent().unwrap()).unwrap();
            fs::write(&lib1, &unsigned_dylib).unwrap();
            fs::set_permissions(&lib1, fs::Permissions::from_mode(0o644)).unwrap();

            let lib2 = extra_root.join("jbr/lib/libfoo.dylib");
            fs::create_dir_all(lib2.parent().unwrap()).unwrap();
            fs::write(&lib2, &unsigned_dylib).unwrap();
            fs::set_permissions(&lib2, fs::Permissions::from_mode(0o644)).unwrap();

            // Already-signed dylib (must be skipped) + forced already-signed dylib (must be re-signed).
            fs::write(root.join("lib/already.dylib"), &other_signed_dylib).unwrap();
            fs::write(root.join("lib/forced.dylib"), &other_signed_dylib).unwrap();

            // Compressed jar with unsigned Mach-O + Windows dll (dll must be ignored in mac mode).
            write_compressed_jar(
                &root.join("plugins/a/lib/a.jar"),
                &[("native/libfoo.dylib", &unsigned_dylib), ("native/win.dll", &unsigned_dll)],
            );

            // Distribution jar (with __index__) containing unsigned Mach-O.
            write_distribution_jar(
                &root.join("plugins/b/lib/dist.jar"),
                &[("pkg/A.class", b"class"), ("native/libdist.jnilib", &unsigned_dylib)],
            );

            // Plain .zip containing unsigned Mach-O.
            write_compressed_jar(
                &root.join("plugins/c/bundle.zip"),
                &[("inner/libzip.dylib", &unsigned_dylib), ("readme.txt", b"hello")],
            );

            // Already-signed jar (must not be rewritten).
            write_compressed_jar(&root.join("lib/clean.jar"), &[("native/ok.dylib", &signed_dylib)]);
        };

        let home1 = dir.path().join("home1");
        let extra1 = dir.path().join("extra1");
        populate_home(&home1, &extra1);
        let cache_dir = dir.path().join("cache");
        let mtime = 1_700_000_000_u64;

        let summary1 = sign_home(&SignHomeRequest {
            dirs: vec![home1.clone(), extra1],
            kinds: KindFilter::Mac,
            force_paths: vec![std::path::PathBuf::from("lib/forced.dylib")],
            mtime: Some(mtime),
            client: client.clone(),
            options: options.clone(),
            credentials: credentials.clone(),
            cache_dir: Some(cache_dir.clone()),
            verify_signed: true,
        })
        .unwrap();

        // Unique candidates: idea, libfoo.dylib (deduped across home1, extra1, and a.jar!), forced.dylib,
        // libdist.jnilib, libzip.dylib => 5 unique candidates.
        assert_eq!(summary1.unique_candidates, 5);
        assert_eq!(summary1.cache_hits, 0);
        assert_eq!(count_lines(&log_file), 5);
        assert_eq!(summary1.signed_loose_files.len(), 4);
        assert_eq!(summary1.rewritten_archives.len(), 3);
        assert_eq!(summary1.signed_archive_entries.len(), 3);

        // Verify permissions preserved.
        assert_eq!(fs::metadata(home1.join("MacOS/idea")).unwrap().permissions().mode() & 0o777, 0o755);
        assert_eq!(
            fs::metadata(home1.join("lib/libfoo.dylib")).unwrap().permissions().mode() & 0o777,
            0o644
        );

        // Verify mtime set on rewritten files and archives.
        let expected_time = UNIX_EPOCH + Duration::from_secs(mtime);
        assert_eq!(fs::metadata(home1.join("MacOS/idea")).unwrap().modified().unwrap(), expected_time);
        assert_eq!(
            fs::metadata(home1.join("plugins/a/lib/a.jar")).unwrap().modified().unwrap(),
            expected_time
        );
        assert_eq!(
            fs::metadata(home1.join("plugins/c/bundle.zip")).unwrap().modified().unwrap(),
            expected_time
        );

        // Verify contents signed, already.dylib untouched, forced.dylib re-signed, clean.jar untouched.
        assert!(matches!(
            nativesig::state(Kind::Mac, &fs::read(home1.join("MacOS/idea")).unwrap()).unwrap(),
            State::Signed(_)
        ));
        assert_eq!(fs::read(home1.join("lib/already.dylib")).unwrap(), other_signed_dylib);
        assert_eq!(fs::read(home1.join("lib/forced.dylib")).unwrap(), signed_dylib);

        assert_eq!(
            read_zip_entry(&home1.join("plugins/a/lib/a.jar"), "native/libfoo.dylib"),
            (signed_dylib.clone(), CompressionMethod::Deflated)
        );
        assert_eq!(read_zip_entry(&home1.join("plugins/a/lib/a.jar"), "native/win.dll").0, unsigned_dll);
        assert_eq!(
            read_zip_entry(&home1.join("plugins/c/bundle.zip"), "inner/libzip.dylib"),
            (signed_dylib.clone(), CompressionMethod::Deflated)
        );
        // Distribution jar must still carry rebuilt __index__.
        let dist_jar = jarpack::Jar::open(&home1.join("plugins/b/lib/dist.jar")).unwrap();
        assert!(dist_jar.entries().any(|entry| entry.name == "native/libdist.jnilib"));

        // Second run on a fresh copy with the same --cache-dir must serve 100% from cache (0 new client calls).
        let home2 = dir.path().join("home2");
        let extra2 = dir.path().join("extra2");
        populate_home(&home2, &extra2);
        let summary2 = sign_home(&SignHomeRequest {
            dirs: vec![home2.clone(), extra2],
            kinds: KindFilter::Mac,
            force_paths: vec![std::path::PathBuf::from("lib/forced.dylib")],
            mtime: Some(mtime),
            client,
            options,
            credentials,
            cache_dir: Some(cache_dir),
            verify_signed: true,
        })
        .unwrap();
        assert_eq!(summary2.unique_candidates, 5);
        assert_eq!(summary2.cache_hits, 5);
        assert_eq!(count_lines(&log_file), 5);
        assert_eq!(fs::read(home2.join("MacOS/idea")).unwrap(), signed_exec);
    }

    #[test]
    fn sign_home_windows_signs_loose_pe_powershell_and_force_paths() {
        let dir = TempDir::new();
        let options = write_options(dir.path());
        let credentials = dir.path().join("creds.txt");
        write_credentials(&credentials);

        let unsigned_pe = pe(None);
        let signed_pe = pe(Some(&windows_signature()));
        let other_signed_pe = pe(Some(&windows_other_signature()));
        let unsigned_ps1 = powershell_script("Write-Host 'hello'\n", None);
        let signed_ps1 = powershell_script("Write-Host 'hello'\n", Some(&windows_signature()));

        let client = dir.path().join("mock-client.sh");
        let log_file = dir.path().join("calls.log");
        write_mock_client(
            &client,
            &dir.path().join("fixtures"),
            &log_file,
            &mach_o(MH_EXECUTE, &MachOSignature::Cms(&mac_signature())),
            &mach_o(MH_DYLIB, &MachOSignature::Cms(&mac_signature())),
            &signed_pe,
            &signed_ps1,
        );

        let home = dir.path().join("win-home");
        fs::create_dir_all(home.join("bin/sub")).unwrap();
        fs::create_dir_all(home.join("lib")).unwrap();
        fs::create_dir_all(home.join("scripts")).unwrap();

        // bin/ files: already-signed exe (forced via --force-path=bin) + unsigned ps1 + non-signable .properties.
        fs::write(home.join("bin/idea64.exe"), &other_signed_pe).unwrap();
        fs::write(home.join("bin/sub/tool.ps1"), &unsigned_ps1).unwrap();
        fs::write(home.join("bin/idea.properties"), b"key=value\n").unwrap();

        // Outside bin/: unsigned dll (signed), already-signed dll (skipped), forced absolute dll (re-signed),
        // ps1 outside bin (skipped), jar with unsigned dll (must not be rewritten in Windows mode).
        fs::write(home.join("lib/unsigned.dll"), &unsigned_pe).unwrap();
        fs::write(home.join("lib/already.dll"), &other_signed_pe).unwrap();
        let forced_abs_dll = home.join("lib/forced-abs.dll");
        fs::write(&forced_abs_dll, &other_signed_pe).unwrap();
        fs::write(home.join("scripts/ignored.ps1"), &unsigned_ps1).unwrap();
        write_compressed_jar(&home.join("lib/app.jar"), &[("native/inner.dll", &unsigned_pe)]);

        let summary = sign_home(&SignHomeRequest {
            dirs: vec![home.clone()],
            kinds: KindFilter::Windows,
            force_paths: vec![std::path::PathBuf::from("bin"), forced_abs_dll.clone()],
            mtime: None,
            client,
            options,
            credentials,
            cache_dir: None,
            verify_signed: true,
        })
        .unwrap();

        assert_eq!(summary.signed_loose_files.len(), 4);
        assert_eq!(summary.rewritten_archives.len(), 0);
        assert_eq!(fs::read(home.join("bin/idea64.exe")).unwrap(), signed_pe);
        assert_eq!(fs::read(home.join("bin/sub/tool.ps1")).unwrap(), signed_ps1);
        assert_eq!(fs::read(home.join("bin/idea.properties")).unwrap(), b"key=value\n");
        assert_eq!(fs::read(home.join("lib/unsigned.dll")).unwrap(), signed_pe);
        assert_eq!(fs::read(home.join("lib/already.dll")).unwrap(), other_signed_pe);
        assert_eq!(fs::read(&forced_abs_dll).unwrap(), signed_pe);
        assert_eq!(fs::read(home.join("scripts/ignored.ps1")).unwrap(), unsigned_ps1);
        assert_eq!(read_zip_entry(&home.join("lib/app.jar"), "native/inner.dll").0, unsigned_pe);

        // Verify PowerShell content type was used for .ps1.
        let calls = fs::read_to_string(&log_file).unwrap();
        assert!(calls.contains("application/x-powershell|tool.ps1"), "{calls}");
        assert!(calls.contains("application/x-exe|idea64.exe"), "{calls}");
    }

    #[test]
    fn sign_home_rejects_unsigned_output_unless_allow_unsigned() {
        let dir = TempDir::new();
        let options = write_options(dir.path());
        let credentials = dir.path().join("creds.txt");
        write_credentials(&credentials);

        let unsigned_exec = mach_o(MH_EXECUTE, &MachOSignature::AdHoc);
        // Client returns an executable with CMS signature but WITHOUT hardened runtime (CS_RUNTIME).
        let no_runtime_exec = mach_o(MH_EXECUTE, &MachOSignature::CmsWithoutHardenedRuntime(&mac_signature()));

        let client = dir.path().join("bad-client.sh");
        let log_file = dir.path().join("calls.log");
        write_mock_client(
            &client,
            &dir.path().join("fixtures"),
            &log_file,
            &no_runtime_exec,
            &mach_o(MH_DYLIB, &MachOSignature::AdHoc),
            &pe(None),
            &powershell_script("x\n", None),
        );

        let home = dir.path().join("home");
        fs::create_dir_all(home.join("MacOS")).unwrap();
        let launcher = home.join("MacOS/idea");
        let mut f = File::create(&launcher).unwrap();
        f.write_all(&unsigned_exec).unwrap();

        let err = format!(
            "{:#}",
            sign_home(&SignHomeRequest {
                dirs: vec![home.clone()],
                kinds: KindFilter::Mac,
                force_paths: Vec::new(),
                mtime: None,
                client: client.clone(),
                options: options.clone(),
                credentials: credentials.clone(),
                cache_dir: None,
                verify_signed: true,
            })
            .unwrap_err()
        );
        assert!(err.contains("signing client returned an unsigned file"), "{err}");
        // Original file must not be corrupted when verification fails.
        assert_eq!(fs::read(&launcher).unwrap(), unsigned_exec);

        // With verify_signed: false (--allow-unsigned), it succeeds.
        let summary = sign_home(&SignHomeRequest {
            dirs: vec![home],
            kinds: KindFilter::Mac,
            force_paths: Vec::new(),
            mtime: None,
            client,
            options,
            credentials,
            cache_dir: None,
            verify_signed: false,
        })
        .unwrap();
        assert_eq!(summary.signed_loose_files.len(), 1);
        assert_eq!(fs::read(&launcher).unwrap(), no_runtime_exec);
    }
}
