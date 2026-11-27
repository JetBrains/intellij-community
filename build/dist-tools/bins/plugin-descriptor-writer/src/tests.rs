// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The request surface of the plugin mode.
//!
//! These cases cover three things. They cover the spelling of the options that the rule states, and the scalars that
//! this binary computes from the build number. They also cover the refusal of a request that the rule cannot state.
//! The curated cases of `descriptorxml`, `stamps` and `structural` gate the bytes. `./build/dist.cmd snapshot diff`
//! gates them over a composed distribution.

use std::path::{Path, PathBuf};

use testkit::{TempDir, read_text, require_absent, write_file};

use crate::test_support::{build_number_file, descriptor_jar, lines, option_lines, path_string, run_arguments, run_request};
use crate::{Mode, take_mode};

fn path(dir: &Path, name: &str) -> String {
    path_string(&dir.join(name))
}

/// `DIST_PINNED_BUILD_DATE_IN_SECONDS`: 2026-01-01T00:00:00Z.
const PINNED_BUILD_DATE: &str = "--build-date-seconds=1767225600";

/// The range that the rule states for every plugin without an exact version.
const DEV_RANGE: &str = "--compatible-build-range=NEWER_WITH_SAME_BASELINE";

#[test]
fn the_whole_request_is_patched() {
    let dir = TempDir::new();
    let dir = dir.path();
    let source = dir.join("plugin.xml");
    let output = dir.join("out").join("intellij.example.plugin.xml");
    write_file(
        &source,
        "<idea-plugin xmlns:xi=\"http://www.w3.org/2001/XInclude\"><id>a</id>\
         <description>&lt;b&gt;x&lt;/b&gt;</description>\
         <xi:include href=\"extra.xml\"/>\
         <content><module name=\"a.b\"/><module name=\"dropped\"/></content></idea-plugin>",
    );
    write_file(dir.join("extra.xml"), "<idea-plugin><extensions/></idea-plugin>");
    write_file(dir.join("a.b.xml"), "<idea-plugin package=\"a.b\"/>");

    let request = vec![
        format!("--out={}", path_string(&output)),
        "--main-module=intellij.example".to_owned(),
        format!("--source={}", path_string(&source)),
        format!("--build-number-file={}", build_number_file(dir, "263.SNAPSHOT")),
        DEV_RANGE.to_owned(),
        "--retain-product-descriptor=false".to_owned(),
        "--embed-content-modules=true".to_owned(),
        "--refused-content-module=dropped".to_owned(),
        "--separate-jar=a.b".to_owned(),
        format!("--plugin-descriptor=META-INF/extra.xml={}", path(dir, "extra.xml")),
        format!("--plugin-descriptor=a.b.xml={}", path(dir, "a.b.xml")),
    ];
    assert_eq!(run_request(dir, &request), 0);

    // `263.SNAPSHOT` with the fixed snapshot segment gives the version. The range comes from the **build number** and
    // not from that version, the way the assembly calls `getCompatiblePlatformVersionRange`. `263.SNAPSHOT` matches no
    // numeric shape, so both ends are the build number itself. That is what `//build:idea_air_dist` stamps today.
    assert_eq!(
        read_text(&output),
        "<idea-plugin xmlns:xi=\"http://www.w3.org/2001/XInclude\">
  <id>a</id>
  <version>263.99999999.0</version>
  <idea-version since-build=\"263.SNAPSHOT\" until-build=\"263.SNAPSHOT\" />
  <description><![CDATA[<b>x</b>]]></description>
  <extensions />
  <content>
    <module name=\"a.b\"><![CDATA[<idea-plugin package=\"a.b\" separate-jar=\"true\" />]]></module>
  </content>
</idea-plugin>"
    );
}

