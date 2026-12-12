// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::PathBuf;

use distpath::INDEX_FILE_NAME;
use platform::{Os, Platform};

use crate::natives::{NativeFile, Target, native_entries, plan};
use crate::reader::Jar;
use crate::tests::testjar::{
    Scratch, entry, entry_names, is_library, module_source, pack, pack_error, parse_recipe, raw, read_entry, write_raw_jar, write_zip_jar,
};
use crate::{MergeSpec, NativeSpec, Source, nativelib};

/// A native library as `JarPackager` sees one. It is a jar with a Maven name and one native per platform under a
/// common prefix. It also has a class that must stay in the jar.
fn native_library_source(scratch: &Scratch) -> PathBuf {
    write_zip_jar(
        scratch,
        "foo-1.2.3.jar",
        &[
            entry("com/x/Foo.class", "class bytes"),
            entry("com/x/darwin-aarch64/libfoo.dylib", "mac arm"),
            entry("com/x/linux-x86-64/libfoo.so", "linux x64"),
            entry("com/x/win32-x86-64/foo.dll", "windows x64"),
        ],
    )
}

fn reservation(lib: &str) -> NativeSpec {
    NativeSpec { lib_name: lib.into() }
}

fn spec(output: impl Into<PathBuf>, native: Option<NativeSpec>, sources: Vec<Source>) -> MergeSpec {
    MergeSpec {
        output: output.into(),
        native,
        sources,
        ..MergeSpec::default()
    }
}

fn target(token: &str) -> Target {
    Target::Platform(Platform::parse(token).unwrap())
}

/// The relative path and the mode of each file of a plan.
fn layout(files: &[NativeFile]) -> Vec<(&str, u32)> {
    files.iter().map(|file| (file.relative_path.as_str(), file.mode)).collect()
}

#[test]
fn parse_flag_file_takes_the_native_library_alone() {
    let scratch = Scratch::new();
    let spec = parse_recipe(
        &scratch,
        "output=out/a.jar\nnative-lib=jna\nlibrary=lib/jna-5.14.0.jar\nmodule=mod/a.jar\n",
    )
    .unwrap();
    assert_eq!(spec.native, Some(reservation("jna")));
    assert!(
        is_library(&spec.sources[0]) && !is_library(&spec.sources[1]),
        "`library=` alone marks a library source"
    );
    for (name, lines) in [
        (
            "a tree",
            "output=out/a.jar\nnative-tree=out/native\nnative-lib=jna\nlibrary=lib/jna-5.14.0.jar\n",
        ),
        (
            "a variant",
            "output=out/a.jar\nnative-variant=darwin_aarch64\nnative-lib=jna\nlibrary=lib/jna-5.14.0.jar\n",
        ),
        (
            "a lib twice",
            "output=out/a.jar\nnative-lib=jna\nnative-lib=jna\nlibrary=lib/jna-5.14.0.jar\n",
        ),
        ("an empty lib", "output=out/a.jar\nnative-lib=\nlibrary=lib/jna-5.14.0.jar\n"),
        (
            "a reservation and rejected natives",
            "output=out/a.jar\nreject-native-entries=true\nnative-lib=jna\nlibrary=lib/jna-5.14.0.jar\n",
        ),
        (
            "a lib before any output",
            "native-lib=jna\noutput=out/a.jar\nlibrary=lib/jna-5.14.0.jar\n",
        ),
    ] {
        assert!(
            parse_recipe(&scratch, lines).is_err(),
            "{name}: accepted a recipe that says one thing and packs another"
        );
    }
}

