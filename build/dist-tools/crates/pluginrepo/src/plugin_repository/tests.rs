// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::cmp::Ordering;
use std::fs::{self, File};
use std::io::Read as _;

use testkit::{TempDir, require_error, write_file};

use crate::plugin_repository::{
    PLUGINS_XML, ZipItem, cdata, escape, fill_repository, natural_compare, plugin_xml, plugins_xml, pool_entries, read_plugin, trim_indent,
    uri_path, write_zip,
};
use crate::test_support::{POOL_DESCRIPTOR, write_pool};

const BUILD: &str = "271.SNAPSHOT";

/// The fixture descriptors: every value, the fallbacks, the escapes, the two depends forms and two categories.
const FULL: &str = r#"<idea-plugin>
  <id>com.example.full</id>
  <name>Full &amp; "quoted"</name>
  <version>271.99999999.0</version>
  <idea-version since-build="271.1" until-build="271.*" />
  <vendor url="https://example.com">Example &lt;Inc&gt;</vendor>
  <category>Tools</category>
  <description><![CDATA[<p>Text with ]]]]><![CDATA[> inside</p>]]></description>
  <depends>com.intellij.modules.platform</depends>
  <depends optional="true" config-file="x.xml">com.example.optional</depends>
  <depends optional="false">com.example.required</depends>
  <dependencies>
    <plugin id="com.example.dependency" />
    <module name="intellij.platform.module" />
  </dependencies>
</idea-plugin>"#;

/// No id, no version, no idea-version, no category and no description.
const MINIMAL: &str = r"<idea-plugin>
  <name>Plugin10</name>
  <vendor>JetBrains</vendor>
</idea-plugin>";

/// A description whose lines have less indent than the template, as the descriptor of Code Provenance has.
const INDENTED: &str = r"<idea-plugin>
  <id>com.example.indented</id>
  <name>Indented</name>
  <version>1</version>
  <vendor>JetBrains</vendor>
  <category>Tools</category>
  <description><![CDATA[First line.

    Second line.]]></description>
</idea-plugin>";

/// The bytes of `writePluginsXml` of the build scripts for the same descriptors: the record of a plugin is its template
/// after `trimIndent`, so its indent depends on the description, and the next record follows on the same line. Only the
/// ids of `<dependencies>` give a `<depends>`.
#[test]
fn plugins_xml_writes_the_fixture_set() {
    let plugins = vec![
        read_plugin(FULL, "full.zip", 100, BUILD).unwrap(),
        read_plugin(MINIMAL, "a b/minimal#1.zip", 20, BUILD).unwrap(),
        read_plugin(POOL_DESCRIPTOR, "second.zip", 3, BUILD).unwrap(),
        read_plugin(INDENTED, "indented.zip", 7, BUILD).unwrap(),
    ];
    let expected = concat!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n",
        "<plugin-repository>\n",
        "  <category name=\"Misc\">\n",
        "<idea-plugin size=\"3\">\n",
        "  <name>Second</name>\n",
        "  <id>Plugin9</id>\n",
        "  <version>1</version>\n",
        "  <idea-version since-build=\"271.SNAPSHOT\" until-build=\"271.SNAPSHOT\"/>\n",
        "  <vendor>JetBrains</vendor>\n",
        "  <download-url>second.zip</download-url>\n",
        "  \n",
        "  \n",
        "</idea-plugin><idea-plugin size=\"20\">\n",
        "  <name>Plugin10</name>\n",
        "  <id>Plugin10</id>\n",
        "  <idea-version since-build=\"271.SNAPSHOT\" until-build=\"271.SNAPSHOT\"/>\n",
        "  <vendor>JetBrains</vendor>\n",
        "  <download-url>a%20b/minimal%231.zip</download-url>\n",
        "  \n",
        "  \n",
        "</idea-plugin>  </category>\n",
        "  <category name=\"Tools\">\n",
        "<idea-plugin size=\"100\">\n",
        "  <name>Full &amp; &quot;quoted&quot;</name>\n",
        "  <id>com.example.full</id>\n",
        "  <version>271.99999999.0</version>\n",
        "  <idea-version since-build=\"271.1\" until-build=\"271.*\"/>\n",
        "  <vendor>Example &lt;Inc&gt;</vendor>\n",
        "  <download-url>full.zip</download-url>\n",
        "  <description><![CDATA[<p>Text with ]]]><![CDATA[]> inside</p>]]></description>\n",
        "  <depends>com.example.dependency</depends>\n",
        "</idea-plugin>      <idea-plugin size=\"7\">\n",
        "        <name>Indented</name>\n",
        "        <id>com.example.indented</id>\n",
        "        <version>1</version>\n",
        "        <idea-version since-build=\"271.SNAPSHOT\" until-build=\"271.SNAPSHOT\"/>\n",
        "        <vendor>JetBrains</vendor>\n",
        "        <download-url>indented.zip</download-url>\n",
        "        <description><![CDATA[First line.\n",
        "\n",
        "Second line.]]></description>\n",
        "        \n",
        "      </idea-plugin>  </category>\n",
        "</plugin-repository>\n",
    );
    assert_eq!(plugins_xml(plugins, &[], BUILD), expected);
}

