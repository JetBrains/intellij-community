use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};

use pretty_assertions::assert_eq;
use zip::CompressionMethod;
use zip::write::SimpleFileOptions;

use super::*;

/// The files of a resource root: two suite documents, one lane document, the flow vocabulary file, and the names that
/// are not documents.
const ROOT: [(&str, &str); 7] = [
    ("flow-profiles/rename-session.json", r#"{"suite": "rename-session"}"#),
    ("flow-profiles/new-session.json", r#"{"suite": "new-session"}"#),
    ("flow-profiles/nested/deeper.json", "{}"),
    ("flow-profiles/README.txt", "not a document"),
    ("lanes/ui.json", r#"{"lane": "UI"}"#),
    ("authored-suites.json", "[]"),
    ("flow-vocabulary.json", "{\"actions\":{\n}}\n"),
];

/// The lowercase hex SHA-256 of the flow vocabulary file of [`ROOT`].
const ROOT_VOCABULARY_DIGEST: &str = "9a94d68734a668df684ca70106e71aed9da1748f2bacabd12481cd152595f675";

fn write_tree(root: &Path, files: &[(&str, &str)]) {
    for (name, content) in files {
        let path = root.join(name);
        fs::create_dir_all(path.parent().unwrap()).unwrap();
        fs::write(path, content).unwrap();
    }
}

/// A jar of `files` as Bazel writes one: deflated entries, with the directory entries before their files.
fn write_zip(path: &Path, files: &[(&str, &str)]) {
    let mut writer = zip::ZipWriter::new(fs::File::create(path).unwrap());
    let options = SimpleFileOptions::default().compression_method(CompressionMethod::Deflated);
    for directory in ["flow-profiles/", "lanes/"] {
        writer.add_directory(directory, options).unwrap();
    }
    for (name, content) in files {
        writer.start_file(*name, options).unwrap();
        writer.write_all(content.as_bytes()).unwrap();
    }
    writer.finish().unwrap();
}

fn expected(names: &[&str]) -> BTreeMap<String, Vec<u8>> {
    names
        .iter()
        .map(|name| {
            let (_, content) = ROOT.iter().find(|(path, _)| path.ends_with(&format!("/{name}"))).unwrap();
            ((*name).to_owned(), content.as_bytes().to_vec())
        })
        .collect()
}

/// Writes `files` as the directory `resources` and as the zip `jar` in `temp`, and answers both paths.
fn directory_and_zip(temp: &Path, files: &[(&str, &str)], jar: &str) -> (PathBuf, PathBuf) {
    let directory = temp.join("resources");
    write_tree(&directory, files);
    let jar = temp.join(jar);
    write_zip(&jar, files);
    (directory, jar)
}

#[test]
fn a_directory_and_a_zip_of_one_root_give_the_same_documents() {
    let temp = tempfile::tempdir().unwrap();
    let (directory, jar) = directory_and_zip(temp.path(), &ROOT, "flow-profiles.jar");

    let suites = expected(&["new-session.json", "rename-session.json"]);
    assert_eq!(read_suite_documents(&directory).unwrap(), suites);
    assert_eq!(read_suite_documents(&jar).unwrap(), suites);
    let lanes = expected(&["ui.json"]);
    assert_eq!(read_lane_documents(&directory).unwrap(), lanes);
    assert_eq!(read_lane_documents(&jar).unwrap(), lanes);
}

// The remote project skip list is a file at the resource root, which a person writes. The lane daemon reads it from the
// jar and a host test from the directory, and both get one list. A root of another product has no such file, and then
// the list is empty. A file that cannot be read as the list is refused by its name and the name of its source.
#[test]
fn a_directory_and_a_zip_of_one_root_give_the_same_remote_project_skip_list_and_a_root_without_the_file_an_empty_one() {
    use crate::program::{RemoteProjectSkips, read_remote_project_skips};

    let temp = tempfile::tempdir().unwrap();
    let (directory, jar) = directory_and_zip(temp.path(), &ROOT, "flow-profiles.jar");
    assert_eq!(read_remote_project_skips(&directory).unwrap(), RemoteProjectSkips::default());
    assert_eq!(read_remote_project_skips(&jar).unwrap(), RemoteProjectSkips::default());

    let listed = temp.path().join("listed");
    fs::create_dir_all(&listed).unwrap();
    let files = [
        ("lanes/ui.json", "{}"),
        (
            "remote-project-skips.tsv",
            "# comment\nAirSessionHostUiTest#entered-worktree\tIJAI-9011\n",
        ),
    ];
    let (directory, jar) = directory_and_zip(&listed, &files, "flow-profiles.jar");
    let from_directory = read_remote_project_skips(&directory).unwrap();
    assert_eq!(
        from_directory.reason("AirSessionHostUiTest", "a scenario", Some("entered-worktree")),
        Some("IJAI-9011")
    );
    assert_eq!(read_remote_project_skips(&jar).unwrap(), from_directory);

    let broken = temp.path().join("broken");
    fs::create_dir_all(&broken).unwrap();
    let (directory, _) = directory_and_zip(
        &broken,
        &[("remote-project-skips.tsv", "AirSessionHostUiTest\tIJAI-9011\n")],
        "broken.jar",
    );
    assert_eq!(
        read_remote_project_skips(&directory).unwrap_err(),
        format!(
            "remote-project-skips.tsv of {}: line 1 names no <test class>#<scenario>: \"AirSessionHostUiTest\"",
            directory.display()
        )
    );
}

#[cfg(unix)]
#[test]
fn a_document_that_is_a_link_is_read_through_it() {
    let temp = tempfile::tempdir().unwrap();
    let target = temp.path().join("ui.json");
    fs::write(&target, "{}").unwrap();
    let lanes = temp.path().join("resources/lanes");
    fs::create_dir_all(&lanes).unwrap();
    std::os::unix::fs::symlink(&target, lanes.join("ui.json")).unwrap();
    assert_eq!(
        read_lane_documents(&temp.path().join("resources")).unwrap(),
        BTreeMap::from([("ui.json".to_owned(), b"{}".to_vec())])
    );
}

#[test]
fn a_source_that_holds_no_document_is_refused_by_name() {
    let temp = tempfile::tempdir().unwrap();
    let (directory, jar) = directory_and_zip(temp.path(), &[("lanes/ui.json", "{}")], "lanes-only.jar");
    let empty = temp.path().join("empty");
    fs::create_dir_all(empty.join("flow-profiles")).unwrap();

    assert_eq!(
        read_suite_documents(&jar).unwrap_err(),
        format!("{} holds no flow-profiles/*.json document", jar.display())
    );
    assert_eq!(
        read_suite_documents(&empty).unwrap_err(),
        format!("{} holds no flow-profiles/*.json document", empty.display())
    );
    let missing = read_suite_documents(&directory).unwrap_err();
    assert!(
        missing.starts_with(&format!("cannot list {}: ", directory.join("flow-profiles").display())),
        "{missing}"
    );
}

#[test]
fn a_source_that_is_neither_a_directory_nor_a_zip_is_refused() {
    let temp = tempfile::tempdir().unwrap();
    let text = temp.path().join("documents.txt");
    fs::write(&text, "plain text").unwrap();
    let refused = read_suite_documents(&text).unwrap_err();
    assert!(
        refused.starts_with(&format!("{} is neither a directory nor a zip: ", text.display())),
        "{refused}"
    );
    let absent = temp.path().join("absent.jar");
    let refused = read_suite_documents(&absent).unwrap_err();
    assert!(refused.starts_with(&format!("cannot read {}: ", absent.display())), "{refused}");
}

#[test]
fn a_document_name_that_is_a_directory_is_refused() {
    let temp = tempfile::tempdir().unwrap();
    let directory = temp.path().join("resources");
    fs::create_dir_all(directory.join("lanes/ui.json")).unwrap();
    assert_eq!(
        read_lane_documents(&directory).unwrap_err(),
        format!("{} is not a file", directory.join("lanes/ui.json").display())
    );
}

#[test]
fn a_directory_and_a_zip_of_one_root_give_the_digest_of_the_flow_vocabulary_file() {
    let temp = tempfile::tempdir().unwrap();
    let (directory, jar) = directory_and_zip(temp.path(), &ROOT, "flow-profiles.jar");

    assert_eq!(read_vocabulary_digest(&directory).unwrap(), ROOT_VOCABULARY_DIGEST);
    assert_eq!(read_vocabulary_digest(&jar).unwrap(), ROOT_VOCABULARY_DIGEST);
}

#[test]
fn a_source_without_the_flow_vocabulary_file_is_refused_by_name() {
    let temp = tempfile::tempdir().unwrap();
    let (directory, jar) = directory_and_zip(
        temp.path(),
        &[("lanes/ui.json", "{}"), ("lanes/flow-vocabulary.json", "{}")],
        "lanes-only.jar",
    );

    assert_eq!(
        read_vocabulary_digest(&directory).unwrap_err(),
        format!("{} holds no flow-vocabulary.json", directory.display())
    );
    assert_eq!(
        read_vocabulary_digest(&jar).unwrap_err(),
        format!("{} holds no flow-vocabulary.json", jar.display())
    );
}

#[test]
fn a_flow_vocabulary_file_that_is_a_directory_is_refused() {
    let temp = tempfile::tempdir().unwrap();
    let directory = temp.path().join("resources");
    fs::create_dir_all(directory.join(FLOW_VOCABULARY_FILE)).unwrap();
    assert_eq!(
        read_vocabulary_digest(&directory).unwrap_err(),
        format!("{} is not a file", directory.join(FLOW_VOCABULARY_FILE).display())
    );
}
