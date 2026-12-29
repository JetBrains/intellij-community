use std::collections::BTreeMap;
use std::fs::File;
use std::path::{Path, PathBuf};

use component::plugin_classpath::PLUGIN_CLASSPATH;
use testkit::{TempDir, read_bytes, require_error, write_file};

use super::{
    ChangedDescriptor, DescriptorChanges, append_java_utf, append_sized, changed_descriptors, reembed, reembed_part, reembed_prefix,
    round_trip,
};
use crate::compose::{ReplacedFile, ReplacedFiles, write_plugin_classpath};
use crate::test_support::{bound, sourced_entry, test_manifest, with_entries};

const ORIGINAL: &str = r#"<idea-plugin>
  <extensions defaultExtensionNs="com.intellij">
    <applicationService serviceImplementation="com.intellij.ide.license.LicenseService"/>
  </extensions>
</idea-plugin>"#;

const SCRAMBLED: &str = r#"<idea-plugin>
  <extensions defaultExtensionNs="com.intellij">
    <applicationService serviceImplementation="com.intellij.ide.b.N"/>
  </extensions>
</idea-plugin>"#;

const MODULE: &str = "intellij.platform.commercial";

fn change() -> BTreeMap<String, ChangedDescriptor> {
    BTreeMap::from([(
        MODULE.to_owned(),
        ChangedDescriptor {
            original: ORIGINAL.to_owned(),
            replacement: SCRAMBLED.to_owned(),
        },
    )])
}

fn module_changes() -> DescriptorChanges {
    DescriptorChanges {
        modules: change(),
        plugins: BTreeMap::new(),
    }
}

/// A product descriptor that embeds the module and refers to it in a dependency.
fn product_descriptor(body: &str) -> String {
    format!(
        "<idea-plugin>\n  <content namespace=\"jetbrains\">\n    <module name=\"intellij.platform.cs\" loading=\"embedded\"><![CDATA[<idea-plugin/>]]></module>\n    <module name=\"{MODULE}\" loading=\"embedded\"><![CDATA[{body}]]></module>\n  </content>\n  <dependencies>\n    <module name=\"{MODULE}\"/>\n  </dependencies>\n</idea-plugin>"
    )
}

fn prefix(body: &str) -> Vec<u8> {
    let mut data = vec![3];
    append_sized(&mut data, &product_descriptor(&round_trip(body).unwrap())).unwrap();
    data
}

fn record(directory: &str, descriptor: &str, jars: &[&str]) -> Vec<u8> {
    let mut data = u16::try_from(jars.len()).unwrap().to_be_bytes().to_vec();
    append_java_utf(&mut data, directory).unwrap();
    append_sized(&mut data, descriptor).unwrap();
    for jar in jars {
        append_java_utf(&mut data, jar).unwrap();
    }
    data
}

/// Writes a stored jar of the entries in their order.
fn write_jar(file: &Path, entries: &[(&str, &str)]) -> PathBuf {
    std::fs::create_dir_all(file.parent().unwrap()).unwrap();
    let mut writer = jarpack::Writer::new(File::create(file).unwrap());
    for (name, content) in entries {
        writer.add(name, content.as_bytes(), 0, true).unwrap();
    }
    writer.close().unwrap();
    file.to_path_buf()
}

#[test]
fn the_embedded_body_gets_the_new_descriptor() {
    let original = product_descriptor(&round_trip(ORIGINAL).unwrap());
    assert_eq!(
        reembed(&original, &change()).unwrap(),
        product_descriptor(&round_trip(SCRAMBLED).unwrap())
    );
}

#[test]
fn a_descriptor_without_the_body_stays_as_it_is() {
    let descriptor = format!("<idea-plugin>\n  <dependencies>\n    <module name=\"{MODULE}\"/>\n  </dependencies>\n</idea-plugin>");
    assert_eq!(reembed(&descriptor, &change()).unwrap(), descriptor);
}

#[test]
fn a_body_that_is_not_the_round_trip_is_refused() {
    require_error(
        reembed(&product_descriptor("<idea-plugin>other</idea-plugin>"), &change()),
        &format!("the embedded body of {MODULE} is not the round trip of the replaced {MODULE}.xml"),
    );
}

#[test]
fn two_bodies_of_one_module_are_refused() {
    let body = round_trip(ORIGINAL).unwrap();
    let element = format!("<module name=\"{MODULE}\"><![CDATA[{body}]]></module>");
    require_error(
        reembed(&format!("<idea-plugin>{element}{element}</idea-plugin>"), &change()),
        &format!("the descriptor embeds {MODULE} twice"),
    );
}

#[test]
fn the_prefix_keeps_its_form() {
    assert_eq!(reembed_prefix(&prefix(ORIGINAL), &change()).unwrap(), prefix(SCRAMBLED));
    let mut other_version = prefix(ORIGINAL);
    other_version[0] = 2;
    require_error(
        reembed_prefix(&other_version, &change()),
        "the prefix has the format version 2, not 3",
    );
    let mut long = prefix(ORIGINAL);
    long.push(0);
    require_error(reembed_prefix(&long, &change()), "1 bytes follow the last field");
}