#[test]
fn the_reservation_leaves_every_native_out_of_the_jar() {
    let scratch = Scratch::new();
    let library = native_library_source(&scratch);
    let module = module_source(&scratch, "module.jar");
    let recipe = spec(
        "intellij.libraries.foo.jar",
        Some(reservation("foo")),
        vec![Source::library(&library), Source::module(&module)],
    );
    let (data, duplicates) = pack(&scratch, recipe);
    assert!(duplicates.is_empty(), "no source shares a name, got {duplicates:?}");
    // Every native is out of the jar: JarPackager leaves them all out of a native library.
    assert_eq!(
        entry_names(&data),
        [
            "com/x/Foo.class",
            "com/example/Service.class",
            "com/example/nested/Inner.class",
            "messages/Bundle.properties",
            "__index__",
        ]
    );
    // And out of the index, whose payload ends with the names it indexes.
    let index = read_index_bytes(&data);
    assert!(contains(&index, b"com/x/Foo.class") && !contains(&index, b"libfoo") && !contains(&index, b"foo.dll"));
    // The jar is the one the library without its natives produces, byte for byte. A reserved native leaves no header,
    // no data and no index record. That is the shape pluginpack proved against JarPackager.
    let without_natives = write_zip_jar(&scratch, "foo-1.2.3.jar", &[entry("com/x/Foo.class", "class bytes")]);
    let plain_sources = vec![Source::library(&without_natives), Source::module(&module)];
    let (plain, _) = pack(&scratch, spec("intellij.libraries.foo.jar", None, plain_sources));
    assert_eq!(
        data, plain,
        "the reservation changed the jar bytes against the library without its natives"
    );

    let missing = spec(
        scratch.dir().join("out.jar"),
        Some(reservation("bar")),
        vec![Source::library(&library), Source::module(&module)],
    );
    assert!(missing.pack().is_err(), "packed a reservation of a library that no source is");
}

fn read_index_bytes(data: &[u8]) -> Vec<u8> {
    use std::io::Read;
    let mut archive = crate::tests::testjar::open_packed(data);
    let mut file = archive.by_name(INDEX_FILE_NAME).unwrap();
    let mut content = Vec::new();
    file.read_to_end(&mut content).unwrap();
    content
}

fn contains(haystack: &[u8], needle: &[u8]) -> bool {
    haystack.windows(needle.len()).any(|window| window == needle)
}

#[test]
fn the_reservation_refuses_what_would_leave_a_native_in_the_jar() {
    let scratch = Scratch::new();
    let library_jar = native_library_source(&scratch);
    let classes_only = write_zip_jar(&scratch, "bar-2.0.jar", &[entry("com/bar/Bar.class", "class")]);
    let module_with_native = write_zip_jar(
        &scratch,
        "module.jar",
        &[
            entry("com/example/Service.class", "class"),
            entry("com/example/linux-x86-64/libmodule.so", "a native of its own"),
        ],
    );
    let library_with_native = write_zip_jar(&scratch, "other-3.0.jar", &[entry("com/other/darwin/libother.dylib", "native")]);
    let native_file = scratch.file("libfile.so", b"native");
    for (name, lib, sources, want) in [
        (
            "no library source of the native library",
            "foo",
            vec![Source::library(&classes_only)],
            "no library source",
        ),
        (
            "a module output named like the native library",
            "foo",
            vec![Source::module(&library_jar)],
            "no library source",
        ),
        (
            "two library sources of the native library",
            "foo",
            vec![Source::library(&library_jar), Source::library(&library_jar)],
            "two library sources",
        ),
        (
            "a native library without a native",
            "bar",
            vec![Source::library(&classes_only)],
            "no native entry",
        ),
        (
            "a native in a module output",
            "foo",
            vec![Source::library(&library_jar), Source::module(&module_with_native)],
            "contains native entry com/example/linux-x86-64/libmodule.so outside the native library foo",
        ),
        (
            "a native in another library",
            "foo",
            vec![Source::library(&library_jar), Source::library(&library_with_native)],
            "contains native entry com/other/darwin/libother.dylib outside the native library foo",
        ),
        (
            "a native as a file source",
            "foo",
            vec![Source::library(&library_jar), Source::file("com/x/libfile.so", &native_file)],
            "outside the native library foo",
        ),
        (
            "an empty library name",
            "",
            vec![Source::library(&library_jar)],
            "incomplete native reservation",
        ),
    ] {
        let error = pack_error(&spec(scratch.dir().join("out.jar"), Some(reservation(lib)), sources));
        assert!(error.contains(want), "{name}: error = {error}, want {want:?}");
    }
    // The one combination the flag file refuses is refused by a spec made by hand as well.
    let recipe = MergeSpec {
        reject_native_entries: true,
        ..spec(
            scratch.dir().join("out.jar"),
            Some(reservation("foo")),
            vec![Source::library(&library_jar)],
        )
    };
    let error = pack_error(&recipe);
    assert!(
        error.contains("cannot be combined"),
        "error = {error}, want the combination refused"
    );
}

