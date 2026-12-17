use std::fs;
use std::os::unix::fs::PermissionsExt;
use std::path::Path;
use std::process::Command;

use pretty_assertions::assert_eq;
use zip::write::SimpleFileOptions;

use super::super::testing::{Entry, file, has_program, write_archive};
use super::*;

/// A directory of 60 letters, so two of them and a file name are longer than the name field of a header.
const LONG_DIRECTORY: &str = "a-directory-with-a-name-of-sixty-letters-for-the-prefix-test";

fn archive_of(entries: &[Entry]) -> (tempfile::TempDir, PathBuf) {
    let directory = tempfile::tempdir().unwrap();
    let archive = directory.path().join("project.zip");
    write_archive(&archive, entries);
    (directory, archive)
}

/// The text of the field `range` of the header `block`, up to its first NUL byte.
fn field(block: &[u8], range: std::ops::Range<usize>) -> String {
    let bytes = &block[range];
    let end = bytes.iter().position(|byte| *byte == 0).unwrap_or(bytes.len());
    String::from_utf8(bytes[..end].to_vec()).unwrap()
}

// One file is one header block and its bytes in whole blocks, and two empty blocks end the stream. The header states
// the name, the permission bits, the size and the kind in the `ustar` form, and its checksum is the sum of its bytes
// with the checksum field as spaces.
#[test]
fn a_file_is_a_header_block_and_its_bytes_and_two_empty_blocks_end_the_stream() {
    let (_directory, archive) = archive_of(&[Entry {
        name: "project/run.sh",
        text: "#!/bin/sh\n",
        mode: Some(0o750),
    }]);
    let stream = of_zip(&archive).unwrap();
    assert_eq!(stream.len(), 4 * BLOCK);
    let (header, rest) = stream.split_at(BLOCK);
    assert_eq!(field(header, 0..100), "project/run.sh");
    assert_eq!(field(header, 100..108), "0000750");
    assert_eq!(field(header, 124..136), "00000000012");
    assert_eq!(header[156], b'0');
    assert_eq!(&header[257..265], b"ustar\x0000");
    assert_eq!(field(header, 345..500), "", "a short name has no prefix");
    let mut summed = header.to_vec();
    summed[148..156].fill(b' ');
    let sum: u32 = summed.iter().map(|byte| u32::from(*byte)).sum();
    assert_eq!(field(header, 148..156), format!("{sum:06o}"));
    assert_eq!(&rest[..10], b"#!/bin/sh\n");
    assert!(rest[10..].iter().all(|byte| *byte == 0), "the padding and the end are empty");
}

// The `tar` of the machine unpacks the stream to the entries of the archive: the directories, the files with their
// bytes and their permission bits, an empty file, and a file whose name needs the prefix field.
#[test]
fn the_tar_of_the_machine_unpacks_the_stream_to_the_entries_of_the_archive() {
    if !has_program("tar") {
        eprintln!("skipped: this machine has no tar");
        return;
    }
    let long = format!("project/{LONG_DIRECTORY}/{LONG_DIRECTORY}/Main.kt");
    assert!(long.len() > NAME_LENGTH);
    let long: &'static str = long.leak();
    let (directory, archive) = archive_of(&[
        Entry {
            name: "project/",
            text: "",
            mode: None,
        },
        file("project/README.md", "plain\n"),
        Entry {
            name: "project/empty-directory/",
            text: "",
            mode: None,
        },
        file("project/empty.txt", ""),
        Entry {
            name: "project/gradlew",
            text: "#!/bin/sh\n",
            mode: Some(0o755),
        },
        // An archive names a file without an entry for its directories.
        file(long, "fun main() {}\n"),
    ]);
    let stream = directory.path().join("project.tar");
    fs::write(&stream, of_zip(&archive).unwrap()).unwrap();
    let unpacked = directory.path().join("unpacked");
    fs::create_dir(&unpacked).unwrap();
    let output = Command::new("tar")
        .args(["-x", "-m", "-f"])
        .arg(&stream)
        .arg("-C")
        .arg(&unpacked)
        .output()
        .unwrap();
    assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));

    let mode = |path: &Path| fs::metadata(path).unwrap().permissions().mode() & 0o777;
    let project = unpacked.join("project");
    assert_eq!(fs::read_to_string(project.join("README.md")).unwrap(), "plain\n");
    assert_eq!(fs::read_to_string(project.join("empty.txt")).unwrap(), "");
    assert!(project.join("empty-directory").is_dir());
    assert_eq!(fs::read_to_string(unpacked.join(long)).unwrap(), "fun main() {}\n");
    assert_eq!(mode(&project.join("gradlew")) & 0o100, 0o100);
    assert_eq!(mode(&project.join("README.md")) & 0o111, 0);
    let names: Vec<String> = walkdir::WalkDir::new(&unpacked)
        .min_depth(1)
        .sort_by_file_name()
        .into_iter()
        .map(|entry| entry.unwrap().path().strip_prefix(&unpacked).unwrap().display().to_string())
        .collect();
    assert_eq!(
        names,
        [
            "project".to_owned(),
            "project/README.md".to_owned(),
            format!("project/{LONG_DIRECTORY}"),
            format!("project/{LONG_DIRECTORY}/{LONG_DIRECTORY}"),
            long.to_owned(),
            "project/empty-directory".to_owned(),
            "project/empty.txt".to_owned(),
            "project/gradlew".to_owned(),
        ]
    );
}