#[test]
fn trim_indent_follows_kotlin() {
    assert_eq!(trim_indent("\n    a\n      b\n    "), "a\n  b");
    assert_eq!(trim_indent("  a\r\n b\r  c"), " a\nb\n c");
    assert_eq!(trim_indent("\n    a\n\n  \n      b\n"), "a\n\n\n  b");
    assert_eq!(trim_indent("\u{1f}a\n \u{85}b"), "a\n\u{85}b");
    assert_eq!(trim_indent("  \n"), "");
}

#[test]
fn a_plugin_without_an_id_a_name_or_a_vendor_is_refused() {
    for (case, descriptor, field) in [
        ("no id and no name", "<idea-plugin><vendor>V</vendor></idea-plugin>", "states no id"),
        (
            "no name",
            "<idea-plugin><id>x</id><vendor>V</vendor></idea-plugin>",
            "states no name",
        ),
        (
            "an empty name",
            "<idea-plugin><id>x</id><name></name><vendor>V</vendor></idea-plugin>",
            "states no name",
        ),
        (
            "no vendor",
            "<idea-plugin><id>x</id><name>X</name></idea-plugin>",
            "states no vendor",
        ),
    ] {
        let result = read_plugin(descriptor, "x.zip", 1, BUILD);
        testkit::require_case_error(case, result, field);
    }
    require_error(
        read_plugin("<idea-plugin>", "x.zip", 1, BUILD),
        "cannot read META-INF/plugin.xml of x.zip",
    );
}

#[test]
fn escape_and_cdata_follow_xml_string_util() {
    assert_eq!(escape("a&b<c>d\"e'f\u{a0}g\nh"), "a&amp;b&lt;c&gt;d&quot;e'f\u{a0}g\nh");
    assert_eq!(cdata("plain"), "<![CDATA[plain]]>");
    assert_eq!(cdata("a]]>b"), "<![CDATA[a]]]><![CDATA[]>b]]>");
    assert_eq!(cdata(""), "");
}

#[test]
fn uri_path_encodes_what_a_uri_path_cannot_hold() {
    assert_eq!(uri_path("a-b_c.d!~*'();:@&=+$,/x.zip"), "a-b_c.d!~*'();:@&=+$,/x.zip");
    assert_eq!(uri_path("a b%#?[]\"<>\\.zip"), "a%20b%25%23%3F%5B%5D%22%3C%3E%5C.zip");
    assert_eq!(uri_path("é.zip"), "%C3%A9.zip");
}

/// The expected order is the answer of `NaturalComparator.INSTANCE` for the same list.
#[test]
fn natural_compare_orders_numbers_by_value_and_ignores_the_case_first() {
    let mut ids = vec!["plugin10", "Plugin9", "plugin9", "a", "B", "plugin009", "plugin 9", "x#", "x "];
    ids.sort_by(|first, second| natural_compare(first, second));
    assert_eq!(
        ids,
        ["a", "B", "Plugin9", "plugin9", "plugin 9", "plugin009", "plugin10", "x#", "x "]
    );
    assert_eq!(natural_compare("a2", "a10"), Ordering::Less);
    assert_eq!(natural_compare("a", "a"), Ordering::Equal);
    assert_eq!(natural_compare("A", "a"), Ordering::Less);
    assert_eq!(natural_compare("abc", "ab"), Ordering::Greater);
}