#[test]
fn reserialization_precedes_content_embedding() {
    let plugin = Plugin::new(
        "<idea-plugin><description><![CDATA[<b>x</b>]]></description>\
         <content><module name=\"a.b\"/></content></idea-plugin>",
    );
    let mut request = plugin.embedding_request("<idea-plugin package=\"a.b\"/>");
    request.push("--reserialize-before-content-embedding=true".to_owned());
    assert_eq!(plugin.run(&request), 0);

    let got = plugin.output_text();
    assert!(
        got.contains("<description>&lt;b&gt;x&lt;/b&gt;</description>"),
        "the source CDATA was not normalized before embedding:\n{got}"
    );
    assert!(
        got.contains("<module name=\"a.b\"><![CDATA[<idea-plugin package=\"a.b\" />]]></module>"),
        "the embedded descriptor did not keep CDATA:\n{got}"
    );
}

/// `--reserialized-output` adds the descriptor after one more round trip. The plugin classpath record embeds that form
/// (`generatePluginClassPathFromOrderedAssets` of `orderedAssets.kt`). The main output stays as it was.
#[test]
fn a_reserialized_output_is_written_next_to_the_descriptor() {
    let plugin = Plugin::new("<idea-plugin><id>a</id><content><module name=\"a.b\"/></content></idea-plugin>");
    let reserialized = plugin.dir().join("reserialized").join("plugin.xml");
    let mut request =
        plugin.embedding_request("<idea-plugin package=\"a.b\"><description><![CDATA[<b>x</b>]]></description></idea-plugin>");
    request.push(format!("--reserialized-output={}", path_string(&reserialized)));
    assert_eq!(plugin.run(&request), 0);

    let got = plugin.output_text();
    assert!(
        got.contains("<module name=\"a.b\"><![CDATA[<idea-plugin package=\"a.b\">"),
        "the main output lost its embedded CDATA:\n{got}"
    );
    assert_eq!(
        read_text(&reserialized),
        "<idea-plugin>
  <id>a</id>
  <version>263.100.5</version>
  <idea-version since-build=\"263.100\" until-build=\"263.*\" />
  <content>
    <module name=\"a.b\">&lt;idea-plugin package=&quot;a.b&quot;&gt;
  &lt;description&gt;&amp;lt;b&amp;gt;x&amp;lt;/b&amp;gt;&lt;/description&gt;
&lt;/idea-plugin&gt;</module>
  </content>
</idea-plugin>"
    );
}

/// The descriptor of the plugin `a` with no other element.
const PLUGIN_A: &str = "<idea-plugin><id>a</id></idea-plugin>";

/// A temporary directory with the descriptor source `plugin.xml` and the output path `plugin.out.xml`.
struct Plugin {
    dir: TempDir,
    source: PathBuf,
    output: PathBuf,
}

impl Plugin {
    fn new(descriptor: &str) -> Self {
        let dir = TempDir::new();
        let source = dir.path().join("plugin.xml");
        let output = dir.path().join("plugin.out.xml");
        write_file(&source, descriptor);
        Self { dir, source, output }
    }

    fn dir(&self) -> &Path {
        self.dir.path()
    }

    /// The request with the build number `263.100.5`.
    fn request(&self) -> Vec<String> {
        minimal_request(self.dir(), &self.source, &self.output, "263.100.5")
    }

    /// The request with the build number `263.100.5` that retains `product-descriptor`.
    fn retained_request(&self) -> Vec<String> {
        self.retained_request_with_build_number("263.100.5")
    }

    /// The request with `build_number` that retains `product-descriptor`.
    fn retained_request_with_build_number(&self, build_number: &str) -> Vec<String> {
        let mut request = minimal_request(self.dir(), &self.source, &self.output, build_number);
        request.extend(["--retain-product-descriptor=true".to_owned(), PINNED_BUILD_DATE.to_owned()]);
        request
    }

    /// The request that embeds the content module `a.b`, whose descriptor holds `descriptor`.
    fn embedding_request(&self, descriptor: &str) -> Vec<String> {
        let path = self.dir().join("a.b.xml");
        write_file(&path, descriptor);
        let mut request = self.request();
        request.extend([
            "--embed-content-modules=true".to_owned(),
            format!("--plugin-descriptor=a.b.xml={}", path_string(&path)),
        ]);
        request
    }