#[test]
fn a_recipe_without_the_reservation_keeps_the_natives() {
    // A library with natives packed *without* the reservation keeps them. The golden digests hold that too.
    let scratch = Scratch::new();
    let library_jar = native_library_source(&scratch);
    let (data, _) = pack(&scratch, spec("intellij.example.jar", None, vec![Source::library(&library_jar)]));
    assert!(
        entry_names(&data).iter().any(|name| name == "com/x/darwin-aarch64/libfoo.dylib"),
        "a native was lost"
    );
    assert_eq!(read_entry(&data, "com/x/darwin-aarch64/libfoo.dylib"), "mac arm");
}

#[test]
fn native_entries_are_the_reserved_names_in_jar_order() {
    let scratch = Scratch::new();
    let library = write_raw_jar(
        &scratch,
        "foo-1.2.3.jar",
        &[
            raw("com/x/Foo.class", "class bytes"),
            raw("com/x/linux-x86-64/libfoo.so", "linux x64"),
            // The library filter drops the `native/` directory, so the merge keeps nothing of it and reserves nothing.
            raw("native/linux-x86-64/libbar.so", "dropped"),
            raw("com/x/darwin-aarch64/libfoo.dylib", "mac arm"),
            raw("META-INF/x/linux-x86-64/libbaz.so.sha256", "not a native"),
            raw("com/x/linux-x86-64/libfoo.so", "a second record of one name"),
        ],
    );
    let jar = Jar::open(&library).unwrap();
    let names: Vec<&str> = native_entries(&jar).iter().map(|entry| entry.name).collect();
    assert_eq!(names, ["com/x/linux-x86-64/libfoo.so", "com/x/darwin-aarch64/libfoo.dylib"]);
}

#[test]
fn plan_takes_the_files_of_one_platform() {
    let entries = [
        "com/x/darwin-aarch64/libfoo.dylib",
        "com/x/linux-x86-64/libfoo.so",
        "com/x/win32-x86-64/foo.dll",
    ];
    let files = plan("foo", &entries, target("linux_x64")).unwrap();
    assert_eq!(
        files,
        [NativeFile {
            entry_name: "com/x/linux-x86-64/libfoo.so".into(),
            relative_path: "linux-x86-64/libfoo.so".into(),
            mode: 0o644,
        }]
    );
    // A Windows-only native planned for macOS gives an empty plan, not an error.
    assert_eq!(plan("foo", &["com/x/win32-x86-64/foo.dll"], target("darwin_aarch64")).unwrap(), []);
    // `Target::All` takes every OS and every architecture, in the order of the entries.
    let all = plan("foo", &entries, Target::All).unwrap();
    assert_eq!(
        layout(&all),
        [
            ("darwin-aarch64/libfoo.dylib", 0o644),
            ("linux-x86-64/libfoo.so", 0o644),
            ("win32-x86-64/foo.dll", 0o644),
        ]
    );
}

#[test]
fn plan_lays_the_files_out_per_library() {
    // jna files go under the JVM architecture directory and not under their own.
    let jna = [
        "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib",
        "com/sun/jna/darwin-x86-64/libjnidispatch.jnilib",
        "com/sun/jna/linux-x86-64/libjnidispatch.so",
        "com/sun/jna/win32-x86-64/jnidispatch.dll",
    ];
    assert_eq!(
        layout(&plan("jna", &jna, target("darwin_aarch64")).unwrap()),
        [("aarch64/libjnidispatch.jnilib", 0o644)]
    );
    assert_eq!(
        layout(&plan("jna", &jna, Target::All).unwrap()),
        [
            ("aarch64/libjnidispatch.jnilib", 0o644),
            ("amd64/libjnidispatch.jnilib", 0o644),
            ("amd64/libjnidispatch.so", 0o644),
            ("amd64/jnidispatch.dll", 0o644),
        ]
    );
    // skiko keeps the file name alone.
    let skiko = ["libskiko-macos-arm64.dylib", "skiko-windows-x64.dll", "icudtl.dat"];
    assert_eq!(
        layout(&plan("skiko-awt-runtime-all", &skiko, target("windows_x64")).unwrap()),
        [("skiko-windows-x64.dll", 0o644), ("icudtl.dat", 0o644)]
    );
}