#[test]
fn the_zip_of_a_pool_has_the_modes_of_the_executable_list() {
    let directory = TempDir::new();
    let pool = write_pool(directory.path());
    let entries = pool_entries(&pool.directory, &pool.manifest, &pool.executables).unwrap();
    let zip = directory.path().join("tool.zip");
    write_zip(&zip, &entries).unwrap();
    let mut archive = zip::ZipArchive::new(File::open(&zip).unwrap()).unwrap();
    let mut modes = Vec::new();
    for index in 0..archive.len() {
        let entry = archive.by_index(index).unwrap();
        modes.push((entry.name().unwrap().into_owned(), entry.unix_mode().unwrap() & 0o777));
    }
    assert_eq!(
        modes,
        [
            ("tool/lib/modules/sub.jar".to_owned(), 0o644),
            ("tool/lib/other.jar".to_owned(), 0o644),
            ("tool/lib/tool.jar".to_owned(), 0o644),
            ("tool/native/bin/data.txt".to_owned(), 0o644),
            ("tool/native/bin/tool".to_owned(), 0o755),
            ("tool/native/share/a.txt".to_owned(), 0o644),
        ]
    );
    let mut text = String::new();
    archive.by_name("tool/native/bin/tool").unwrap().read_to_string(&mut text).unwrap();
    assert_eq!(text, "#!/bin/sh\n");

    // The same entries give the same bytes.
    let again = directory.path().join("again.zip");
    write_zip(&again, &entries).unwrap();
    assert_eq!(fs::read(&zip).unwrap(), fs::read(&again).unwrap());

    assert_eq!(plugin_xml("tool", &entries).unwrap(), POOL_DESCRIPTOR);
}

#[test]
#[cfg(unix)]
fn a_relative_link_inside_a_tree_stays_a_link() {
    let directory = TempDir::new();
    let pool = write_pool(directory.path());
    let tree = directory.path().join("packed");
    testkit::directory_symlink("./share", tree.join("linked"));
    testkit::file_symlink("../bin/data.txt", tree.join("share/data.txt"));
    // A link that leaves the tree and an absolute link give the bytes of their targets.
    write_file(directory.path().join("outside.txt"), "outside");
    testkit::file_symlink("../outside.txt", tree.join("escaping.txt"));
    testkit::file_symlink(directory.path().join("outside.txt"), tree.join("sandbox.txt"));

    let entries = pool_entries(&pool.directory, &pool.manifest, &pool.executables).unwrap();
    let zip = directory.path().join("tool.zip");
    write_zip(&zip, &entries).unwrap();

    let mut archive = zip::ZipArchive::new(File::open(&zip).unwrap()).unwrap();
    let mut read = |name: &str| {
        let mut entry = archive.by_name(name).unwrap();
        let mut text = String::new();
        entry.read_to_string(&mut text).unwrap();
        (entry.is_symlink(), text)
    };
    assert_eq!(read("tool/native/linked"), (true, "./share".to_owned()));
    assert_eq!(read("tool/native/share/data.txt"), (true, "../bin/data.txt".to_owned()));
    assert_eq!(read("tool/native/escaping.txt"), (false, "outside".to_owned()));
    assert_eq!(read("tool/native/sandbox.txt"), (false, "outside".to_owned()));
    assert!(!entries.contains_key("tool/native/linked/a.txt"));
}

