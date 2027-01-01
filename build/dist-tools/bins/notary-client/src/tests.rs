use std::ffi::OsString;

use crate::{Arguments, Command, parse, run};

fn arguments(args: &[&str]) -> anyhow::Result<Arguments> {
    parse(args.iter().map(OsString::from))
}

#[test]
fn a_sit_file_gets_the_name_of_a_zip_file() {
    for file in ["dir/riderRD-2027.1-aarch64.sit", "dir/riderRD-2027.1-aarch64.zip"] {
        let arguments = arguments(&["--credentials=apple", "--log=out/notarize.log", file]).unwrap();
        assert_eq!(arguments.credentials.to_str(), Some("apple"));
        let Command::SubmitAndWait { archive, log } = arguments.command else {
            panic!("{:?}", arguments.command);
        };
        assert_eq!(log.to_str(), Some("out/notarize.log"));
        assert_eq!(archive.file.to_str(), Some(file));
        assert_eq!(archive.name, "riderRD-2027.1-aarch64.zip");
    }
}

#[test]
fn a_command_selects_a_part_of_the_notarization() {
    let arguments = arguments(&["submit", "--credentials=apple", "--out=ide.json", "dir/ide.sit"]).unwrap();
    let Command::Submit { archive, out } = arguments.command else {
        panic!("{:?}", arguments.command);
    };
    assert_eq!(out.to_str(), Some("ide.json"));
    assert_eq!(archive.name, "ide.zip");

    let arguments = parse(["wait", "--credentials=apple", "--log-directory=logs", "a.json", "b.json"].map(OsString::from)).unwrap();
    let Command::Wait {
        submissions,
        log_directory,
    } = arguments.command
    else {
        panic!("{:?}", arguments.command);
    };
    assert_eq!(log_directory.to_str(), Some("logs"));
    assert_eq!(submissions, ["a.json", "b.json"].map(std::path::PathBuf::from));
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
        (vec!["submit", "--credentials=c", "a.sit"], "--out is required"),
        (vec!["submit", "--credentials=c", "--out=o"], "expected one file to notarize"),
        (vec!["wait", "--credentials=c", "a.json"], "--log-directory is required"),
        (
            vec!["wait", "--credentials=c", "--log-directory=l"],
            "expected the files of `notary-client submit`",
        ),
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
