// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The stamps of a published plugin. The assembly computes the scalars with `computePluginBuildNumber` and
//! `getCompatiblePlatformVersionRange`, and every `want` of a descriptor is the text that `doPatchPluginXml` produced.
//! A descriptor that states a version and no range is the exception: the platform puts the range before the version.

use super::{
    CompatibleBuildRange, VersionStamp, compatible_platform_version_range, plugin_build_number, plugin_version, write_plugin_version,
};
use crate::descriptorxml::{read, write};

#[test]
fn the_plugin_build_number() {
    for (name, build_number, want) in [
        (
            "a snapshot takes the fixed number and a nightly zero",
            "263.SNAPSHOT",
            "263.99999999.0",
        ),
        ("a three-segment snapshot needs no zero", "263.100.SNAPSHOT", "263.100.99999999"),
        ("a released number is unchanged", "263.100.5", "263.100.5"),
        ("a two-segment number takes a zero", "263.100", "263.100.0"),
    ] {
        assert_eq!(plugin_build_number(build_number).unwrap(), want, "{name}");
    }
}

/// The platform checks the result against Semantic Versioning and fails when it does not match
/// (`SnapshotBuildNumber.kt`). This check prevents a build number that reaches a jar unchecked.
#[test]
fn a_build_number_that_is_not_semantic_fails() {
    for build_number in ["263.x.1", "abc", "263..1"] {
        assert!(plugin_build_number(build_number).is_err(), "{build_number} must be refused");
    }
}

#[test]
fn the_compatible_platform_version_range() {
    for (name, range, build_number, since, until) in [
        (
            "exact pins both ends",
            CompatibleBuildRange::Exact,
            "263.100.5",
            "263.100.5",
            "263.100.5",
        ),
        (
            "newer over two segments keeps both in since",
            CompatibleBuildRange::NewerWithSameBaseline,
            "263.100",
            "263.100",
            "263.*",
        ),
        (
            "newer with the same baseline stars the baseline",
            CompatibleBuildRange::NewerWithSameBaseline,
            "263.100.5",
            "263.100",
            "263.*",
        ),
        (
            "restricted to same release over two segments stars the minor release",
            CompatibleBuildRange::RestrictedToSameRelease,
            "263.100",
            "263.100",
            "263.100.*",
        ),
        (
            "restricted to same release over three segments stars the minor release",
            CompatibleBuildRange::RestrictedToSameRelease,
            "263.100.5",
            "263.100",
            "263.100.*",
        ),
        (
            "restricted to same release with another shape pins both ends",
            CompatibleBuildRange::RestrictedToSameRelease,
            "263.SNAPSHOT",
            "263.SNAPSHOT",
            "263.SNAPSHOT",
        ),
        (
            "a build number of another shape pins both ends",
            CompatibleBuildRange::NewerWithSameBaseline,
            "263.SNAPSHOT",
            "263.SNAPSHOT",
            "263.SNAPSHOT",
        ),
    ] {
        assert_eq!(
            compatible_platform_version_range(range, build_number),
            (since.to_owned(), until.to_owned()),
            "{name}"
        );
    }
}

#[test]
fn a_range_name_is_read_strictly() {
    assert_eq!(CompatibleBuildRange::parse("EXACT").unwrap(), CompatibleBuildRange::Exact);
    assert_eq!(
        CompatibleBuildRange::parse("NEWER_WITH_SAME_BASELINE").unwrap(),
        CompatibleBuildRange::NewerWithSameBaseline
    );
    let refused = CompatibleBuildRange::parse("RESTRICTED_TO_SAME_RELEASE");
    assert!(refused.is_err(), "{refused:?}");
}

fn stamp(source: &str, build_number: &str, suffix: &str, range: CompatibleBuildRange) -> String {
    let mut element = read(source).unwrap_or_else(|error| panic!("read: {error:#}"));
    let stamp = VersionStamp::compute(build_number, suffix, range).unwrap_or_else(|error| panic!("stamp: {error:#}"));
    stamp.write(&mut element);
    assert_eq!(VersionStamp::read(&element), Some(stamp));
    write(&element)
}

