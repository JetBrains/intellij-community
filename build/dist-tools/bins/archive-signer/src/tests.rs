use std::ffi::OsString;

use base64::Engine as _;
use base64::prelude::BASE64_STANDARD;
use flate2::read::GzDecoder;
use std::io::Read as _;

use crate::{Arguments, parse};

fn arguments(args: &[String]) -> anyhow::Result<Arguments> {
    parse(args.iter().map(OsString::from))
}

fn required() -> Vec<String> {
    [
        "--client=c",
        "--credentials=k",
        "--content-type=application/x-mac-app-zip",
        "--out=out/a.sit",
    ]
    .map(str::to_owned)
    .to_vec()
}

#[test]
fn a_file_extension_states_the_content_of_the_file() {
    let dir = testkit::TempDir::new();
    let entitlements = dir.path().join("entitlements.xml");
    testkit::write_file(&entitlements, "<plist/>");
    let mut args = required();
    args.extend([
        "--extension=mac_codesign_options=runtime".to_owned(),
        "--extension=mac_codesign_force=true".to_owned(),
        format!("--file-extension=mac_codesign_entitlements={}", entitlements.display()),
        "a.zip".to_owned(),
    ]);
    let arguments = arguments(&args).unwrap();
    assert_eq!(arguments.options.content_type, "application/x-mac-app-zip");
    let [options, force, (name, value)] = &arguments.options.extensions[..] else {
        panic!("{:?}", arguments.options)
    };
    assert_eq!((options.0.as_str(), options.1.as_str()), ("mac_codesign_options", "runtime"));
    assert_eq!((force.0.as_str(), force.1.as_str()), ("mac_codesign_force", "true"));
    assert_eq!(name, "mac_codesign_entitlements");
    let mut content = String::new();
    let bytes = BASE64_STANDARD.decode(value).unwrap();
    GzDecoder::new(bytes.as_slice()).read_to_string(&mut content).unwrap();
    assert_eq!(content, "<plist/>");
}

#[test]
fn other_arguments_are_refused() {
    for (extra, message) in [
        (vec![], "expected one archive to sign"),
        (vec!["a.zip", "b.zip"], "expected one archive to sign"),
        (vec!["--extension=a", "a.zip"], "extension \"a\" must have the form name=value"),
        (vec!["--file-extension=e=absent.xml", "a.zip"], "cannot read absent.xml"),
        (vec!["--in-place", "a.zip"], "unknown option: --in-place"),
    ] {
        let mut args = required();
        args.extend(extra.into_iter().map(str::to_owned));
        testkit::require_error(arguments(&args), message);
    }
    testkit::require_error(arguments(&required()[1..]), "--client is required");
}
