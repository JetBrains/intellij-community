// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::ffi::OsString;
use std::fs::{self, File};
use std::io::Read as _;
use std::path::{Path, PathBuf};

use testkit::{TempDir, read_text, require_absent, require_error, write_file};
use walkdir::WalkDir;

use crate::execute;
use crate::test_support::{write_jar, write_keymaps, write_pool};

const BUILD: &str = "271.4694";

/// The auto-upload list of the fixture: `intellij.tool` goes to `auto-uploading/` for the product `JB`.
const AUTOUPLOAD: &str = "+JB:intellij.tool\nintellij.unknown\n";

/// The inputs of one run: the index, the root, the build number, the auto-upload list and the keymaps.
struct Inputs {
    index: PathBuf,
    root: PathBuf,
    build_number: PathBuf,
    autoupload: PathBuf,
    keymaps: PathBuf,
}

/// Writes a pool `//<package>:pool` of the plugin directory `directory` below `root`, with one main jar and the stamps file
/// `stamps`.
fn write_simple_pool(root: &Path, package: &str, directory: &str, descriptor: &str, stamps: &str) {
    let package = root.join(package);
    write_jar(
        &package.join(format!("pool/{directory}/lib/{directory}.jar")),
        &[("META-INF/plugin.xml", descriptor)],
    );
    write_file(
        package.join("pool.context-plugins.txt"),
        format!("{directory}/lib/{directory}.jar\tpool/{directory}/lib/{directory}.jar\n"),
    );
    write_file(package.join("pool.context-plugin-executables.txt"), "");
    write_file(package.join("pool.context-plugin-stamps.txt"), stamps);
}

/// An installer plugin index of two pools below `directory`, as `bazel run` lays out the runfiles of the main repository:
/// the pool of [`write_pool`] for every platform, and a pool of the plugin directory `second` for one platform.
fn write_inputs(directory: &Path) -> Inputs {
    let root = directory.join("runfiles/_main");
    write_pool(&root.join("build"));
    write_simple_pool(
        &root,
        "other",
        "second",
        "<idea-plugin><id>com.example.second</id><name>Second</name><version>2.0-mac</version><vendor>V</vendor></idea-plugin>",
        "intellij.second\t-mac-arm64\tEXACT\n",
    );
    let index = directory.join("installer_plugin_index.tsv");
    write_file(
        &index,
        "intellij.second\tsecond\t//other:pool\tdarwin_aarch64\nintellij.tool\ttool\t//build:pool\t\n",
    );
    let build_number = directory.join("build_number.txt");
    write_file(&build_number, format!("{BUILD}\n"));
    let autoupload = directory.join("plugins-autoupload.txt");
    write_file(&autoupload, AUTOUPLOAD);
    let keymaps = directory.join("keymaps");
    write_keymaps(&keymaps);
    Inputs {
        index,
        root,
        build_number,
        autoupload,
        keymaps,
    }
}

fn published_plugins(inputs: &Inputs, out: &Path, extra: &[String]) -> anyhow::Result<u8> {
    let mut arguments = vec![
        format!("--index={}", inputs.index.display()),
        format!("--root={}", inputs.root.display()),
        format!("--build-number={}", inputs.build_number.display()),
        "--compatible-build-range=NEWER_WITH_SAME_BASELINE".to_owned(),
        "--product-code=JB".to_owned(),
        format!("--autoupload={}", inputs.autoupload.display()),
        format!("--keymaps={}", inputs.keymaps.display()),
        format!("--out={}", out.display()),
        format!("--manifest={}.tsv", out.display()),
    ];
    arguments.extend_from_slice(extra);
    execute(arguments.iter().map(OsString::from)).map(|()| 0)
}

/// The files below `directory`, relative and in slash form, sorted.
fn files(directory: &Path) -> Vec<String> {
    let mut result: Vec<String> = WalkDir::new(directory)
        .into_iter()
        .map(Result::unwrap)
        .filter(|entry| entry.file_type().is_file())
        .map(|entry| {
            let relative = entry.path().strip_prefix(directory).unwrap();
            relative.to_string_lossy().replace('\\', "/")
        })
        .collect();
    result.sort();
    result
}

