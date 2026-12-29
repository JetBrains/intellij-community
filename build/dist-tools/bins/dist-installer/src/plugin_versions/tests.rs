// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::path::Path;

use appinfo::plugin_stamps::CompatibleBuildRange;
use component::plugin_classpath;
use testkit::{TempDir, require_error, write_file};

use super::{Request, check};

const MODULE: &str = "intellij.jcef.plugin";

fn descriptor(stamp: &str) -> String {
    format!("<idea-plugin>\n  <id>jcef</id>\n{stamp}</idea-plugin>")
}

fn stamp(version: &str, until_build: &str) -> String {
    format!("  <version>{version}</version>\n  <idea-version since-build=\"271.12\" until-build=\"{until_build}\" />\n")
}

/// An installer with one plugin, whose record states `descriptor`, and with one plugin of another build.
fn request(root: &Path, descriptor: &str) -> Request {
    let mut data = vec![3, 0, 0, 0, 0, 0, 2];
    data.extend(plugin_classpath::record("jcef", descriptor.as_bytes(), &["lib/jcef.jar"]).unwrap());
    data.extend(
        plugin_classpath::record(
            "laravel",
            b"<idea-plugin><version>12.1</version></idea-plugin>",
            &["lib/laravel.jar"],
        )
        .unwrap(),
    );
    let classpath = root.join("plugin-classpath.txt");
    write_file(&classpath, data);
    let layout = root.join("resolved-layout.json");
    write_file(
        &layout,
        serde_json::json!({"version": 1, "entries": [
            {"kind": "file", "path": "plugins/plugin-classpath.txt", "source": classpath, "metadata": true}
        ]})
        .to_string(),
    );
    let content = root.join("content.json");
    write_file(
        &content,
        serde_json::json!({"plugins": [
            {"descriptorModule": "intellij.product", "entries": []},
            {"descriptorModule": MODULE, "entries": [{"kind": "module", "name": MODULE, "path": "plugins/jcef/lib/jcef.jar"}]}
        ]})
        .to_string(),
    );
    let plugin_stamps = root.join("plugin-stamps.txt");
    write_file(&plugin_stamps, format!("{MODULE}\t-mac-arm64\t\n"));
    Request {
        layout,
        content,
        plugin_stamps,
        build_number: "271.12".to_owned(),
        compatible_build_range: CompatibleBuildRange::Exact,
    }
}

#[test]
fn accepts_the_stamp_of_the_published_zip() {
    let temp = TempDir::new();
    check(&request(temp.path(), &descriptor(&stamp("271.12.0-mac-arm64", "271.12")))).unwrap();
}

#[test]
fn names_a_plugin_with_another_version_or_range() {
    let temp = TempDir::new();
    for (stamp, actual) in [
        (String::new(), "no installer stamp"),
        // What the descriptor of a build from the sources states: the late step did not run
        ("  <version>271.99999999.0-mac-arm64</version>\n".to_owned(), "no installer stamp"),
        (
            stamp("271.99999999.0-mac-arm64", "271.12"),
            "271.99999999.0-mac-arm64 (271.12 to 271.12)",
        ),
        (stamp("271.12.0", "271.12"), "271.12.0 (271.12 to 271.12)"),
        (stamp("271.12.0-mac-arm64", "271.*"), "271.12.0-mac-arm64 (271.12 to 271.*)"),
    ] {
        require_error(
            check(&request(temp.path(), &descriptor(&stamp))),
            &format!("{MODULE}: {actual}, expected 271.12.0-mac-arm64 (271.12 to 271.12)"),
        );
    }
}

#[test]
fn names_a_plugin_without_a_row_or_a_record() {
    let temp = TempDir::new();
    let without_row = request(temp.path(), &descriptor(""));
    write_file(&without_row.plugin_stamps, "");
    require_error(check(&without_row), &format!("{MODULE}: the stamps table has no line"));

    let without_record = request(temp.path(), &descriptor(""));
    write_file(temp.path().join("plugin-classpath.txt"), [3, 0, 0, 0, 0, 0, 0]);
    require_error(
        check(&without_record),
        &format!("{MODULE}: plugins/plugin-classpath.txt has no record"),
    );
}
