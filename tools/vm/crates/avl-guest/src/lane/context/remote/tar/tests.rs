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

fn archive_of(entries: &[Entry]) -> (tempfile::TempDir, std::path::PathBuf) {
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