/// The layout holds the zips with their versions, the block maps, the keymap plugins and two `plugins.xml`. Two inputs
/// of the same content below two roots give the same bytes, so a file holds no path of the host and no time.
#[test]
fn the_layout_has_the_versioned_zips_the_block_maps_the_keymaps_and_two_plugins_xml() {
    let temporary = TempDir::new();
    let inputs = write_inputs(&temporary.path().join("first"));
    let out = temporary.path().join("published");
    assert_eq!(published_plugins(&inputs, &out, &[]).unwrap(), 0);
    let names = files(&out);
    assert_eq!(
        names,
        [
            "auto-uploading/DefaultforGNOMEKeymap.zip",
            "auto-uploading/DefaultforKDEKeymap.zip",
            "auto-uploading/DefaultforXWinKeymap.zip",
            "auto-uploading/EmacsKeymap.zip",
            "auto-uploading/SublimeTextKeymap.zip",
            "auto-uploading/macOSKeymap.zip",
            "auto-uploading/plugins.xml",
            "auto-uploading/tool-271.4694.0.zip",
            "auto-uploading/tool-271.4694.0.zip.blockmap.zip",
            "auto-uploading/tool-271.4694.0.zip.hash.json",
            "plugins.xml",
            "second-271.4694.0-mac-arm64.zip",
            "second-271.4694.0-mac-arm64.zip.blockmap.zip",
            "second-271.4694.0-mac-arm64.zip.hash.json",
        ]
    );
    assert_eq!(
        read_text(temporary.path().join("published.tsv")),
        "intellij.second\tsecond\tdarwin_aarch64\tsecond-271.4694.0-mac-arm64.zip\nintellij.tool\ttool\t\tauto-uploading/tool-271.4694.0.zip\n"
    );

    let root_xml = read_text(out.join("plugins.xml"));
    for url in [
        "auto-uploading/tool-271.4694.0.zip",
        "second-271.4694.0-mac-arm64.zip",
        "auto-uploading/EmacsKeymap.zip",
    ] {
        assert!(root_xml.contains(&format!("<download-url>{url}</download-url>")), "{root_xml}");
    }
    assert!(root_xml.contains("<name>Emacs Keymap</name>"), "{root_xml}");
    assert!(
        root_xml.contains("<idea-version since-build=\"271\" until-build=\"271.4694\"/>"),
        "{root_xml}"
    );
    let size = fs::metadata(out.join("auto-uploading/tool-271.4694.0.zip")).unwrap().len();
    assert!(root_xml.contains(&format!("<idea-plugin size=\"{size}\">")), "{root_xml}");
    let uploaded_xml = read_text(out.join("auto-uploading/plugins.xml"));
    assert!(
        uploaded_xml.contains("<download-url>tool-271.4694.0.zip</download-url>"),
        "{uploaded_xml}"
    );
    assert!(
        uploaded_xml.contains("<download-url>EmacsKeymap.zip</download-url>"),
        "{uploaded_xml}"
    );
    assert!(!uploaded_xml.contains("second"), "{uploaded_xml}");
    let mut archive = zip::ZipArchive::new(File::open(out.join("auto-uploading/tool-271.4694.0.zip")).unwrap()).unwrap();
    assert_eq!(archive.by_name("tool/native/bin/tool").unwrap().unix_mode().unwrap() & 0o777, 0o755);

    // The main jar states the version and the range. A plugin without a stated range takes the range of the option, and
    // the stated version of the pool gives way to the stamp. Every other entry keeps its bytes.
    assert_eq!(
        jar_descriptor(&mut archive, "tool/lib/tool.jar"),
        "<idea-plugin>\n  <id>Plugin9</id>\n  <idea-version since-build=\"271.4694\" until-build=\"271.*\" />\n  <name>Second</name>\n  <version>271.4694.0</version>\n  <vendor>JetBrains</vendor>\n</idea-plugin>"
    );
    let mut other = Vec::new();
    archive.by_name("tool/lib/other.jar").unwrap().read_to_end(&mut other).unwrap();
    assert_eq!(other, fs::read(inputs.root.join("build/pool/tool/lib/other.jar")).unwrap());
    // A stated range wins over the option, and the suffix follows the version.
    let mut second = zip::ZipArchive::new(File::open(out.join("second-271.4694.0-mac-arm64.zip")).unwrap()).unwrap();
    let descriptor = jar_descriptor(&mut second, "second/lib/second.jar");
    assert!(descriptor.contains("<version>271.4694.0-mac-arm64</version>"), "{descriptor}");
    assert!(
        descriptor.contains("<idea-version since-build=\"271.4694\" until-build=\"271.4694\""),
        "{descriptor}"
    );

    let inputs = write_inputs(&temporary.path().join("second/elsewhere"));
    let again = temporary.path().join("again");
    assert_eq!(published_plugins(&inputs, &again, &[]).unwrap(), 0);
    for name in names {
        assert_eq!(fs::read(out.join(&name)).unwrap(), fs::read(again.join(&name)).unwrap(), "{name}");
    }
}