/// The order of the two created elements is the part a reader cannot guess. The `version` goes after the anchor, and the
/// `idea-version` goes after the `version`.
#[test]
fn the_stamps_match_the_platform() {
    let newer = CompatibleBuildRange::NewerWithSameBaseline;
    for (name, source, want) in [
        (
            "with no anchor both created elements go to the front",
            "<idea-plugin><depends>x</depends></idea-plugin>",
            "<idea-plugin>\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" until-build=\"263.*\" />\n  <depends>x</depends>\n</idea-plugin>",
        ),
        (
            "id is the first anchor",
            "<idea-plugin><id>a</id><depends>x</depends></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" until-build=\"263.*\" />\n  <depends>x</depends>\n</idea-plugin>",
        ),
        (
            "name is the anchor when there is no id",
            "<idea-plugin><name>N</name><depends>x</depends></idea-plugin>",
            "<idea-plugin>\n  <name>N</name>\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" until-build=\"263.*\" />\n  <depends>x</depends>\n</idea-plugin>",
        ),
        (
            "id wins over name whatever the document order was",
            "<idea-plugin><name>N</name><id>a</id></idea-plugin>",
            "<idea-plugin>\n  <name>N</name>\n  <id>a</id>\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" until-build=\"263.*\" />\n</idea-plugin>",
        ),
        (
            "a prefixed id is not an anchor",
            "<idea-plugin xmlns:xi=\"http://www.w3.org/2001/XInclude\"><xi:id>a</xi:id><depends>x</depends></idea-plugin>",
            "<idea-plugin xmlns:xi=\"http://www.w3.org/2001/XInclude\">\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" until-build=\"263.*\" />\n  <xi:id>a</xi:id>\n  <depends>x</depends>\n</idea-plugin>",
        ),
        (
            "an existing idea-version keeps its position and its other attributes",
            "<idea-plugin><id>a</id><idea-version since-build=\"1\" other=\"k\"/></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" other=\"k\" until-build=\"263.*\" />\n</idea-plugin>",
        ),
        (
            "an existing version keeps its position and takes the new text",
            "<idea-plugin><id>a</id><version>9.9</version></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" until-build=\"263.*\" />\n</idea-plugin>",
        ),
        (
            "the created idea-version follows a version that is not next to the anchor",
            "<idea-plugin><id>a</id><depends>x</depends><version>9.9</version><depends>y</depends></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <depends>x</depends>\n  <version>263.100.5</version>\n  <idea-version since-build=\"263.100\" until-build=\"263.*\" />\n  <depends>y</depends>\n</idea-plugin>",
        ),
    ] {
        assert_eq!(stamp(source, "263.100.5", "", newer), want, "{name}");
    }
}

#[test]
fn the_suffix_follows_the_version_and_an_exact_range_pins_both_ends() {
    assert_eq!(
        stamp(
            "<idea-plugin><id>a</id></idea-plugin>",
            "263.SNAPSHOT",
            "-linux-x86_64",
            CompatibleBuildRange::Exact
        ),
        "<idea-plugin>\n  <id>a</id>\n  <version>263.99999999.0-linux-x86_64</version>\n  <idea-version since-build=\"263.SNAPSHOT\" until-build=\"263.SNAPSHOT\" />\n</idea-plugin>"
    );
}

/// The descriptor of a build from the sources states the version alone. The late stamp of that descriptor has the bytes
/// of the stamp of the source, so a published zip does not depend on the version in the descriptor.
#[test]
fn a_late_stamp_replaces_the_version_of_a_build_from_the_sources() {
    for source in [
        "<idea-plugin><id>a</id><depends>x</depends></idea-plugin>",
        "<idea-plugin><name>N</name><version>@snapshot@</version><depends>x</depends></idea-plugin>",
    ] {
        let mut element = read(source).unwrap();
        write_plugin_version(&mut element, &plugin_version("271.SNAPSHOT", "-IJ").unwrap());
        let descriptor = write(&element);
        assert!(descriptor.contains("<version>271.99999999.0-IJ</version>"), "{descriptor}");
        assert!(
            !descriptor.contains("idea-version") && !descriptor.contains("@snapshot@"),
            "{descriptor}"
        );
        assert_eq!(VersionStamp::read(&element), None);
        assert_eq!(
            stamp(&descriptor, "271.7777", "-IJ", CompatibleBuildRange::Exact),
            stamp(source, "271.7777", "-IJ", CompatibleBuildRange::Exact)
        );
    }
}

#[test]
fn a_build_number_that_is_not_semantic_gives_no_stamp() {
    let refused = VersionStamp::compute("263.x.1", "", CompatibleBuildRange::Exact);
    assert!(refused.is_err(), "{refused:?}");
}

#[test]
fn a_descriptor_without_a_version_or_a_range_has_no_stamp() {
    for source in [
        "<idea-plugin><version>1</version></idea-plugin>",
        "<idea-plugin><version>1</version><idea-version since-build=\"1\"/></idea-plugin>",
        "<idea-plugin><idea-version since-build=\"1\" until-build=\"1\"/></idea-plugin>",
    ] {
        assert_eq!(VersionStamp::read(&read(source).unwrap()), None, "{source}");
    }
}
