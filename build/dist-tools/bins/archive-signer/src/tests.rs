use std::ffi::OsString;
use std::fs::File;
use std::io::Write as _;
use std::path::{Path, PathBuf};

use base64::Engine as _;
use base64::prelude::BASE64_STANDARD;
use flate2::read::GzDecoder;
use std::io::Read as _;
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use crate::entries::check_signed;
use crate::{Arguments, check_signature, parse};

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
        (vec![], "expected one file to sign"),
        (vec!["a.zip", "b.zip"], "expected one file to sign"),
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

enum Entry {
    File(&'static str, u32, &'static str),
    Link(&'static str, &'static str),
}

fn archive(dir: &Path, name: &str, entries: &[Entry]) -> PathBuf {
    let path = dir.join(name);
    let mut zip = ZipWriter::new(File::create(&path).unwrap());
    zip.add_directory("A.app/Contents/", SimpleFileOptions::default()).unwrap();
    for entry in entries {
        match entry {
            Entry::File(name, mode, text) => {
                zip.start_file(*name, SimpleFileOptions::default().unix_permissions(*mode)).unwrap();
                zip.write_all(text.as_bytes()).unwrap();
            }
            Entry::Link(name, target) => zip.add_symlink(*name, *target, SimpleFileOptions::default()).unwrap(),
        }
    }
    zip.finish().unwrap();
    path
}

const PRODUCT_INFO: &str = "A.app/Contents/Resources/product-info.json";

#[test]
fn a_signed_archive_has_other_binaries_and_more_files() {
    let dir = testkit::TempDir::new();
    let unsigned = archive(
        dir.path(),
        "a.zip",
        &[
            Entry::File("A.app/Contents/MacOS/a", 0o755, "binary"),
            Entry::File(PRODUCT_INFO, 0o644, "{}"),
            Entry::Link("A.app/Contents/b", "MacOS/a"),
        ],
    );
    let signed = archive(
        dir.path(),
        "a.sit",
        &[
            Entry::Link("A.app/Contents/b", "MacOS/a"),
            Entry::File("A.app/Contents/MacOS/a", 0o775, "signed binary"),
            Entry::File(PRODUCT_INFO, 0o664, "{}"),
            Entry::File("A.app/Contents/_CodeSignature/CodeResources", 0o644, "signature"),
        ],
    );
    check_signed(&unsigned, &signed).unwrap();
}

#[test]
fn a_damaged_file_of_a_signed_archive_is_named() {
    let dir = testkit::TempDir::new();
    let unsigned = archive(
        dir.path(),
        "a.zip",
        &[
            Entry::File("A.app/absent", 0o644, "1"),
            Entry::File("A.app/executable", 0o755, "1"),
            Entry::File("A.app/file", 0o644, "1"),
            Entry::Link("A.app/link", "file"),
            Entry::Link("A.app/copied", "file"),
            Entry::File(PRODUCT_INFO, 0o644, "{}"),
        ],
    );
    let signed = archive(
        dir.path(),
        "a.sit",
        &[
            Entry::File("A.app/executable", 0o644, "1"),
            Entry::Link("A.app/file", "link"),
            Entry::Link("A.app/link", "other"),
            Entry::File("A.app/copied", 0o644, "1"),
            Entry::File(PRODUCT_INFO, 0o644, "{ }"),
        ],
    );
    testkit::require_error(
        check_signed(&unsigned, &signed),
        &format!(
            "the signing service damaged 6 files of the archive:\nA.app/absent is missing\n\
             A.app/executable has another executable permission\nA.app/file is a link\nA.app/link has another link target\n\
             A.app/copied is not a link\n{PRODUCT_INFO} has another content"
        ),
    );
}

#[test]
fn a_gpg_signature_starts_with_its_packet() {
    let dir = testkit::TempDir::new();
    let file = dir.path().join("a.sha256.asc");
    for (content, is_signature) in [
        (b"\x89\x01\x9c\x04".as_slice(), true),
        (b"\xc2\xc0\x04", true),
        (b"84d2b307 *a.tar.gz", false),
        (b"", false),
    ] {
        testkit::write_file(&file, content);
        assert_eq!(check_signature(&file).is_ok(), is_signature, "{content:?}");
    }
}