/// A pool label of another repository, a root without the pool, a plugin without stamps and two lines of one zip fail
/// before the output directory exists. An output directory that holds a file fails too.
#[test]
fn the_layout_refuses_a_foreign_label_a_missing_pool_no_stamps_one_zip_twice_and_a_non_empty_output() {
    let temporary = TempDir::new();
    let mut inputs = write_inputs(temporary.path());
    let out = temporary.path().join("published");
    let root = inputs.root.clone();
    inputs.root = temporary.path().join("runfiles");
    require_error(published_plugins(&inputs, &out, &[]), "has no manifest");
    inputs.root = root;

    write_file(&inputs.index, "intellij.tool\ttool\t@community//build:pool\t\n");
    require_error(
        published_plugins(&inputs, &out, &[]),
        "the pool label @community//build:pool of the plugin index is not //<package>:<name>",
    );
    write_file(&inputs.index, "intellij.tool\ttool\t//build:pool\n");
    require_error(published_plugins(&inputs, &out, &[]), "has 3 fields, not 4");
    write_file(
        &inputs.index,
        "intellij.second\tsecond\t//other:pool\tdarwin_aarch64\nintellij.second\tsecond\t//other:pool\tlinux_x64\n",
    );
    require_error(
        published_plugins(&inputs, &out, &[]),
        "two lines of the plugin index write second-271.4694.0-mac-arm64.zip; the second one is intellij.second of the platform 'linux_x64'",
    );
    write_simple_pool(
        &inputs.root,
        "plain",
        "plain",
        "<idea-plugin><id>p</id><name>P</name><vendor>V</vendor></idea-plugin>",
        "intellij.other\t\t\n",
    );
    write_file(&inputs.index, "intellij.plain\tplain\t//plain:pool\t\n");
    require_error(published_plugins(&inputs, &out, &[]), "has no line of the plugin intellij.plain");
    write_file(
        inputs.root.join("plain/pool.context-plugin-stamps.txt"),
        "intellij.plain\t\tRESTRICTED_TO_SAME_RELEASE\n",
    );
    require_error(
        published_plugins(&inputs, &out, &[]),
        "the compatible build range 'RESTRICTED_TO_SAME_RELEASE' is not supported",
    );
    require_absent(&out);

    write_file(&inputs.index, "intellij.tool\ttool\t//build:pool\t\n");
    write_file(out.join("notes.txt"), "user data");
    require_error(published_plugins(&inputs, &out, &[]), "is not empty");
    assert_eq!(read_text(out.join("notes.txt")), "user data");
}

/// `META-INF/plugin.xml` of the jar `name` of the plugin zip `archive`.
fn jar_descriptor(archive: &mut zip::ZipArchive<File>, name: &str) -> String {
    let mut bytes = Vec::new();
    archive.by_name(name).unwrap().read_to_end(&mut bytes).unwrap();
    let mut jar = zip::ZipArchive::new(std::io::Cursor::new(bytes)).unwrap();
    let mut text = String::new();
    jar.by_name("META-INF/plugin.xml").unwrap().read_to_string(&mut text).unwrap();
    text
}

