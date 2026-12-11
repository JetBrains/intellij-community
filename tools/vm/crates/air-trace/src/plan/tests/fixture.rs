//! The suite's fixtures: the committed suite documents, a checkout that holds them, and the contract's golden
//! example bundle.
//!
//! Every expectation is read out of the committed documents, not written down: a test that pinned "rename-session
//! has one scenario" would be a second copy of the catalog, and it would go stale the first time the generator
//! moved.

use std::collections::BTreeMap;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::process::{Command, Output};

use avl_affected::catalog::{SuiteDocument, parse_suite_document};
use tempfile::TempDir;

/// Where the Air lane table says the suite documents are.
fn flow_profile_dir() -> &'static str {
    avl_affected::bridge::install_fixture();
    avl_affected::air_area()
        .catalog()
        .expect("the Air lane table names a catalog")
        .flow_profile_dir
}

/// Every committed suite document, by file name, or `None` where this run cannot reach them.
pub(super) fn committed_documents() -> Option<BTreeMap<String, Vec<u8>>> {
    let source = committed_root()?;
    Some(avl_wire::program::read_suite_documents(&source).unwrap_or_else(|error| panic!("{error}")))
}

/// The resource root of the committed documents, or `None` where this run cannot reach them.
///
/// Under Bazel they arrive as the `flow-profiles` module's test resource jar, named by `AIR_FLOW_PROFILES_JAR`. Only
/// `//plugins/air/tests/integration/vm-contract:air-trace-plan-test` of the ultimate root has the jar, so the test of
/// this crate in the community module skips. Under cargo they are read where the generator writes them in the ultimate
/// checkout, and a community checkout skips. Both sources go through the reader of the lane daemon.
fn committed_root() -> Option<PathBuf> {
    let source = if let Some(rlocation) = std::env::var_os("AIR_FLOW_PROFILES_JAR").filter(|value| !value.is_empty()) {
        avl_testkit::rlocation(&rlocation.to_string_lossy())
    } else {
        let Some(root) = avl_testkit::ultimate_root() else {
            println!("skipped: AIR_FLOW_PROFILES_JAR is unset and no ultimate checkout is around the community module");
            return None;
        };
        let directory = root.join(flow_profile_dir());
        if !directory.is_dir() {
            println!(
                "skipped: AIR_FLOW_PROFILES_JAR is unset and {} is not readable",
                directory.display()
            );
            return None;
        }
        assert!(
            directory.ends_with(avl_wire::program::SUITE_DOCUMENT_DIRECTORY),
            "the Air lane table names {} as the directory of the suite documents",
            directory.display()
        );
        directory.parent().expect("the suite documents have a resource root").to_owned()
    };
    Some(source)
}

/// Returns from the test, saying why, when the committed documents are out of reach.
macro_rules! documents_or_skip {
    () => {
        match $crate::plan::tests::fixture::committed_documents() {
            Some(documents) => documents,
            None => return,
        }
    };
}
pub(crate) use documents_or_skip;

/// Every committed document, decoded by `bt`'s reader, in file-name order. The decoding is pinned by `bt`'s own
/// tests; what this suite holds the planner to is its answers over the documents.
pub(super) fn suite_documents(documents: &BTreeMap<String, Vec<u8>>) -> Vec<SuiteDocument> {
    documents
        .iter()
        .map(|(name, content)| parse_suite_document(content).unwrap_or_else(|error| panic!("{name}: {error}")))
        .collect()
}

/// The controller's spelling of a document's lane, as `vm.cmd --lane` takes it.
pub(super) fn lane_word(document: &SuiteDocument) -> &'static str {
    avl_affected::bridge::install_fixture();
    document
        .lane_name(avl_affected::air_area().lanes())
        .unwrap_or_else(|| panic!("{} declares no UI lane", document.suite))
}

/// A checkout holding the committed suite documents and lane documents where the generator writes them, and nothing
/// else until a test adds it. The path is resolved: on macOS the temporary directory is reached through `/var`, a link to
/// `/private/var`, and the join answers paths relative to the resolved root.
pub(super) struct Repo {
    _dir: TempDir,
    pub root: PathBuf,
}

pub(super) fn fixture_repo(documents: &BTreeMap<String, Vec<u8>>) -> Repo {
    let dir = TempDir::new().expect("a temporary checkout");
    let root = fscopy::resolve_links(dir.path()).expect("resolve the temporary checkout");
    let repo = Repo { _dir: dir, root };
    for (name, content) in documents {
        write_bytes(&repo.root, &format!("{}/{name}", flow_profile_dir()), content);
    }
    let root = committed_root().expect("the committed documents are in reach");
    for (name, content) in avl_wire::program::read_lane_documents(&root).unwrap_or_else(|error| panic!("{error}")) {
        write_bytes(&repo.root, &lane_document_path(&name), &content);
    }
    repo
}

/// The path of the lane document `name`, such as `ui-live.json`, where the generator writes it: beside the directory of
/// the suite documents.
pub(super) fn lane_document_path(name: &str) -> String {
    let resources = flow_profile_dir()
        .rsplit_once('/')
        .expect("the suite documents have a resource root")
        .0;
    format!("{resources}/{}/{name}", avl_wire::program::LANE_DOCUMENT_DIRECTORY)
}

impl Repo {
    /// Writes one file into the checkout, creating its directories, and answers its path.
    pub(super) fn write(&self, relative: &str, content: &str) -> PathBuf {
        write_bytes(&self.root, relative, content.as_bytes())
    }
}

pub(super) fn write_bytes(root: &Path, relative: &str, content: &[u8]) -> PathBuf {
    let path = relative.split('/').fold(root.to_path_buf(), |path, segment| path.join(segment));
    fs::create_dir_all(path.parent().expect("a file has a parent")).expect("create directories");
    fs::write(&path, content).expect("write a fixture file");
    path
}

/// Runs git in a fixture checkout with an identity of its own, so no user configuration is needed.
pub(super) fn run_git(repo: &Path, argv: &[&str]) -> std::io::Result<Output> {
    Command::new("git")
        .arg("-C")
        .arg(repo)
        .args(["-c", "user.email=plan@example.invalid", "-c", "user.name=plan"])
        .args(argv)
        .output()
}

/// An archive of files by entry name, in a directory of its own.
pub(super) struct Zip {
    _dir: TempDir,
    pub path: PathBuf,
}

pub(super) fn zip_of(entries: &[(&str, &[u8])]) -> Zip {
    let dir = TempDir::new().expect("a temporary directory");
    let path = dir.path().join("traces.zip");
    let mut writer = zip::ZipWriter::new(fs::File::create(&path).expect("create the zip"));
    let mut sorted = entries.to_vec();
    sorted.sort_by_key(|(name, _)| *name);
    for (name, content) in sorted {
        writer
            .start_file(name, zip::write::SimpleFileOptions::default())
            .expect("start a zip entry");
        writer.write_all(content).expect("write a zip entry");
    }
    writer.finish().expect("finish the zip");
    Zip { _dir: dir, path }
}