    /// Writes the request into a flag file of the directory, runs it and returns the exit code.
    fn run(&self, request: &[String]) -> u8 {
        run_request(self.dir(), request)
    }

    fn output_text(&self) -> String {
        read_text(&self.output)
    }
}

/// The request of a plugin that drops `product-descriptor`. It names no application info.
fn minimal_request(dir: &Path, source: &Path, output: &Path, build_number: &str) -> Vec<String> {
    vec![
        format!("--out={}", path_string(output)),
        "--main-module=intellij.example".to_owned(),
        format!("--source={}", path_string(source)),
        format!("--build-number-file={}", build_number_file(dir, build_number)),
        DEV_RANGE.to_owned(),
    ]
}

/// Without `--reserialized-output`, no second file is written. No `.SNAPSHOT`, so the version is the build number.
/// The range is `NEWER_WITH_SAME_BASELINE`: the number without its last segment, and the baseline with a star.
#[test]
fn a_minimal_request_writes_one_descriptor() {
    let plugin = Plugin::new(PLUGIN_A);
    assert_eq!(plugin.run(&plugin.request()), 0);
    assert_eq!(
        plugin.output_text(),
        "<idea-plugin>\n  <id>a</id>\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" until-build=\"263.*\" />\n</idea-plugin>"
    );
    let entries = std::fs::read_dir(plugin.dir()).unwrap().count();
    assert_eq!(
        entries, 4,
        "the source, the build number, the flag file and the output are the only files"
    );
}

/// Every rule passes its options in one flag file, so direct arguments are refused.
#[test]
fn the_request_is_one_flag_file() {
    let plugin = Plugin::new(PLUGIN_A);
    let flagfile = format!("--flagfile={}", crate::test_support::request_file(plugin.dir(), &[]));
    for arguments in [
        Vec::new(),
        plugin.request(),
        vec![flagfile.clone(), flagfile],
        lines(&["--flagfile"]),
    ] {
        assert_eq!(run_arguments(&arguments), 1, "{arguments:?}");
    }
    require_absent(&plugin.output);
}

/// A flag file that does not exist fails the request.
#[test]
fn a_missing_flag_file_is_refused() {
    let dir = TempDir::new();
    let flagfile = format!("--flagfile={}", path(dir.path(), "absent.txt"));
    assert_eq!(run_arguments(&[flagfile]), 1);
}

/// `EXACT` pins both ends to the build number (`CompatibleBuildRange.EXACT` of `PluginXmlPatcher.kt`). The rule states it
/// for a layout with `pluginCompatibilityExactVersion`.
#[test]
fn an_exact_range_pins_both_ends() {
    let plugin = Plugin::new(PLUGIN_A);
    let mut request = plugin.request();
    request.retain(|line| line != DEV_RANGE);
    request.extend(lines(&["--compatible-build-range=EXACT", "--version-suffix=-IJ"]));
    assert_eq!(plugin.run(&request), 0);
    let got = plugin.output_text();
    assert!(got.contains("<version>263.100.5-IJ</version>"), "{got}");
    assert!(got.contains("since-build=\"263.100.5\" until-build=\"263.100.5\""), "{got}");
}

/// The rule states `EXACT` or `NEWER_WITH_SAME_BASELINE`. Every other name of `CompatibleBuildRange` is refused like an
/// unknown one, and so is a request without a range.
#[test]
fn a_compatible_build_range_other_than_the_stated_ones_is_refused() {
    for range in [
        Some("RESTRICTED_TO_SAME_RELEASE"),
        Some("ANY_WITH_SAME_BASELINE"),
        Some("SAME_RELEASE"),
        Some(""),
        None,
    ] {
        let plugin = Plugin::new(PLUGIN_A);
        let mut request = plugin.request();
        request.retain(|line| line != DEV_RANGE);
        request.extend(range.map(|range| format!("--compatible-build-range={range}")));
        assert_eq!(plugin.run(&request), 1, "{range:?}");
        require_absent(&plugin.output);
    }
}