#[test]
fn the_main_index_and_bundle_descriptors_keep_the_bundle_after_the_signed_files() {
    let temporary = TempDir::new();
    let root = temporary.path();
    let inputs = write_inputs(root);
    let manifest = root.join("bundles.json");
    write_file(
        &manifest,
        serde_json::json!({
            "bundles": [{
                "id": "tools", "included": ["com.example.second"], "recommended": ["com.example.tool"],
                "iconSvg": "icons/tools.svg", "productCode": "JB"
            }]
        })
        .to_string(),
    );
    write_file(
        root.join("bundles.properties"),
        "vendor=Example\ntools.name=Tools & More\ntools.description=Set up tools.\ntools.replaces=Tools\n",
    );
    write_file(root.join("icons/tools.svg"), "<svg/>");
    let mut options = vec![
        format!("--bundles={}", manifest.display()),
        format!("--bundle-assets={}", root.display()),
    ];

    let first = root.join("first");
    assert_eq!(published_plugins(&inputs, &first, &options).unwrap(), 0);
    let index = read_text(first.join("plugins.xml"));
    let record = format!(
        concat!(
            "  <bundle id=\"tools\" name=\"Tools &amp; More\" vendor=\"Example\" version=\"{0}\" ",
            "since-build=\"{0}\" until-build=\"{0}\" download-url=\"bundles/tools.json\" replaces=\"Tools\">\n",
            "    <included-plugin id=\"com.example.second\"/>\n",
            "    <recommended-plugin id=\"com.example.tool\"/>\n",
            "  </bundle>\n",
        ),
        BUILD
    );
    assert!(index.contains(&record), "{index}");
    let descriptor = read_text(first.join("bundles/tools.json"));
    assert_eq!(
        serde_json::from_str::<serde_json::Value>(&descriptor).unwrap(),
        serde_json::json!({
            "id": "tools", "name": "Tools & More", "vendor": "Example", "description": "Set up tools.",
            "version": BUILD, "since": BUILD, "until": BUILD, "included": ["com.example.second"],
            "recommended": ["com.example.tool"], "icon": "data:image/svg+xml;base64,PHN2Zy8+",
            "productCode": "JB", "replaces": "Tools"
        })
    );
    assert!(!read_text(first.join("auto-uploading/plugins.xml")).contains("<bundle"));

    options.push(write_native_overlays(&inputs.root));
    let rebuilt = root.join("rebuilt");
    assert_eq!(published_plugins(&inputs, &rebuilt, &options).unwrap(), 0);
    assert_eq!(read_text(rebuilt.join("bundles/tools.json")), descriptor);
    assert!(read_text(rebuilt.join("plugins.xml")).contains(&record));
    assert!(!read_text(rebuilt.join("auto-uploading/plugins.xml")).contains("<bundle"));
}

/// Writes the candidate index and the signed overlay of the pool `//build:pool` below `root`, and returns the option
/// `--native-overlays` of their list. The signed candidates are `tool/native/bin/tool` and the entry `b/B.class` of
/// `tool/lib/other.jar`.
fn write_native_overlays(root: &Path) -> String {
    write_file(
        root.join("build/pool.candidates.tsv"),
        "tool/lib/other.jar!/b/B.class\tbb/B.class\ntool/native/bin/tool\taa/tool\n",
    );
    let mut writer = jarpack::Writer::new(File::create(root.join("build/pool.signed.zip")).unwrap());
    for (name, data) in [("aa/tool", "tool signed"), ("bb/B.class", "b signed")] {
        let mut crc = flate2::Crc::new();
        crc.update(data.as_bytes());
        writer.add(name, data.as_bytes(), crc.sum(), false).unwrap();
    }
    writer.close().unwrap();
    let list = root.join("native-overlays.tsv");
    write_file(&list, "//build:pool\tbuild/pool.candidates.tsv\tbuild/pool.signed.zip\n");
    format!("--native-overlays={}", list.display())
}

fn zip_text(archive: &mut zip::ZipArchive<File>, name: &str) -> String {
    let mut text = String::new();
    archive.by_name(name).unwrap().read_to_string(&mut text).unwrap();
    text
}