// The `tar` of the machine unpacks a stream of files to their tree below the names of the sources. A symbolic link
// gives the file or the directory that it names. A relative link to a place below its tree stays a link, also in a
// directory behind a followed link. The account that unpacks owns the copy: each directory gets the mode 755, and a
// file the mode 755 or 644 by its owner execute bit, also when the source is read-only. A name and a link that are
// longer than their fields of the header keep their whole text.
#[test]
fn the_tar_of_the_machine_unpacks_a_stream_of_files_to_their_tree() {
    if !has_program("tar") {
        eprintln!("skipped: this machine has no tar");
        return;
    }
    let directory = tempfile::tempdir().unwrap();
    let package = directory.path().join("store/package");
    let write = |path: &Path, text: &str, mode: u32| {
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, text).unwrap();
        fs::set_permissions(path, fs::Permissions::from_mode(mode)).unwrap();
    };
    write(&package.join("bin/cli"), "#!/bin/sh\n", 0o555);
    write(&package.join("resources/data.txt"), "data\n", 0o444);
    fs::create_dir(package.join("empty")).unwrap();
    let outside = directory.path().join("output/shared");
    write(&outside.join("lib.js"), "export {}\n", 0o444);
    std::os::unix::fs::symlink(&outside, package.join("shared")).unwrap();
    std::os::unix::fs::symlink(package.join("resources/data.txt"), package.join("data-link.txt")).unwrap();
    // The links of a store of packages: relative, to a place below the tree.
    std::os::unix::fs::symlink("../resources/data.txt", package.join("bin/data")).unwrap();
    std::os::unix::fs::symlink("lib.js", outside.join("main.js")).unwrap();
    // A relative link that leaves the tree.
    std::os::unix::fs::symlink("../../output/shared/lib.js", package.join("leaving.js")).unwrap();
    let long_name = "n".repeat(NAME_LENGTH + 20);
    write(&package.join(&long_name), "long\n", 0o444);
    let long_link = format!("{}resources/data.txt", "./".repeat(NAME_LENGTH / 2));
    std::os::unix::fs::symlink(&long_link, package.join("long-link.txt")).unwrap();
    fs::set_permissions(package.join("resources"), fs::Permissions::from_mode(0o555)).unwrap();
    let interpreter = directory.path().join("node");
    write(&interpreter, "node\n", 0o555);
    // The source of the package is a link to it, as a path of a build is.
    let link = directory.path().join("package-link");
    std::os::unix::fs::symlink(&package, &link).unwrap();

    let stream = of_files(&[
        Source {
            name: "package",
            path: &link,
        },
        Source {
            name: "interpreter",
            path: &interpreter,
        },
    ])
    .unwrap();
    fs::set_permissions(package.join("resources"), fs::Permissions::from_mode(0o755)).unwrap();
    let file = directory.path().join("files.tar");
    fs::write(&file, stream).unwrap();
    let unpacked = directory.path().join("unpacked");
    fs::create_dir(&unpacked).unwrap();
    let output = Command::new("tar")
        .args(["-x", "-m", "-f"])
        .arg(&file)
        .arg("-C")
        .arg(&unpacked)
        .output()
        .unwrap();
    assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));

    let mode = |path: &str| fs::symlink_metadata(unpacked.join(path)).unwrap().permissions().mode() & 0o777;
    let text = |path: &str| fs::read_to_string(unpacked.join(path)).unwrap();
    assert_eq!(
        (text("package/bin/cli"), mode("package/bin/cli")),
        ("#!/bin/sh\n".to_owned(), 0o755)
    );
    assert_eq!(
        (text("package/resources/data.txt"), mode("package/resources/data.txt")),
        ("data\n".to_owned(), 0o644)
    );
    assert_eq!(
        mode("package/resources"),
        0o755,
        "a read-only directory is one that its owner can change"
    );
    assert!(unpacked.join("package/empty").is_dir());
    assert_eq!(text("package/shared/lib.js"), "export {}\n");
    assert!(
        fs::symlink_metadata(unpacked.join("package/shared")).unwrap().is_dir()
            && fs::symlink_metadata(unpacked.join("package/data-link.txt")).unwrap().is_file(),
        "a link is the directory or the file that it names"
    );
    assert_eq!(text("package/data-link.txt"), "data\n");
    let link = |path: &str| fs::read_link(unpacked.join(path)).unwrap().display().to_string();
    assert_eq!(
        (link("package/bin/data"), text("package/bin/data")),
        ("../resources/data.txt".to_owned(), "data\n".to_owned())
    );
    assert_eq!(
        (link("package/shared/main.js"), text("package/shared/main.js")),
        ("lib.js".to_owned(), "export {}\n".to_owned()),
        "a directory behind a followed link is a tree of its own"
    );
    assert!(fs::symlink_metadata(unpacked.join("package/leaving.js")).unwrap().is_file());
    assert_eq!(text("package/leaving.js"), "export {}\n");
    assert_eq!(text(&format!("package/{long_name}")), "long\n");
    assert_eq!(
        (link("package/long-link.txt"), text("package/long-link.txt")),
        (long_link, "data\n".to_owned())
    );
    assert_eq!((text("interpreter"), mode("interpreter")), ("node\n".to_owned(), 0o755));

    // A source that is absent is refused with what the reader said.
    let refusal = of_files(&[Source {
        name: "package",
        path: &directory.path().join("none"),
    }])
    .unwrap_err();
    assert!(refusal.starts_with("cannot read "), "{refusal}");

    // A link to a directory that holds it has no end, so it is refused.
    let endless = directory.path().join("endless");
    fs::create_dir(&endless).unwrap();
    std::os::unix::fs::symlink(&endless, endless.join("again")).unwrap();
    let refusal = of_files(&[Source {
        name: "package",
        path: &endless,
    }])
    .unwrap_err();
    assert!(refusal.ends_with("/again is a link to a directory that holds it"), "{refusal}");
}

