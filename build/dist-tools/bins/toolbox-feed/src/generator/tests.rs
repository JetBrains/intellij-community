use testkit::{TempDir, require_error, write_file};

use super::*;
use crate::options::{ProductBuild, Quality};

fn arguments(kind: Kind) -> Arguments {
    Arguments {
        kind,
        product_code: "CL".to_owned(),
        build_number: "271.6438".to_owned(),
        quality: Quality::Nightly,
        artifacts: "/artifacts".into(),
        java: "/java".into(),
        generator: GeneratorSource::Archive("/generator.zip".into()),
    }
}

#[test]
fn passes_the_facts_of_a_product() {
    let kind = Kind::Product(ProductBuild {
        artifacts_url: Some("https://server/1:id".to_owned()),
        branch: Some("master".to_owned()),
        commit: Some("abc".to_owned()),
    });
    assert_eq!(
        jvm_arguments(&arguments(kind))[4..],
        [
            "-DartifactQuality=nightly",
            "-Dbuild=271.6438",
            "-DproductJsonCode=CL",
            "-DlocalArtifactsPath=/artifacts",
            "-Dtype=public",
            "-Dstack=",
            "-DteamCityArtifactsUrl=https://server/1:id",
            "-DbranchName=master",
            "-DcommitHash=abc",
        ]
    );
}

#[test]
fn passes_no_fact_that_a_local_build_does_not_have() {
    let properties = jvm_arguments(&arguments(Kind::Product(ProductBuild::default())));
    assert_eq!(properties.last().unwrap(), "-Dstack=");
}

#[test]
fn passes_the_facts_of_jetbrains_client() {
    assert_eq!(
        jvm_arguments(&arguments(Kind::JetBrainsClient))[4..],
        [
            "-DartifactQuality=nightly",
            "-Dbuild=271.6438",
            "-DproductJsonCode=CL",
            "-DlocalArtifactsPath=/artifacts",
            "-DsingleBuildMode=true",
        ]
    );
}

#[test]
fn finds_the_only_feed() {
    let directory = TempDir::new();
    require_error(find_feed(&directory.path().join("feeds")), "the feed generator wrote no feed");

    write_file(directory.join("feeds/post_install/CLion.post-install.feed.xz.signed"), "");
    require_error(find_feed(&directory.path().join("feeds")), "expected one *.feed.xz.signed file");

    write_file(directory.join("feeds/CLion_271.6438.feed.xz.signed"), "");
    assert_eq!(find_feed(&directory.path().join("feeds")).unwrap(), "CLion_271.6438.feed.xz.signed");

    write_file(directory.join("feeds/CLion_271.6439.feed.xz.signed"), "");
    require_error(find_feed(&directory.path().join("feeds")), "expected one *.feed.xz.signed file");
}