/// The zip of a pool takes its signed files: a loose file keeps the mode of the pool, and a jar holds the signed entry.
/// The block map, the hash and `plugins.xml` follow the new zip, and the zip of another pool stays. A pool of the list
/// that no line of the index names fails.
#[test]
fn the_native_overlay_of_a_pool_gives_its_signed_files() {
    let temporary = TempDir::new();
    let inputs = write_inputs(temporary.path());
    let first = temporary.path().join("first");
    assert_eq!(published_plugins(&inputs, &first, &[]).unwrap(), 0);

    let option = write_native_overlays(&inputs.root);
    let out = temporary.path().join("published");
    assert_eq!(published_plugins(&inputs, &out, std::slice::from_ref(&option)).unwrap(), 0);
    let zip = out.join("auto-uploading/tool-271.4694.0.zip");
    let mut archive = zip::ZipArchive::new(File::open(&zip).unwrap()).unwrap();
    assert_eq!(zip_text(&mut archive, "tool/native/bin/tool"), "tool signed");
    assert_eq!(archive.by_name("tool/native/bin/tool").unwrap().unix_mode().unwrap() & 0o777, 0o755);
    let mut jar = Vec::new();
    archive.by_name("tool/lib/other.jar").unwrap().read_to_end(&mut jar).unwrap();
    let mut jar = zip::ZipArchive::new(std::io::Cursor::new(jar)).unwrap();
    let mut text = String::new();
    jar.by_name("b/B.class").unwrap().read_to_string(&mut text).unwrap();
    assert_eq!(text, "b signed");
    let size = fs::metadata(&zip).unwrap().len();
    assert!(read_text(out.join("plugins.xml")).contains(&format!("<idea-plugin size=\"{size}\">")));
    assert_ne!(
        fs::read(out.join("auto-uploading/tool-271.4694.0.zip.hash.json")).unwrap(),
        fs::read(first.join("auto-uploading/tool-271.4694.0.zip.hash.json")).unwrap()
    );
    assert_eq!(
        fs::read(out.join("second-271.4694.0-mac-arm64.zip")).unwrap(),
        fs::read(first.join("second-271.4694.0-mac-arm64.zip")).unwrap()
    );

    write_file(&inputs.index, "intellij.second\tsecond\t//other:pool\tdarwin_aarch64\n");
    require_error(
        published_plugins(&inputs, &temporary.path().join("unknown"), &[option]),
        "--native-overlays names the pool //build:pool, and no line of the plugin index",
    );
}

