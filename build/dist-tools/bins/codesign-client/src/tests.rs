use std::ffi::OsString;

use crate::{Arguments, parse};

fn arguments(args: &[&str]) -> anyhow::Result<Arguments> {
    parse(args.iter().map(OsString::from))
}

#[test]
fn the_arguments_of_the_codesign_crate_are_read() {
    let arguments = arguments(&[
        "-log-format=text",
        "-signed-files-dir=/work/signed",
        "-server-url=https://signing.example/",
        "-denoted-content-type=application/x-mac-app-bin",
        "-extensions=mac_codesign_force=true,mac_codesign_entitlements=H4sI==",
        "/work/libjnidispatch.jnilib",
    ])
    .unwrap();
    assert_eq!(arguments.server_url, "https://signing.example");
    assert_eq!(arguments.signed_files_dir.to_str(), Some("/work/signed"));
    assert_eq!(arguments.upload.name, "libjnidispatch.jnilib");
    assert_eq!(arguments.upload.content_type, "application/x-mac-app-bin");
    let extensions = [("mac_codesign_force", "true"), ("mac_codesign_entitlements", "H4sI==")];
    assert_eq!(
        arguments.upload.extensions,
        extensions.map(|(name, value)| (name.to_owned(), value.to_owned()))
    );
}

#[test]
fn the_url_and_the_extensions_are_optional() {
    let arguments = arguments(&["-signed-files-dir=out", "-denoted-content-type=application/x-exe", "a.exe"]).unwrap();
    assert_eq!(arguments.server_url, "https://codesign.labs.jb.gg");
    assert_eq!(arguments.upload.extensions, Vec::new());
}

#[test]
fn other_arguments_are_refused() {
    let required = ["-signed-files-dir=out", "-denoted-content-type=application/x-exe"];
    for (extra, message) in [
        (vec!["-recursive=dir", "a.exe"], "unknown option: --recursive"),
        (
            vec!["-log-format=json", "a.exe"],
            "--log-format=json is not supported, only `text` is",
        ),
        (vec!["-extensions=a=1,b", "a.exe"], "expected name=value in --extensions, got \"b\""),
        (vec!["-extensions=a=", "a.exe"], "expected name=value in --extensions, got \"a=\""),
        (
            vec!["-server-url=ftp://host", "a.exe"],
            "--server-url=ftp://host is not an HTTP URL",
        ),
        (vec!["a.exe", "b.exe"], "expected one file to sign"),
        (vec![], "expected one file to sign"),
    ] {
        let args: Vec<&str> = required.iter().copied().chain(extra).collect();
        testkit::require_error(arguments(&args), message);
    }
    testkit::require_error(arguments(&["-signed-files-dir=out", "a.exe"]), "--denoted-content-type is required");
    testkit::require_error(
        arguments(&["-denoted-content-type=application/x-exe", "a.exe"]),
        "--signed-files-dir is required",
    );
}