#[test]
fn each_record_of_a_part_gets_the_new_descriptor() {
    let untouched = record("other", "<idea-plugin/>", &["other.jar"]);
    let jars = ["remdev-plugin.jar", "modules/x.jar"];
    let mut part = untouched.clone();
    part.extend(record("remdev-plugin", &product_descriptor(&round_trip(ORIGINAL).unwrap()), &jars));
    let mut expected = untouched;
    expected.extend(record("remdev-plugin", &product_descriptor(&round_trip(SCRAMBLED).unwrap()), &jars));
    assert_eq!(reembed_part(&part, &module_changes()).unwrap(), expected);
    require_error(reembed_part(&part[..part.len() - 1], &module_changes()), "inside a field of");
}

/// A component with the jar `lib/commercial.jar`, bound as Bazel binds it, and a replacement of the jar.
fn replaced_jar(
    directory: &TempDir,
    original: &[(&str, &str)],
    replacement: &[(&str, &str)],
) -> (crate::compose::DevBuildComponent, PathBuf) {
    let source = write_jar(&directory.path().join("inputs/commercial.jar"), original);
    let replacement = write_jar(&directory.path().join("zkm/lib/commercial.jar"), replacement);
    let manifest = with_entries(
        test_manifest("platform"),
        vec![sourced_entry("lib/commercial.jar", source.to_str().unwrap())],
    );
    (bound(directory, manifest), replacement)
}

fn replaced(replacement: &Path) -> ReplacedFiles<'_> {
    ReplacedFiles::from([(
        "lib/commercial.jar",
        ReplacedFile {
            source: replacement,
            exec_path: "zkm/lib/commercial.jar",
            hash: 1,
        },
    )])
}

#[test]
fn only_the_changed_module_descriptors_count() {
    let directory = TempDir::new();
    let (component, replacement) = replaced_jar(
        &directory,
        &[
            ("META-INF/plugin.xml", "<idea-plugin/>"),
            ("intellij.platform.commercial.xml", ORIGINAL),
            ("intellij.platform.cs.xml", "<idea-plugin/>"),
            ("META-INF/other.xml", "<a/>"),
            ("a/A.class", "a"),
        ],
        &[
            ("META-INF/plugin.xml", "<idea-plugin/>"),
            ("intellij.platform.commercial.xml", SCRAMBLED),
            ("intellij.platform.cs.xml", "<idea-plugin/>"),
            ("META-INF/other.xml", "<b/>"),
            ("a/b.class", "b"),
        ],
    );
    assert_eq!(
        changed_descriptors(&[component], &replaced(&replacement)).unwrap(),
        module_changes()
    );
}

#[test]
fn a_change_of_the_plugin_descriptor_outside_a_plugin_directory_or_an_added_descriptor_is_refused() {
    let directory = TempDir::new();
    let (component, replacement) = replaced_jar(
        &directory,
        &[("META-INF/plugin.xml", "<idea-plugin/>")],
        &[("META-INF/plugin.xml", "<idea-plugin>x</idea-plugin>")],
    );
    require_error(
        changed_descriptors(&[component], &replaced(&replacement)),
        "the replacement of lib/commercial.jar changes META-INF/plugin.xml, and the jar is in no plugin directory",
    );

    let directory = TempDir::new();
    let (component, replacement) = replaced_jar(
        &directory,
        &[("META-INF/plugin.xml", "<idea-plugin/>")],
        &[("META-INF/plugin.xml", "<idea-plugin/>"), ("a.xml", "<idea-plugin/>")],
    );
    require_error(
        changed_descriptors(&[component], &replaced(&replacement)),
        "a.xml is only in the replacement",
    );
}

#[test]
fn the_plugin_classpath_embeds_the_descriptor_of_the_replacement() {
    let directory = TempDir::new();
    let (mut component, replacement) = replaced_jar(
        &directory,
        &[("intellij.platform.commercial.xml", ORIGINAL)],
        &[("intellij.platform.commercial.xml", SCRAMBLED)],
    );
    let part = directory.path().join("platform.part");
    write_file(
        &part,
        record(
            "remdev-plugin",
            &product_descriptor(&round_trip(ORIGINAL).unwrap()),
            &["remdev-plugin.jar"],
        ),
    );
    component.plugin_classpath_part = Some(part);
    component.manifest.plugin = true;
    let prefix_file = directory.path().join("prefix.bin");
    write_file(&prefix_file, prefix(ORIGINAL));
    let target = directory.path().join("home");

    write_plugin_classpath(&[component], &target, Some(&prefix_file), &replaced(&replacement)).unwrap();

    let mut expected = prefix(SCRAMBLED);
    expected.extend_from_slice(&1u16.to_be_bytes());
    expected.extend(record(
        "remdev-plugin",
        &product_descriptor(&round_trip(SCRAMBLED).unwrap()),
        &["remdev-plugin.jar"],
    ));
    assert_eq!(read_bytes(target.join(PLUGIN_CLASSPATH)), expected);
}