// A link stays a link when its target is relative and names a place below the top of its tree, by the names alone.
#[test]
fn a_link_stays_a_link_when_its_relative_target_is_below_the_top_of_its_tree() {
    let top = Path::new("/store");
    let link = Path::new("/store/a/node_modules/b");
    let stays = |target: &str| stays_below(top, link, Path::new(target));
    assert!(stays("../../b/node_modules/b"));
    assert!(stays("./c"));
    assert!(stays("../.."), "the top itself is in the tree");
    assert!(!stays("../../../b"), "one step above the top");
    assert!(!stays("/store/b"), "an absolute target is followed");
    assert!(!stays_below(Path::new("/other"), link, Path::new("c")), "a link of another tree");
}

// A record of an extended header starts with its own length, which counts its digits.
#[test]
fn a_record_of_an_extended_header_starts_with_its_own_length() {
    assert_eq!(record("path", "a"), b"9 path=a\n");
    let value = "v".repeat(91);
    let long = record("path", &value);
    assert_eq!(long.len(), 101, "98 bytes and two digits are 100 bytes, which have three digits");
    assert_eq!(long, format!("101 path={value}\n").into_bytes());
}

// A name that fits the name field is the whole name. A longer one splits at a directory, so both parts fit their
// fields. A name with no such directory has no header.
#[test]
fn a_long_name_splits_at_a_directory_into_the_prefix_and_the_name() {
    let short = "a".repeat(NAME_LENGTH);
    assert_eq!(split(&short), Some(("", short.as_str())));

    let file = "b".repeat(NAME_LENGTH);
    let long = format!("directory/{file}");
    assert_eq!(split(&long), Some(("directory", file.as_str())));

    let deep = format!("{}/{}/{file}", "c".repeat(80), "d".repeat(70));
    let (prefix, name) = split(&deep).unwrap();
    assert_eq!((prefix.len(), name), (151, file.as_str()));

    // The file name alone is longer than the name field.
    assert_eq!(split(&format!("directory/{}", "e".repeat(NAME_LENGTH + 1))), None);
    // The directories are longer than the prefix field, and the rest is longer than the name field.
    assert_eq!(split(&format!("{}/{file}", "f".repeat(PREFIX_LENGTH + 1))), None);
    assert_eq!(split(&"g".repeat(NAME_LENGTH + 1)), None);
}

// An entry that the stream cannot hold is refused, so the project in the remote container never lacks an entry of its
// archive.
#[test]
fn an_entry_that_the_stream_cannot_hold_is_refused() {
    let long: &'static str = format!("project/{}.kt", "e".repeat(NAME_LENGTH + 1)).leak();
    let (_directory, archive) = archive_of(&[file(long, "")]);
    assert_eq!(
        of_zip(&archive).unwrap_err(),
        format!("the name of the entry {long} is too long for a tar header")
    );

    let directory = tempfile::tempdir().unwrap();
    let archive = directory.path().join("link.zip");
    let mut writer = zip::ZipWriter::new(File::create(&archive).unwrap());
    writer
        .add_symlink("project/link", "README.md", SimpleFileOptions::default())
        .unwrap();
    writer.finish().unwrap();
    assert_eq!(
        of_zip(&archive).unwrap_err(),
        "the entry project/link is a symbolic link, which the stream does not hold"
    );

    // A file that is absent and a file that is no archive are refused with what the reader said.
    of_zip(&directory.path().join("none.zip")).unwrap_err();
    fs::write(directory.path().join("text.zip"), "no archive").unwrap();
    of_zip(&directory.path().join("text.zip")).unwrap_err();
}