/// An addition puts its files into the matching zip beside the files of the pool, under an optional subdirectory, and
/// updates its block map, hash and `plugins.xml` size. Platform selectors isolate per-platform zips, and `@*` targets
/// every row of a module. An added file that collides, an invalid selector, or an unmatched selector fails.
#[test]
fn an_addition_to_a_zip_adds_its_files() {
    let temporary = TempDir::new();
    let inputs = write_inputs(temporary.path());
    write_simple_pool(
        &inputs.root,
        "other_linux",
        "second",
        "<idea-plugin><id>com.example.second</id><name>Second</name><version>2.0-linux</version><vendor>V</vendor></idea-plugin>",
        "intellij.second\t-linux-amd64\tEXACT\n",
    );
    write_file(
        &inputs.index,
        "intellij.second\tsecond\t//other:pool\tdarwin_aarch64\n\
         intellij.second\tsecond\t//other_linux:pool\tlinux_x64\n\
         intellij.tool\ttool\t//build:pool\t\n",
    );

    let baseline = temporary.path().join("baseline");
    assert_eq!(published_plugins(&inputs, &baseline, &[]).unwrap(), 0);

    let root_add = temporary.path().join("generated_root");
    write_file(root_add.join("lib/src/sources.jar"), "sources");
    let js_add = temporary.path().join("generated_js");
    write_file(js_add.join("js-predefined.ijx"), "index-bytes");
    let mac_add = temporary.path().join("generated_mac");
    write_file(mac_add.join("cli"), "mac-cli");
    let skills_add = temporary.path().join("generated_skills");
    write_file(skills_add.join("SKILL.md"), "shared-skill");

    let out = temporary.path().join("published");
    assert_eq!(
        published_plugins(
            &inputs,
            &out,
            &[
                format!("--add=intellij.tool={}", root_add.display()),
                format!("--add=intellij.tool:js={}", js_add.display()),
                format!("--add=intellij.second@darwin_aarch64:bin={}", mac_add.display()),
                format!("--add=intellij.second@*:skills={}", skills_add.display()),
            ],
        )
        .unwrap(),
        0
    );

    // Neutral module receives both root and `:js` additions, with updated hash and `plugins.xml` size.
    let tool_zip = out.join("auto-uploading/tool-271.4694.0.zip");
    let mut archive = zip::ZipArchive::new(File::open(&tool_zip).unwrap()).unwrap();
    assert!(archive.by_name("tool/lib/src/").is_err(), "the zip has no directory entry");
    let mut text = String::new();
    let mut entry = archive.by_name("tool/lib/src/sources.jar").unwrap();
    assert_eq!(entry.unix_mode().unwrap() & 0o777, 0o644);
    entry.read_to_string(&mut text).unwrap();
    assert_eq!(text, "sources");
    drop(entry);
    text.clear();
    archive
        .by_name("tool/js/js-predefined.ijx")
        .unwrap()
        .read_to_string(&mut text)
        .unwrap();
    assert_eq!(text, "index-bytes");
    archive.by_name("tool/lib/tool.jar").unwrap();
    let tool_size = fs::metadata(&tool_zip).unwrap().len();
    assert!(read_text(out.join("plugins.xml")).contains(&format!("<idea-plugin size=\"{tool_size}\">")));
    assert_ne!(
        fs::read(out.join("auto-uploading/tool-271.4694.0.zip.hash.json")).unwrap(),
        fs::read(baseline.join("auto-uploading/tool-271.4694.0.zip.hash.json")).unwrap()
    );
    assert_ne!(
        fs::read(out.join("auto-uploading/tool-271.4694.0.zip.blockmap.zip")).unwrap(),
        fs::read(baseline.join("auto-uploading/tool-271.4694.0.zip.blockmap.zip")).unwrap()
    );

    // `@darwin_aarch64:bin` goes only to darwin_aarch64; `@*:skills` goes to both platform zips.
    let mut mac_archive = zip::ZipArchive::new(File::open(out.join("second-271.4694.0-mac-arm64.zip")).unwrap()).unwrap();
    mac_archive.by_name("second/bin/cli").unwrap();
    mac_archive.by_name("second/skills/SKILL.md").unwrap();
    let mut linux_archive = zip::ZipArchive::new(File::open(out.join("second-271.4694.0-linux-amd64.zip")).unwrap()).unwrap();
    assert!(
        linux_archive.by_name("second/bin/cli").is_err(),
        "mac addition must not leak to linux"
    );
    linux_archive.by_name("second/skills/SKILL.md").unwrap();

    // Fail-fast on missing module, neutral selector for platform-only module, unmatched platform, and bad syntax.
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("missing_module"),
            &[format!("--add=intellij.missing={}", root_add.display())],
        ),
        "--add names intellij.missing, and no line of the plugin index",
    );
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("neutral_on_platform_only"),
            &[format!("--add=intellij.second={}", mac_add.display())],
        ),
        "has only platform rows for intellij.second; name @<platform> or @*",
    );
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("missing_platform"),
            &[format!("--add=intellij.second@windows_x64={}", mac_add.display())],
        ),
        "--add names intellij.second@windows_x64, and no line of the plugin index",
    );
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("bad_subdir"),
            &[format!("--add=intellij.tool:../escape={}", root_add.display())],
        ),
        "has an invalid subdirectory '../escape'",
    );
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("empty_platform"),
            &[format!("--add=intellij.second@={}", mac_add.display())],
        ),
        "has an invalid selector 'intellij.second@'",
    );

    // Fail on collision with pool file.
    write_file(root_add.join("lib/other.jar"), "collides");
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("collision"),
            &[format!("--add=intellij.tool={}", root_add.display())],
        ),
        "holds lib/other.jar, and the pool places that file already",
    );
}

