use std::ffi::OsString;

use crate::{Arguments, parse, run};

fn arguments(args: &[&str]) -> anyhow::Result<Arguments> {
    parse(args.iter().map(OsString::from))
}

#[test]
fn a_sit_file_gets_the_name_of_a_zip_file() {
    for file in ["dir/riderRD-2027.1-aarch64.sit", "dir/riderRD-2027.1-aarch64.zip"] {
        let arguments = arguments(&["--credentials=apple", "--log=out/notarize.log", file]).unwrap();
        assert_eq!(arguments.credentials.to_str(), Some("apple"));
        assert_eq!(arguments.submission.log.to_str(), Some("out/notarize.log"));
        assert_eq!(arguments.submission.file.to_str(), Some(file));
        assert_eq!(arguments.submission.name, "riderRD-2027.1-aarch64.zip");
    }
}

#[test]
fn other_arguments_are_refused() {
    for (args, message) in [
        (vec!["--log=l", "a.sit"], "--credentials is required"),
        (vec!["--credentials=c", "a.sit"], "--log is required"),
        (vec!["--credentials=c", "--log=l"], "expected one file to notarize"),
        (
            vec!["--credentials=c", "--log=l", "a.sit", "b.sit"],
            "expected one file to notarize",
        ),
        (
            vec!["--credentials=c", "--log=l", "a.tar.gz"],
            "only a .sit or a .zip file can be notarized: a.tar.gz",
        ),
        (vec!["--credentials=c", "--log=l", "--wait=1", "a.sit"], "unknown option: --wait"),
    ] {
        testkit::require_error(arguments(&args), message);
    }
}

#[test]
fn absent_credentials_name_the_keys() {
    let dir = testkit::TempDir::new();
    let credentials = dir.path().join("apple");
    let args = [
        format!("--credentials={}", credentials.display()),
        "--log=l".to_owned(),
        "a.sit".to_owned(),
    ];
    let mut errors = Vec::new();
    assert_eq!(run(args.map(OsString::from), &mut errors), 1);
    let text = String::from_utf8(errors).unwrap();
    let expected = format!(
        "ERROR: cannot read the notarization credentials {}, which must state APPLE_ISSUER_ID, APPLE_KEY_ID and APPLE_PRIVATE_KEY: ",
        credentials.display()
    );
    assert!(text.starts_with(&expected), "{text}");
}