#[test]
fn a_pool_is_refused_for_a_foreign_destination_an_unknown_executable_or_no_descriptor() {
    let directory = TempDir::new();
    let pool = write_pool(directory.path());
    write_file(&pool.executables, "tool/bin/missing\n");
    require_error(
        pool_entries(&pool.directory, &pool.manifest, &pool.executables),
        "lists tool/bin/missing, and the pool places no such file",
    );
    write_file(&pool.executables, "");
    require_error(
        pool_entries("other", &pool.manifest, &pool.executables),
        "is not below the plugin directory other",
    );
    write_file(&pool.manifest, "tool/a.txt pool/a.txt\n");
    require_error(
        pool_entries("tool", &pool.manifest, &pool.executables),
        "expected <destination>\\t<path>",
    );

    let mut entries = std::collections::BTreeMap::new();
    entries.insert(
        "tool/lib/other.jar".to_owned(),
        ZipItem::File {
            source: directory.path().join("pool/tool/lib/other.jar"),
            mode: 0o644,
        },
    );
    require_error(
        plugin_xml("tool", &entries),
        "no jar in tool/lib/ of the pool holds META-INF/plugin.xml",
    );
    for name in ["tool/lib/a.jar", "tool/lib/b.jar"] {
        entries.insert(
            name.to_owned(),
            ZipItem::File {
                source: directory.path().join("pool/tool/lib/tool.jar"),
                mode: 0o644,
            },
        );
    }
    require_error(
        plugin_xml("tool", &entries),
        "more than one jar of the pool holds META-INF/plugin.xml: tool/lib/a.jar, tool/lib/b.jar",
    );
}

/// The repository of the updater stamps each main jar with the build number, the suffix of the stamps file and its range,
/// else `NEWER_WITH_SAME_BASELINE`. The jar keeps every other entry, and `plugins.xml` reads the stamped descriptor.
#[test]
fn the_repository_stamps_the_main_jar_of_each_pool() {
    let directory = TempDir::new();
    let pool = write_pool(directory.path());
    let repository = directory.path().join("repository");
    fs::create_dir_all(&repository).unwrap();
    fill_repository(&repository, std::slice::from_ref(&pool), "271.12").unwrap();
    let descriptor = main_descriptor(&repository.join("tool.zip"));
    assert_eq!(
        descriptor,
        "<idea-plugin>\n  <id>Plugin9</id>\n  <idea-version since-build=\"271.12\" until-build=\"271.*\" />\n  <name>Second</name>\n  <version>271.12.0</version>\n  <vendor>JetBrains</vendor>\n</idea-plugin>"
    );
    let plugins = fs::read_to_string(repository.join(PLUGINS_XML)).unwrap();
    assert!(plugins.contains("<version>271.12.0</version>"), "{plugins}");

    write_file(&pool.stamps, "intellij.other\t\t\nintellij.tool\t-IJ\tEXACT\n");
    fill_repository(&repository, std::slice::from_ref(&pool), "271.12").unwrap();
    let descriptor = main_descriptor(&repository.join("tool.zip"));
    assert!(descriptor.contains("<version>271.12.0-IJ</version>"), "{descriptor}");
    assert!(descriptor.contains("since-build=\"271.12\" until-build=\"271.12\""), "{descriptor}");

    write_file(&pool.stamps, "intellij.tool\t-IJ\n");
    require_error(
        fill_repository(&repository, std::slice::from_ref(&pool), "271.12"),
        "expected <main module>\\t<version suffix>\\t<range>",
    );
    fs::remove_file(&pool.stamps).unwrap();
    require_error(
        fill_repository(&repository, std::slice::from_ref(&pool), "271.12"),
        "cannot read the stamps file",
    );
}

/// `META-INF/plugin.xml` of `tool/lib/tool.jar` of the zip `zip`. The other jar of the pool keeps its bytes.
fn main_descriptor(zip: &std::path::Path) -> String {
    let mut archive = zip::ZipArchive::new(File::open(zip).unwrap()).unwrap();
    let mut bytes = Vec::new();
    archive.by_name("tool/lib/tool.jar").unwrap().read_to_end(&mut bytes).unwrap();
    let mut jar = zip::ZipArchive::new(std::io::Cursor::new(bytes)).unwrap();
    let mut class = String::new();
    jar.by_name("a/A.class").unwrap().read_to_string(&mut class).unwrap();
    assert_eq!(class, "a");
    let mut text = String::new();
    jar.by_name("META-INF/plugin.xml").unwrap().read_to_string(&mut text).unwrap();
    text
}