/// Addition entry modes come exclusively from `--add-executables` (`0755`) and default to `0644`, regardless of host
/// filesystem permissions (such as Bazel output trees having mode `0555` or Windows having no POSIX bits).
#[test]
fn an_addition_sets_explicit_modes_independent_of_host_permissions() {
    let temporary = TempDir::new();
    let inputs = write_inputs(temporary.path());
    let addition = temporary.path().join("mixed");
    let data = addition.join("data.txt");
    let binary = addition.join("bin/runner");
    write_file(&data, "data");
    write_file(&binary, "elf");

    // Flip the host permission bits to prove the zip modes follow `--add-executables`, not the filesystem.
    #[cfg(unix)]
    {
        use std::os::unix::fs::PermissionsExt as _;

        fs::set_permissions(&data, fs::Permissions::from_mode(0o755)).unwrap();
        fs::set_permissions(&binary, fs::Permissions::from_mode(0o644)).unwrap();
    }

    let exec_list = temporary.path().join("exec.txt");
    write_file(&exec_list, "bin/runner\n");

    let out = temporary.path().join("published");
    assert_eq!(
        published_plugins(
            &inputs,
            &out,
            &[
                format!("--add=intellij.tool={}", addition.display()),
                format!("--add-executables={}={}", addition.display(), exec_list.display()),
            ],
        )
        .unwrap(),
        0
    );

    let mut archive = zip::ZipArchive::new(File::open(out.join("auto-uploading/tool-271.4694.0.zip")).unwrap()).unwrap();
    assert_eq!(
        archive.by_name("tool/data.txt").unwrap().unix_mode().unwrap() & 0o777,
        0o644,
        "data file must be 0644 even when host file is 0755"
    );
    assert_eq!(
        archive.by_name("tool/bin/runner").unwrap().unix_mode().unwrap() & 0o777,
        0o755,
        "listed executable must be 0755 even when host file is 0644"
    );

    // An executable entry that the addition does not place fails.
    let bad_exec_list = temporary.path().join("bad_exec.txt");
    write_file(&bad_exec_list, "bin/missing\n");
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("missing_exec"),
            &[
                format!("--add=intellij.tool={}", addition.display()),
                format!("--add-executables={}={}", addition.display(), bad_exec_list.display()),
            ],
        ),
        "lists bin/missing, and the addition",
    );

    // `--add-executables` for a directory not named by `--add` fails.
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("unmatched_exec"),
            &[format!("--add-executables={}={}", addition.display(), exec_list.display())],
        ),
        "and no --add option uses that directory",
    );
}

/// An extra plugin zip, such as the built-in help plugin, goes to its path as it is, without a block map, and both
/// `plugins.xml` files list it with the values of the descriptor of its main jar. The manifest does not name it.
#[test]
fn an_extra_plugin_zip_is_copied_and_listed_in_both_plugins_xml() {
    let temporary = TempDir::new();
    let inputs = write_inputs(temporary.path());
    let help_jar = temporary.path().join("help.jar");
    write_jar(
        &help_jar,
        &[(
            "META-INF/plugin.xml",
            "<idea-plugin><id>bundled-help</id><name>Help</name><version>271.4694</version><vendor>JetBrains</vendor>\
             <idea-version since-build=\"271.4694\" until-build=\"271.4694\"/></idea-plugin>",
        )],
    );
    let assets_jar = temporary.path().join("assets.jar");
    write_jar(&assets_jar, &[("topics/app.js", "app")]);
    let help = temporary.path().join("ProductHelp.zip");
    {
        let mut writer = zip::ZipWriter::new(File::create(&help).unwrap());
        for (name, jar) in [
            ("ProductHelp/lib/help-assets.jar", &assets_jar),
            ("ProductHelp/lib/product-help.jar", &help_jar),
        ] {
            writer.start_file(name, zip::write::SimpleFileOptions::default()).unwrap();
            std::io::Write::write_all(&mut writer, &fs::read(jar).unwrap()).unwrap();
        }
        writer.finish().unwrap();
    }

    let out = temporary.path().join("published");
    let extra = format!("--extra-plugin=auto-uploading/ProductHelp.zip={}", help.display());
    assert_eq!(published_plugins(&inputs, &out, std::slice::from_ref(&extra)).unwrap(), 0);
    assert_eq!(
        fs::read(out.join("auto-uploading/ProductHelp.zip")).unwrap(),
        fs::read(&help).unwrap()
    );
    require_absent(out.join("auto-uploading/ProductHelp.zip.blockmap.zip"));
    let size = fs::metadata(&help).unwrap().len();
    let root_xml = read_text(out.join("plugins.xml"));
    assert!(
        root_xml.contains("<download-url>auto-uploading/ProductHelp.zip</download-url>"),
        "{root_xml}"
    );
    assert!(root_xml.contains(&format!("<idea-plugin size=\"{size}\">")), "{root_xml}");
    let uploaded_xml = read_text(out.join("auto-uploading/plugins.xml"));
    assert!(
        uploaded_xml.contains("<download-url>ProductHelp.zip</download-url>"),
        "{uploaded_xml}"
    );
    assert!(uploaded_xml.contains("<id>bundled-help</id>"), "{uploaded_xml}");
    assert!(!read_text(temporary.path().join("published.tsv")).contains("ProductHelp"));

    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("collision"),
            &[format!("--extra-plugin=auto-uploading/tool-271.4694.0.zip={}", help.display())],
        ),
        "a zip of the plugin index or a keymap plugin is at auto-uploading/tool-271.4694.0.zip already",
    );

    // `--extra-plugin-dir` discovers `.zip` files in a directory and places them under `<prefix>/<name>.zip`.
    let help_dir = temporary.path().join("help-dir");
    fs::create_dir_all(&help_dir).unwrap();
    fs::copy(&help, help_dir.join("ProductHelp.zip")).unwrap();
    let out_from_dir = temporary.path().join("published-from-dir");
    assert_eq!(
        published_plugins(
            &inputs,
            &out_from_dir,
            &[format!("--extra-plugin-dir=auto-uploading={}", help_dir.display())],
        )
        .unwrap(),
        0
    );
    assert_eq!(
        fs::read(out_from_dir.join("auto-uploading/ProductHelp.zip")).unwrap(),
        fs::read(&help).unwrap()
    );
    assert!(read_text(out_from_dir.join("auto-uploading/plugins.xml")).contains("<download-url>ProductHelp.zip</download-url>"));

    // Empty `--extra-plugin-dir` fails cleanly.
    let empty_dir = temporary.path().join("empty-help-dir");
    fs::create_dir_all(&empty_dir).unwrap();
    require_error(
        published_plugins(
            &inputs,
            &temporary.path().join("empty-dir-out"),
            &[format!("--extra-plugin-dir=auto-uploading={}", empty_dir.display())],
        ),
        "contains no .zip files",
    );
}