#[test]
fn plan_marks_a_posix_file_without_an_extension_executable() {
    let pty4j = [
        "resources/com/pty4j/native/darwin/libpty.dylib",
        "resources/com/pty4j/native/darwin/pty4j-unix-spawn-helper",
        "resources/com/pty4j/native/linux/x86-64/pty4j-unix-spawn-helper",
        "resources/com/pty4j/native/win/x86-64/winpty.dll",
        "resources/com/pty4j/native/win/x86-64/winpty-agent.exe",
    ];
    // A universal macOS file serves both architectures.
    for token in ["darwin_x64", "darwin_aarch64"] {
        assert_eq!(
            layout(&plan("pty4j", &pty4j, target(token)).unwrap()),
            [("darwin/libpty.dylib", 0o644), ("darwin/pty4j-unix-spawn-helper", 0o755)],
            "{token}"
        );
    }
    assert_eq!(
        layout(&plan("pty4j", &pty4j, target("windows_x64")).unwrap()),
        [("win/x86-64/winpty.dll", 0o644), ("win/x86-64/winpty-agent.exe", 0o644)]
    );
    // Under `Target::All` the OS of each entry gives its mode.
    let all = plan("pty4j", &pty4j, Target::All).unwrap();
    assert_eq!(
        layout(&all),
        [
            ("darwin/libpty.dylib", 0o644),
            ("darwin/pty4j-unix-spawn-helper", 0o755),
            ("linux/x86-64/pty4j-unix-spawn-helper", 0o755),
            ("win/x86-64/winpty.dll", 0o644),
            ("win/x86-64/winpty-agent.exe", 0o644),
        ]
    );
    assert!(nativelib::is_executable(Os::Linux, "pty4j-unix-spawn-helper") && !nativelib::is_executable(Os::Windows, "helper"));
}

/// `unpackNativeLibraries` keeps the async-profiler agents of every platform, because the profiler copies the agent of
/// a remote target to that machine. So the plan of each platform holds all of them, with the async-profiler layout.
#[test]
fn plan_keeps_the_async_profiler_agents_of_every_platform() {
    let profiler = [
        "binaries/linux/libasyncProfiler.so",
        "binaries/linux-aarch64/libasyncProfiler.so",
        "binaries/macos/libasyncProfiler.dylib",
        "binaries/windows/libasyncProfiler.dll",
        "binaries/windows-aarch64/libasyncProfiler.dll",
    ];
    let want = [
        ("amd64/libasyncProfiler.so", 0o644),
        ("aarch64/libasyncProfiler.so", 0o644),
        ("libasyncProfiler.dylib", 0o644),
        ("amd64/libasyncProfiler.dll", 0o644),
        ("aarch64/libasyncProfiler.dll", 0o644),
    ];
    for target in [
        target("linux_x64"),
        target("darwin_aarch64"),
        target("windows_aarch64"),
        Target::All,
    ] {
        assert_eq!(layout(&plan("async-profiler", &profiler, target).unwrap()), want, "{target:?}");
    }
}

#[test]
fn plan_refuses_an_unsafe_path_and_two_entries_of_one_path() {
    let error = plan("foo", &["com/x/linux-x86-64/../../evil.so"], target("linux_x64")).unwrap_err();
    assert!(format!("{error:#}").contains("unsafe entry name"), "{error:#}");
    // async-profiler puts a file under its architecture directory. Two entries of one architecture under two spellings
    // of the platform directory would land on one path, and the second would win silently.
    let error = plan(
        "async-profiler",
        &[
            "bin/darwin-aarch64/libasyncProfiler.dylib",
            "bin/darwin/aarch64/libasyncProfiler.dylib",
        ],
        target("darwin_aarch64"),
    )
    .unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        "two native entries select \"aarch64/libasyncProfiler.dylib\": bin/darwin-aarch64/libasyncProfiler.dylib and \
         bin/darwin/aarch64/libasyncProfiler.dylib"
    );
    let error = plan("foo", &["a/linux-x64/libx.so", "b/linux-x64/libx.so"], target("linux_x64")).unwrap_err();
    assert!(format!("{error:#}").contains("common path prefix"), "{error:#}");
}