/// An option that the parser does not know fails the run. That keeps the rule and this binary on one spelling: a rule
/// that grows an option reaches this parser or fails here. The list also holds `--platform-descriptor`, `--plugin-module`
/// and `--platform-module`, which no rule states.
#[test]
fn an_unknown_option_is_refused() {
    for unknown in [
        "--not-an-option=1",
        "--platform-descriptor=META-INF/a.xml=a.xml",
        "--plugin-module=intellij.example",
        "--platform-module=intellij.platform.core",
        "--",
        "-x",
        "-x=1",
        "positional",
        "positional=1",
        "",
    ] {
        let plugin = Plugin::new(PLUGIN_A);
        let mut request = plugin.request();
        request.push(unknown.to_owned());
        assert_eq!(plugin.run(&request), 1, "{unknown:?}");
        require_absent(&plugin.output);
    }
}

/// A scalar option takes one value, as `--name=value`, and the rules state it once.
#[test]
fn a_valueless_or_repeated_option_is_refused() {
    for request in [
        &["--out"][..],
        &["--compatible-build-range"][..],
        &["--retain-product-descriptor"][..],
        &["--refused-content-module"][..],
        &["--out=a", "--out=b"][..],
        &["--compatible-build-range=EXACT", "--compatible-build-range=EXACT"][..],
        &["--retain-product-descriptor=true", "--retain-product-descriptor=false"][..],
        &["--source=a.xml", "--source=b.xml"][..],
    ] {
        let plugin = Plugin::new(PLUGIN_A);
        let mut lines = plugin.request();
        let names: Vec<&str> = request.iter().map(|line| line.split('=').next().unwrap()).collect();
        lines.retain(|line| !names.contains(&line.split('=').next().unwrap()));
        lines.extend(request.iter().map(|line| (*line).to_owned()));
        assert_eq!(plugin.run(&lines), 1, "{request:?}");
        require_absent(&plugin.output);
    }
}

/// A boolean is strict, the way Kotlin's `toBooleanStrict` is.
#[test]
fn a_loose_boolean_is_refused() {
    assert_one_more_option_is_refused("--retain-product-descriptor=yes");
}

/// Fails unless the writer refuses the request of [`PLUGIN_A`] with one more `option`, as a usage error, and writes no
/// output.
#[track_caller]
fn assert_one_more_option_is_refused(option: &str) {
    let plugin = Plugin::new(PLUGIN_A);
    let mut request = plugin.request();
    request.push(option.to_owned());
    assert_eq!(plugin.run(&request), 1, "{option}");
    require_absent(&plugin.output);
}

/// Only a retained `product-descriptor` reads the build date. The rule states it for no other plugin, so the writer
/// refuses it as unknown.
#[test]
fn a_build_date_without_a_retained_product_descriptor_is_refused() {
    assert_one_more_option_is_refused(PINNED_BUILD_DATE);
}

/// The descriptor writer reads no application info, so the rule states no application info option. The writer
/// refuses each one as unknown, also for a retained `product-descriptor`.
#[test]
fn an_application_info_option_is_refused() {
    for option in [
        "--application-info-source=info.xml",
        "--host-application-info-source=host.xml",
        "--replacement=RELEASE_DATE=",
    ] {
        let plugin = Plugin::new(PLUGIN_A);
        let mut request = plugin.retained_request();
        request.push(option.to_owned());
        assert_eq!(plugin.run(&request), 1, "{option}");
        require_absent(&plugin.output);
        assert_one_more_option_is_refused(option);
    }
}

#[test]
fn a_missing_required_option_is_refused() {
    let dir = TempDir::new();
    let dir = dir.path();
    let source = path_string(&dir.join("plugin.xml"));
    write_file(dir.join("plugin.xml"), "<idea-plugin/>");
    let source_option = format!("--source={source}");
    for complete in [
        &["--out=o", "--main-module=m", &source_option, "--build-number-file=b", DEV_RANGE][..],
        &[
            "--out=o",
            "--main-module=m",
            &source_option,
            "--build-number-file=b",
            DEV_RANGE,
            "--retain-product-descriptor=true",
            PINNED_BUILD_DATE,
        ][..],
    ] {
        require_each_option(dir, complete);
    }
}

