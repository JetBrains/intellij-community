use testkit::{TempDir, require_case_error, write_file};

use super::*;

const REQUIRED: [&str; 7] = [
    "--kind=product",
    "--product-code=CL",
    "--build-number=271.6438",
    "--eap=true",
    "--artifacts=/artifacts",
    "--java=/jdk/bin/java",
    "--generator=/generator.zip",
];

fn parse_changed(removed: &str, added: &[&str]) -> anyhow::Result<Arguments> {
    let kept = REQUIRED
        .iter()
        .filter(|option| removed.is_empty() || !option.starts_with(&format!("{removed}=")));
    parse(kept.chain(added).map(OsString::from))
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
            generator: GeneratorSource::Archive("/generator.zip".into()),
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
        "--generator-url=https://server/generator.zip",
        "--credentials=/credentials",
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
    let arguments = parse_changed("--eap", &[&format!("--application-info={info}")]).unwrap();
    assert_eq!(arguments.quality, Quality::Nightly);
    let release = Quality::of("271.1.2", ApplicationInfo::load(Path::new(&info), &[], None, 0).unwrap().is_eap);
    assert_eq!(release, Quality::Public);
}

#[test]
fn refuses_an_incomplete_command_line() {
    let cases: [(&str, &[&str], &str); 8] = [
        ("--kind", &[], "--kind is required"),
        (
            "--kind",
            &["--kind=plugin"],
            "--kind must be product or jetbrains-client, but got \"plugin\"",
        ),
        ("--eap", &[], "expected either --application-info or --eap"),
        ("--eap", &["--eap=yes"], "--eap must be true or false, but got \"yes\""),
        ("--generator", &[], "expected either --generator or --generator-url"),
        ("--generator", &["--generator-url=https://server"], "--credentials is required"),
        (
            "",
            &["--generator-url=https://server"],
            "expected either --generator or --generator-url",
        ),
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
