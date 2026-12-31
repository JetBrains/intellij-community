use testkit::{TempDir, require_case_error, write_file};

use super::*;

const REQUIRED: [&str; 6] = [
    "--kind=product",
    "--product-code=CL",
    "--build-number=271.6438",
    "--artifacts=/artifacts",
    "--java=/jdk/bin/java",
    "--generator=/generator.zip",
];

/// Parses `REQUIRED` and the application info of an EAP without the option `removed` and with the options `added`.
fn parse_changed(removed: &str, added: &[&str]) -> anyhow::Result<Arguments> {
    let directory = TempDir::new();
    let info = directory.join("info.xml");
    write_file(&info, application_info("true"));
    let info_option = format!("--application-info={info}");
    let kept = REQUIRED
        .iter()
        .copied()
        .chain([info_option.as_str()])
        .filter(|option| removed.is_empty() || !option.starts_with(&format!("{removed}=")));
    parse(kept.chain(added.iter().copied()).map(OsString::from))
}

#[test]
fn reads_a_product_build() {
    let added = ["--artifacts-url=https://server/1:id", "--branch=master", "--commit=abc"];
    let arguments = parse_changed("", &added).unwrap();
    assert_eq!(
        arguments,
        Arguments {
            kind: Kind::Product(ProductBuild {
                artifacts_url: Some("https://server/1:id".to_owned()),
                branch: Some("master".to_owned()),
                commit: Some("abc".to_owned()),
            }),
            product_code: "CL".to_owned(),
            build_number: "271.6438".to_owned(),
            quality: Quality::Nightly,
            artifacts: absolute("/artifacts").unwrap(),
            java: absolute("/jdk/bin/java").unwrap(),
            generator: "/generator.zip".into(),
        }
    );
}

#[test]
fn takes_the_facts_of_the_target_from_the_flag_file() {
    let directory = TempDir::new();
    let info = directory.join("info.xml");
    write_file(&info, application_info("true"));
    let flags = directory.join("feed.arguments");
    write_file(&flags, format!("--application-info={info}\n--product-code=RD\n"));
    let args = [
        "--kind=jetbrains-client",
        "--build-number=271.1.2",
        "--artifacts=/artifacts",
        "--java=/jdk/bin/java",
        "--generator=/generator.zip",
        &format!("--flagfile={flags}"),
    ];
    let arguments = parse(args.map(OsString::from)).unwrap();
    assert_eq!(arguments.product_code, "RD");
    assert_eq!(arguments.quality, Quality::Eap);
    assert_eq!(arguments.kind, Kind::JetBrainsClient);
}

#[test]
fn derives_the_quality_of_a_build() {
    for (build_number, is_eap, quality) in [
        ("271.6438", true, "nightly"),
        ("271.6438", false, "nightly"),
        ("271.SNAPSHOT", true, "nightly"),
        ("271.6438.12", true, "eap"),
        ("271.6438.12", false, "public"),
    ] {
        assert_eq!(Quality::of(build_number, is_eap).name(), quality, "{build_number} {is_eap}");
    }
}

#[test]
fn reads_a_release_from_the_application_info() {
    let directory = TempDir::new();
    let info = directory.join("info.xml");
    write_file(&info, application_info("false"));
    let args = REQUIRED.map(|option| match option {
        "--build-number=271.6438" => "--build-number=271.1.2".to_owned(),
        option => option.to_owned(),
    });
    let arguments = parse(args.into_iter().chain([format!("--application-info={info}")]).map(OsString::from)).unwrap();
    assert_eq!(arguments.quality, Quality::Public);
}

#[test]
fn refuses_an_incomplete_command_line() {
    let cases: [(&str, &[&str], &str); 5] = [
        ("--kind", &[], "--kind is required"),
        (
            "--kind",
            &["--kind=plugin"],
            "--kind must be product or jetbrains-client, but got \"plugin\"",
        ),
        ("--application-info", &[], "--application-info is required"),
        ("--generator", &[], "--generator is required"),
        // JetBrains Client has no link, so the facts of the link are a mistake
        (
            "--kind",
            &["--kind=jetbrains-client", "--branch=master"],
            "unknown option: --branch",
        ),
    ];
    for (removed, added, message) in cases {
        require_case_error(&format!("-{removed} +{added:?}"), parse_changed(removed, added), message);
    }
}

fn application_info(eap: &str) -> String {
    format!(
        r#"<component xmlns="http://jetbrains.org/intellij/schema/application-info">
  <version major="2027" minor="1" eap="{eap}"/>
  <company name="JetBrains s.r.o."/>
  <build number="CL-__BUILD__" date="__BUILD_DATE__"/>
  <names product="CLion" fullname="CLion"/>
</component>"#
    )
}