/// Fails unless the request without any one line of `complete` exits with 1. The retain switch itself is optional.
fn require_each_option(dir: &Path, complete: &[&str]) {
    for (index, name) in complete.iter().enumerate() {
        let request: Vec<&str> = complete
            .iter()
            .enumerate()
            .filter(|(other, _)| *other != index)
            .map(|(_, line)| *line)
            .collect();
        assert_eq!(run_request(dir, &lines(&request)), 1, "no {name}");
    }
}

/// A descriptor pair must have the form `<load path>=<file>`, and a load path takes one declaration.
#[test]
fn a_malformed_descriptor_pair_is_refused() {
    let dir = TempDir::new();
    let dir = dir.path();
    for request in [
        &["--plugin-descriptor=no-separator"][..],
        &["--plugin-descriptor==only-a-file"][..],
        &["--plugin-descriptor=a.xml=one.xml", "--plugin-descriptor=a.xml=two.xml"][..],
    ] {
        assert_eq!(run_request(dir, &lines(request)), 1, "{request:?}");
    }
}

/// A second source is refused, in both of its spellings.
#[test]
fn a_second_source_is_refused() {
    let dir = TempDir::new();
    let dir = dir.path();
    for request in [
        &["--source=a.xml", "--source-in-jar=META-INF/plugin.xml=b.jar"][..],
        &["--source-in-jar=META-INF/plugin.xml"][..],
    ] {
        assert_eq!(run_request(dir, &lines(request)), 1, "{request:?}");
    }
}

/// `--source-in-jar` reads the descriptor from an entry of a jar.
#[test]
fn a_source_in_a_jar_is_read() {
    let dir = TempDir::new();
    let dir = dir.path();
    let jar = descriptor_jar(
        dir,
        "plugin.jar",
        &[("META-INF/plugin.xml", "<idea-plugin><id>from.jar</id></idea-plugin>")],
    );
    let output = dir.join("plugin.out.xml");
    let request = vec![
        format!("--out={}", path_string(&output)),
        "--main-module=intellij.example".to_owned(),
        format!("--source-in-jar=META-INF/plugin.xml={jar}"),
        format!("--build-number-file={}", build_number_file(dir, "263.100.5")),
        DEV_RANGE.to_owned(),
    ];
    assert_eq!(run_request(dir, &request), 0);
    assert!(read_text(&output).contains("<id>from.jar</id>"));
}

/// `--plugin-descriptor-in-jar` seeds the cache from the first jar that has the entry. A load path that a file and a
/// jar both answer fails, because the rule refuses it too.
#[test]
fn a_plugin_descriptor_in_a_jar_is_read() {
    let dir = TempDir::new();
    let dir = dir.path();
    let source = dir.join("plugin.xml");
    write_file(
        &source,
        "<idea-plugin xmlns:xi=\"http://www.w3.org/2001/XInclude\"><xi:include href=\"/META-INF/extra.xml\"/></idea-plugin>",
    );
    let first = descriptor_jar(dir, "first.jar", &[("unrelated.xml", "<idea-plugin/>")]);
    let second = descriptor_jar(
        dir,
        "second.jar",
        &[("META-INF/extra.xml", "<idea-plugin><from-jar/></idea-plugin>")],
    );
    let output = dir.join("plugin.out.xml");
    let mut request = minimal_request(dir, &source, &output, "263.100.5");
    request.push(format!("--plugin-descriptor-in-jar=META-INF/extra.xml={first}"));
    request.push(format!("--plugin-descriptor-in-jar=META-INF/extra.xml={second}"));
    assert_eq!(run_request(dir, &request), 0);
    assert!(read_text(&output).contains("<from-jar />"), "{}", read_text(&output));

    std::fs::remove_file(&output).unwrap();
    write_file(dir.join("extra.xml"), "<idea-plugin><from-file/></idea-plugin>");
    request.push(format!("--plugin-descriptor=META-INF/extra.xml={}", path(dir, "extra.xml")));
    assert_eq!(run_request(dir, &request), 1);
    require_absent(&output);
}

