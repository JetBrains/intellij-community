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

    select(&home, &stable_zip, &stable_tsv, &bin_zip, &bin_tsv).unwrap();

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
    select_files(&files, &stable_zip, &stable_tsv, &bin_zip, &bin_tsv).unwrap();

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
