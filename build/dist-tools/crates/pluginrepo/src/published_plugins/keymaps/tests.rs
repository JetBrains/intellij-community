// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs::{self, File};
use std::io::{Cursor, Read as _};

use testkit::{TempDir, require_error};

use crate::published_plugins::keymaps::write_keymap_plugins;
use crate::test_support::write_keymaps;

fn entries(archive: &mut zip::ZipArchive<impl std::io::Read + std::io::Seek>) -> Vec<String> {
    (0..archive.len())
        .map(|index| archive.by_index(index).unwrap().name().unwrap().into_owned())
        .collect()
}

/// The zip holds one STORED jar, and the jar holds the descriptor, the icons and the keymap files with a package index.
#[test]
fn a_keymap_plugin_holds_one_jar_with_its_keymaps() {
    let temporary = TempDir::new();
    let keymaps = temporary.path().join("keymaps");
    write_keymaps(&keymaps);
    let out = temporary.path().join("out");
    fs::create_dir_all(&out).unwrap();
    let plugins = write_keymap_plugins(&keymaps, "271.4694", &out).unwrap();
    let names: Vec<&str> = plugins.iter().map(|plugin| plugin.file_name.as_str()).collect();
    assert_eq!(
        names,
        [
            "macOSKeymap.zip",
            "DefaultforGNOMEKeymap.zip",
            "DefaultforKDEKeymap.zip",
            "DefaultforXWinKeymap.zip",
            "EmacsKeymap.zip",
            "SublimeTextKeymap.zip",
        ]
    );

    let mut archive = zip::ZipArchive::new(File::open(out.join("SublimeTextKeymap.zip")).unwrap()).unwrap();
    assert_eq!(entries(&mut archive), ["SublimeTextKeymap/lib/SublimeTextKeymap.jar"]);
    let mut entry = archive.by_index(0).unwrap();
    assert_eq!(entry.compression(), zip::CompressionMethod::Stored);
    let mut jar = Vec::new();
    entry.read_to_end(&mut jar).unwrap();
    let mut jar = zip::ZipArchive::new(Cursor::new(jar)).unwrap();
    assert_eq!(
        entries(&mut jar),
        [
            "META-INF/plugin.xml",
            "META-INF/pluginIcon.svg",
            "META-INF/pluginIcon_dark.svg",
            "keymaps/Sublime Text.xml",
            "keymaps/Sublime Text (Mac OS X).xml",
            "__index__",
        ]
    );
    let mut text = String::new();
    jar.by_name("keymaps/Sublime Text (Mac OS X).xml")
        .unwrap()
        .read_to_string(&mut text)
        .unwrap();
    assert_eq!(text, "<keymap name=\"Sublime Text (Mac OS X)\"/>");
    let mut descriptor = String::new();
    jar.by_name("META-INF/plugin.xml").unwrap().read_to_string(&mut descriptor).unwrap();
    assert_eq!(descriptor, plugins[5].descriptor);
    assert_eq!(
        descriptor,
        r#"<idea-plugin>
<name>Sublime Text Keymap</name>
<id>com.intellij.plugins.sublimetextkeymap</id>
<version>271.4694</version>
<idea-version since-build="271"/>
<vendor>JetBrains</vendor>
<category>Keymap</category>
<description>
  Sublime Text keymap for all IntelliJ-based IDEs.
  Use this plugin if Sublime Text keymap is not pre-installed in your IDE.
</description>
<depends>com.intellij.modules.lang</depends>
<extensions defaultExtensionNs="com.intellij">
    <bundledKeymap file="Sublime Text.xml"/>
    <bundledKeymap file="Sublime Text (Mac OS X).xml"/>
</extensions>
</idea-plugin>"#
    );
}

#[test]
fn a_missing_keymap_and_a_build_number_without_a_dot_are_refused() {
    let temporary = TempDir::new();
    let keymaps = temporary.path().join("keymaps");
    write_keymaps(&keymaps);
    let out = temporary.path().join("out");
    fs::create_dir_all(&out).unwrap();
    require_error(
        write_keymap_plugins(&keymaps, "SNAPSHOT", &out),
        "the build number SNAPSHOT has no dot",
    );
    fs::remove_file(keymaps.join("Emacs.xml")).unwrap();
    require_error(write_keymap_plugins(&keymaps, "271.1", &out), "cannot read the keymap");
}