/// A marker row patches the raw text before the round trip.
#[test]
fn a_marker_row_patches_the_raw_text() {
    let plugin = Plugin::new("<idea-plugin><id>a</id><dependencies><!-- OS/ARCH-DEPENDENCY-PLACEHOLDER --></dependencies></idea-plugin>");
    let mut request = plugin.request();
    request.push("--marker=os-arch:linux:arm64".to_owned());
    assert_eq!(plugin.run(&request), 0);
    assert!(
        plugin.output_text().contains(
            "  <dependencies>\n    <plugin id=\"com.intellij.modules.os.linux\" />\n    <plugin id=\"com.intellij.modules.arch.arm64\" />\n  </dependencies>"
        ),
        "{}",
        plugin.output_text()
    );
}

/// A failure of any stage must leave no output behind. A half-patched descriptor that looks written is worse than a
/// failed action. A wrong descriptor fails at class-load time inside the IDE, where nothing here can see it.
#[test]
fn a_failed_stage_writes_no_output() {
    for (name, descriptor) in [
        (
            "an unresolvable include",
            "<idea-plugin xmlns:xi=\"http://www.w3.org/2001/XInclude\"><xi:include href=\"absent.xml\"/></idea-plugin>",
        ),
        (
            "an undeclared content module",
            "<idea-plugin><content><module name=\"a.b\"/></content></idea-plugin>",
        ),
        ("a malformed descriptor", "<idea-plugin><id>a</id>"),
        ("an unsupported construct", "<!DOCTYPE idea-plugin><idea-plugin/>"),
    ] {
        let plugin = Plugin::new(descriptor);
        assert_eq!(plugin.run(&plugin.request()), 1, "{name}");
        require_absent(&plugin.output);
    }
}

/// A build number that the semantic-version check of the platform refuses must fail here too, and not reach a jar
/// (`computePluginBuildNumber` of `SnapshotBuildNumber.kt`).
#[test]
fn a_build_number_that_is_not_semantic_is_refused() {
    let dir = TempDir::new();
    let dir = dir.path();
    let source = dir.join("plugin.xml");
    write_file(&source, "<idea-plugin/>");
    assert_eq!(run_request(dir, &minimal_request(dir, &source, &dir.join("o.xml"), "263.x.1")), 1);
}

#[test]
fn an_unreadable_source_fails() {
    let dir = TempDir::new();
    let dir = dir.path();
    let request = minimal_request(dir, &dir.join("absent.xml"), &dir.join("o.xml"), "263.100.5");
    assert_eq!(run_request(dir, &request), 1);
}

#[test]
fn mode_selection() {
    for (values, want) in [
        (&[][..], None),
        (&["--out=o", "--source=s"][..], None),
        (&["--out=o", "--embedded-product"][..], Some(Mode::EmbeddedProduct)),
        (&["--product-descriptor", "--out=o"][..], Some(Mode::ProductDescriptor)),
        (&["--application-info", "--out=o"][..], Some(Mode::ApplicationInfo)),
        (&["--out=o", "--stamp-application-info"][..], Some(Mode::StampApplicationInfo)),
        (&["--bound-modules", "--out=o"][..], Some(Mode::BoundModules)),
        // A value option of the frontend mode is not the mode of a product.
        (
            &["--application-info", "--product-application-info=p.xml"][..],
            Some(Mode::ApplicationInfo),
        ),
    ] {
        let got = take_mode(&mut option_lines(values)).unwrap_or_else(|error| panic!("{values:?}: {error:#}"));
        assert_eq!(got, want, "{values:?}");
    }
}

