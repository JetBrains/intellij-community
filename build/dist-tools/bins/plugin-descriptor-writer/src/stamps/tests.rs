// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The curated stamps cases. Every `want` is the text that
//! `doPatchPluginXml` produced on a real classpath, over the same source and the same scalars.
//!
//! The stage adds no version and no range, so a descriptor without a `product-descriptor` and without prose leaves it
//! unchanged.

use super::{ProductDescriptorStamps, Request, apply, release_version_for_licensing};
use crate::descriptorxml::{read, write};

fn stamp(source: &str, request: &Request) -> String {
    let mut element = read(source).unwrap_or_else(|error| panic!("read: {error:#}"));
    apply(&mut element, request);
    write(&element)
}

fn base() -> Request {
    Request::default()
}

fn retained() -> Request {
    Request {
        product_descriptor: Some(ProductDescriptorStamps {
            release_date: "20260101".into(),
            release_version: "2026300".into(),
            is_eap: true,
        }),
    }
}

#[test]
fn the_stamps_stage_matches_the_platform() {
    let cases = [
        (
            "a descriptor with nothing to stamp keeps its elements",
            base(),
            "<idea-plugin><id>a</id><version>1.0</version><depends>x</depends></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <version>1.0</version>\n  <depends>x</depends>\n</idea-plugin>",
        ),
        (
            "a stated idea-version keeps its range",
            base(),
            "<idea-plugin><id>a</id><idea-version since-build=\"1\"/></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <idea-version since-build=\"1\" />\n</idea-plugin>",
        ),
        (
            "a bundled plugin loses its product-descriptor",
            base(),
            "<idea-plugin><id>a</id><product-descriptor code=\"C\" release-date=\"20200101\" release-version=\"1\"/></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n</idea-plugin>",
        ),
        (
            "a retained product-descriptor keeps a stated release date and gains eap last",
            retained(),
            "<idea-plugin><id>a</id><product-descriptor code=\"C\" release-date=\"20200101\" release-version=\"1\"/></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <product-descriptor code=\"C\" release-date=\"20200101\" release-version=\"2026300\" eap=\"true\" />\n</idea-plugin>",
        ),
        (
            "a release date that starts with two underscores is a placeholder and is replaced",
            retained(),
            "<idea-plugin><id>a</id><product-descriptor code=\"C\" release-date=\"__DATE__\" release-version=\"1\"/></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <product-descriptor code=\"C\" release-date=\"20260101\" release-version=\"2026300\" eap=\"true\" />\n</idea-plugin>",
        ),
        (
            "a product-descriptor with no attribute but the code gains three in stamping order",
            retained(),
            "<idea-plugin><id>a</id><product-descriptor code=\"C\"/></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <product-descriptor code=\"C\" eap=\"true\" release-date=\"20260101\" release-version=\"2026300\" />\n</idea-plugin>",
        ),
        (
            "an eap the descriptor states keeps its position",
            retained(),
            "<idea-plugin><id>a</id><product-descriptor code=\"C\" eap=\"false\"/></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <product-descriptor code=\"C\" eap=\"true\" release-date=\"20260101\" release-version=\"2026300\" />\n</idea-plugin>",
        ),
        (
            "a description returns to a CDATA section, which removes the escapes of its prose",
            base(),
            "<idea-plugin><id>a</id><description>&lt;b&gt;bold&lt;/b&gt; &amp; \"quoted\"</description></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <description><![CDATA[<b>bold</b> & \"quoted\"]]></description>\n</idea-plugin>",
        ),
        (
            "change-notes returns to a CDATA section too",
            base(),
            "<idea-plugin><id>a</id><change-notes>one &lt;br/&gt; two</change-notes></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <change-notes><![CDATA[one <br/> two]]></change-notes>\n</idea-plugin>",
        ),
        (
            "an empty description gets no CDATA section",
            base(),
            "<idea-plugin><id>a</id><description></description></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <description />\n</idea-plugin>",
        ),
        (
            "markup inside a description is destroyed by the CDATA restoration",
            base(),
            "<idea-plugin><id>a</id><description>before<b>bold</b>after</description></idea-plugin>",
            "<idea-plugin>\n  <id>a</id>\n  <description><![CDATA[beforeafter]]></description>\n</idea-plugin>",
        ),
    ];
    for (name, request, source, want) in cases {
        assert_eq!(stamp(source, &request), want, "{name}");
    }
}

/// The baseline names the release: `271` is 2027.1. The rest of the build number does not change the version.
#[test]
fn the_release_version_comes_from_the_baseline() {
    for (build_number, want) in [
        ("271.SNAPSHOT", "2027100"),
        ("271.100.5", "2027100"),
        ("263.SNAPSHOT", "2026300"),
        ("263", "2026300"),
    ] {
        assert_eq!(release_version_for_licensing(build_number).unwrap(), want, "{build_number}");
    }
    for build_number in ["2027.1", "27.1", "27a.1", ""] {
        assert!(release_version_for_licensing(build_number).is_err(), "{build_number:?}");
    }
}