#[test]
fn check_bundles_validates_manifest_properties_and_mapped_icons() {
    let temporary = TempDir::new();
    let manifest = temporary.path().join("bundles.json");
    let properties = temporary.path().join("bundles.properties");
    let root_icon = temporary.path().join("repo/goland/icon.svg");
    let community_icon = temporary.path().join("external/community+/python/icon.svg");
    write_file(&root_icon, "<svg>go</svg>");
    write_file(&community_icon, "<svg>py</svg>");
    write_file(
        &manifest,
        r#"{"bundles":[
            {"id":"goland","iconSvg":"goland/icon.svg","included":["org.jetbrains.plugins.go"]},
            {"id":"pycharm","iconSvg":"community/python/icon.svg","included":["Pythonid"]}
        ]}"#,
    );
    write_file(
        &properties,
        "vendor=JetBrains\ngoland.name=GoLand\ngoland.description=Go\npycharm.name=PyCharm\npycharm.description=Python\n",
    );

    // Passes with explicit `--bundle-icon` mappings (including `@community` exec paths).
    execute(
        [
            "--check-bundles".to_owned(),
            format!("--bundles={}", manifest.display()),
            format!("--bundle-icon=goland/icon.svg={}", root_icon.display()),
            format!("--bundle-icon=community/python/icon.svg={}", community_icon.display()),
        ]
        .into_iter()
        .map(OsString::from),
    )
    .unwrap();

    // Fails cleanly when an icon is missing from the mappings and no `--bundle-assets` is provided.
    require_error(
        execute(
            [
                "--check-bundles".to_owned(),
                format!("--bundles={}", manifest.display()),
                format!("--bundle-icon=goland/icon.svg={}", root_icon.display()),
            ]
            .into_iter()
            .map(OsString::from),
        ),
        "missing bundle icon \"community/python/icon.svg\"",
    );

    // Fails cleanly when a required property is missing.
    write_file(&properties, "vendor=JetBrains\ngoland.name=GoLand\n");
    require_error(
        execute(
            [
                "--check-bundles".to_owned(),
                format!("--bundles={}", manifest.display()),
                format!("--bundle-icon=goland/icon.svg={}", root_icon.display()),
                format!("--bundle-icon=community/python/icon.svg={}", community_icon.display()),
            ]
            .into_iter()
            .map(OsString::from),
        ),
        "missing bundle property \"goland.description\"",
    );
}