#[test]
fn invalid_modes_are_refused() {
    for modes in [
        &["--embedded-product", "--embedded-product"][..],
        &["--application-info", "--application-info"][..],
        &["--embedded-product", "--application-info"][..],
        &["--application-info", "--embedded-product"][..],
        &["--embedded-product", "--product-descriptor"][..],
        &["--application-info", "--stamp-application-info"][..],
        &["--bound-modules", "--embedded-product"][..],
        &["--bound-modules=true"][..],
        &["--product-descriptor=true"][..],
        &["--stamp-application-info="][..],
        &["--embedded-product=true"][..],
        &["--embedded-product="][..],
        &["--application-info=true"][..],
        &["--application-info="][..],
    ] {
        let dir = TempDir::new();
        let dir = dir.path();
        let output = dir.join("output.xml");
        let mut request = vec![format!("--out={}", path_string(&output)), "--source=unused.xml".to_owned()];
        request.extend(lines(modes));
        let values: Vec<&str> = request.iter().map(String::as_str).collect();
        assert!(take_mode(&mut option_lines(&values)).is_err(), "{modes:?}");
        assert_eq!(run_request(dir, &request), 1, "{modes:?}");
        require_absent(&output);
    }
}

/// The stamps of a retained `product-descriptor` come from the build number and the pinned build date, and the writer
/// reads no application info. `271` is the release 2027.1, so the release version is `2027100`. A `.SNAPSHOT` build
/// number sets `eap`, and a numeric one clears it. The range is the stated one in both cases.
#[test]
fn the_stamps_come_from_the_build_number_and_the_build_date() {
    for (build_number, descriptor, range) in [
        (
            "271.SNAPSHOT",
            r#"<product-descriptor code="X" release-date="20260101" release-version="2027100" eap="true" />"#,
            r#"since-build="271.SNAPSHOT" until-build="271.SNAPSHOT""#,
        ),
        (
            "263.100.5",
            r#"<product-descriptor code="X" release-date="20260101" release-version="2026300" />"#,
            r#"since-build="263.100" until-build="263.*""#,
        ),
    ] {
        let plugin = Plugin::new(
            r#"<idea-plugin><id>a</id><product-descriptor code="X" release-date="__DATE__" release-version="__VERSION__" eap="true"/></idea-plugin>"#,
        );
        assert_eq!(
            plugin.run(&plugin.retained_request_with_build_number(build_number)),
            0,
            "{build_number}"
        );
        let got = plugin.output_text();
        assert!(got.contains(descriptor), "{build_number}:\n{got}");
        assert!(got.contains(range), "{build_number}:\n{got}");
    }
}

/// A release date that the descriptor states wins, unless it starts with `__`. Two Rider plugins state one.
#[test]
fn a_stated_release_date_wins() {
    let plugin = Plugin::new(r#"<idea-plugin><id>a</id><product-descriptor code="X" release-date="20270401"/></idea-plugin>"#);
    assert_eq!(plugin.run(&plugin.retained_request_with_build_number("271.SNAPSHOT")), 0);
    let got = plugin.output_text();
    assert!(
        got.contains(r#"<product-descriptor code="X" release-date="20270401" eap="true" release-version="2027100" />"#),
        "{got}"
    );
}

/// The rule states no stamp value, so the three old stamp options are unknown.
#[test]
fn the_old_stamp_options_are_refused() {
    for option in ["--eap=true", "--release-date=20260101", "--release-version=2026300"] {
        assert_one_more_option_is_refused(option);
    }
}

/// A build date that is no number of seconds is a request that the rule cannot state. A build number without a
/// baseline of three digits names no release version, so the inputs cannot satisfy the request.
#[test]
fn a_bad_stamp_input_is_refused() {
    let plugin = Plugin::new(PLUGIN_A);
    let mut request = plugin.retained_request();
    request.retain(|line| line != PINNED_BUILD_DATE);
    request.push("--build-date-seconds=soon".to_owned());
    assert_eq!(plugin.run(&request), 1);
    require_absent(&plugin.output);

    for build_number in ["2027.1", "27.1", "27a.1"] {
        let plugin = Plugin::new(PLUGIN_A);
        assert_eq!(
            plugin.run(&plugin.retained_request_with_build_number(build_number)),
            1,
            "{build_number}"
        );
        require_absent(&plugin.output);
    }
}