/// The plugin descriptor of a bundled plugin before and after ZKM.
fn plugin_descriptor(service: &str) -> String {
    format!(
        "<idea-plugin>\n  <id>com.example.p</id>\n  <extensions defaultExtensionNs=\"com.intellij\">\n    <applicationService serviceImplementation=\"{service}\"/>\n  </extensions>\n</idea-plugin>"
    )
}

#[test]
fn the_record_of_a_plugin_takes_its_changed_plugin_descriptor() {
    let original = plugin_descriptor("com.example.p.Service");
    let scrambled = plugin_descriptor("com.example.p.a");
    let changes = DescriptorChanges {
        modules: BTreeMap::new(),
        plugins: BTreeMap::from([(
            "p".to_owned(),
            ChangedDescriptor {
                original: original.clone(),
                replacement: scrambled.clone(),
            },
        )]),
    };
    let part = [
        record("p", &round_trip(&original).unwrap(), &["lib/p.jar"]),
        record("q", "<idea-plugin/>", &["lib/q.jar"]),
    ]
    .concat();
    let expected = [
        record("p", &round_trip(&scrambled).unwrap(), &["lib/p.jar"]),
        record("q", "<idea-plugin/>", &["lib/q.jar"]),
    ]
    .concat();
    assert_eq!(reembed_part(&part, &changes).unwrap(), expected);

    let other = record("p", "<idea-plugin/>", &["lib/p.jar"]);
    require_error(
        reembed_part(&other, &changes),
        "the record is not the round trip of the replaced META-INF/plugin.xml",
    );
}

/// `remdev-plugin` embeds in its jar only a content module that the mode of the product refuses, and its record embeds each
/// one.
#[test]
fn the_record_with_more_bodies_than_the_jar_takes_the_stamp_and_keeps_the_bodies() {
    let descriptor = |stamp: &str, vendor: &str, body: &str| {
        format!(
            "<idea-plugin>\n  <id>p</id>\n{stamp}  <vendor>{vendor}</vendor>\n  <description><![CDATA[<b>text</b>]]></description>\n  <content namespace=\"jetbrains\">\n    <module name=\"a.b\"{body}\n    <module name=\"a.refused\"><![CDATA[<idea-plugin>\n  <id>refused</id>\n</idea-plugin>]]></module>\n  </content>\n</idea-plugin>"
        )
    };
    let stamp = "  <version>271.12.0</version>\n  <idea-version since-build=\"271.12\" until-build=\"271.12\" />\n";
    let body = "><![CDATA[<idea-plugin>\n  <id>a</id>\n</idea-plugin>]]></module>";
    let changes = |replacement: String| DescriptorChanges {
        modules: BTreeMap::new(),
        plugins: BTreeMap::from([(
            "p".to_owned(),
            ChangedDescriptor {
                original: descriptor("", "JetBrains", " />"),
                replacement,
            },
        )]),
    };
    let part = record("p", &descriptor("", "JetBrains", body), &["lib/p.jar"]);
    assert_eq!(
        reembed_part(&part, &changes(descriptor(stamp, "JetBrains", " />"))).unwrap(),
        record("p", &descriptor(stamp, "JetBrains", body), &["lib/p.jar"])
    );
    for replacement in [descriptor(stamp, "Other", " />"), descriptor("", "Other", " />")] {
        require_error(
            reembed_part(&part, &changes(replacement)),
            "changes more than the version and the range",
        );
    }

    let other_body = record(
        "p",
        &descriptor("", "JetBrains", body).replace("<id>refused</id>", "<id>other</id>"),
        &["lib/p.jar"],
    );
    require_error(
        reembed_part(&other_body, &changes(descriptor(stamp, "JetBrains", " />"))),
        "the record is not the round trip of the replaced META-INF/plugin.xml",
    );
}

#[test]
fn a_replaced_jar_of_a_plugin_directory_gives_its_plugin_descriptor_change() {
    let directory = TempDir::new();
    let source = write_jar(&directory.path().join("inputs/p.jar"), &[("META-INF/plugin.xml", "<idea-plugin/>")]);
    let replacement = write_jar(
        &directory.path().join("zkm/plugins/p/lib/p.jar"),
        &[("META-INF/plugin.xml", "<idea-plugin>x</idea-plugin>")],
    );
    let manifest = with_entries(
        test_manifest("platform"),
        vec![sourced_entry("plugins/p/lib/p.jar", source.to_str().unwrap())],
    );
    let component = bound(&directory, manifest);
    let replaced = ReplacedFiles::from([(
        "plugins/p/lib/p.jar",
        ReplacedFile {
            source: &replacement,
            exec_path: "zkm/plugins/p/lib/p.jar",
            hash: 1,
        },
    )]);
    assert_eq!(
        changed_descriptors(&[component], &replaced).unwrap(),
        DescriptorChanges {
            modules: BTreeMap::new(),
            plugins: BTreeMap::from([(
                "p".to_owned(),
                ChangedDescriptor {
                    original: "<idea-plugin/>".to_owned(),
                    replacement: "<idea-plugin>x</idea-plugin>".to_owned(),
                },
            )]),
        }
    );
}
