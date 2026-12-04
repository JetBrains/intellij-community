use std::collections::BTreeMap;
use std::fs::File;
use std::path::{Path, PathBuf};

use component::plugin_classpath::PLUGIN_CLASSPATH;
use testkit::{TempDir, read_bytes, require_error, write_file};

use super::{ChangedDescriptor, append_java_utf, append_sized, changed_descriptors, reembed, reembed_part, reembed_prefix, round_trip};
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
    require_error(reembed_prefix(&long, &change()), "1 bytes follow the descriptor");
}

#[test]
fn each_record_of_a_part_gets_the_new_descriptor() {
    let untouched = record("other", "<idea-plugin/>", &["other.jar"]);
    let jars = ["remdev-plugin.jar", "modules/x.jar"];
    let mut part = untouched.clone();
    part.extend(record("remdev-plugin", &product_descriptor(&round_trip(ORIGINAL).unwrap()), &jars));
    let mut expected = untouched;
    expected.extend(record("remdev-plugin", &product_descriptor(&round_trip(SCRAMBLED).unwrap()), &jars));
    assert_eq!(reembed_part(&part, &change()).unwrap(), expected);
    require_error(reembed_part(&part[..part.len() - 1], &change()), "inside a field of");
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
    assert_eq!(changed_descriptors(&[component], &replaced(&replacement)).unwrap(), change());
}

#[test]
fn a_change_of_the_plugin_descriptor_or_an_added_descriptor_is_refused() {
    let directory = TempDir::new();
    let (component, replacement) = replaced_jar(
        &directory,
        &[("META-INF/plugin.xml", "<idea-plugin/>")],
        &[("META-INF/plugin.xml", "<idea-plugin>x</idea-plugin>")],
    );
    require_error(
        changed_descriptors(&[component], &replaced(&replacement)),
        "META-INF/plugin.xml changed, and the plugin classpath embeds it with the stamps of the plugin",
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
