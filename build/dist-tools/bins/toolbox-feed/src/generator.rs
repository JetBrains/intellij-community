//! The run of the feed generator.

use std::fs::{self, File};
use std::io::ErrorKind;
use std::path::Path;
use std::process::Command;

use anyhow::{Context as _, bail, ensure};
use tempfile::TempDir;
use zip::ZipArchive;

use crate::download::download;
use crate::options::{Arguments, GeneratorSource, Kind};

const FEED_SUFFIX: &str = ".feed.xz.signed";

/// An unpacked feed generator. The drop deletes it.
pub(crate) struct Generator {
    directory: TempDir,
}

impl Generator {
    /// Unpacks the generator into a temporary directory. The generator makes its own `7z` executable, so it needs files
    /// that it can change, and an input of a Bazel target does not have to be one.
    pub(crate) fn install(source: &GeneratorSource) -> anyhow::Result<Self> {
        let directory = tempfile::Builder::new()
            .prefix("toolbox-feed")
            .tempdir()
            .context("cannot create a temporary directory")?;
        match source {
            GeneratorSource::Archive(archive) => unpack(archive, directory.path())?,
            GeneratorSource::Url { url, credentials } => {
                let archive = directory.path().join("generator.zip");
                download(url, credentials, &archive)?;
                unpack(&archive, directory.path())?;
            }
        }
        Ok(Self { directory })
    }

    /// Runs the generator in the `feed` directory of the artifacts and returns the name of the feed. The generator signs
    /// the feed when the build has the credentials of the signing service. The name does not depend on it.
    pub(crate) fn run(&self, arguments: &Arguments) -> anyhow::Result<String> {
        ensure!(
            arguments.artifacts.is_dir(),
            "the artifact directory does not exist: {}",
            arguments.artifacts.display()
        );
        let feed_directory = arguments.artifacts.join("feed");
        let feeds = feed_directory.join("feeds");
        // a feed of an earlier run would hide that this run wrote none
        match fs::remove_dir_all(&feeds) {
            Err(error) if error.kind() != ErrorKind::NotFound => {
                return Err(error).with_context(|| format!("cannot delete {}", feeds.display()));
            }
            _ => {}
        }
        fs::create_dir_all(&feed_directory).with_context(|| format!("cannot create {}", feed_directory.display()))?;

        let status = Command::new(&arguments.java)
            .args(jvm_arguments(arguments))
            .arg("-cp")
            .arg(self.class_path()?)
            .arg(main_class(&arguments.kind))
            .current_dir(&feed_directory)
            .status()
            .with_context(|| format!("cannot run {}", arguments.java.display()))?;
        ensure!(status.success(), "the feed generator failed: {status}");
        find_feed(&feeds)
    }

    fn class_path(&self) -> anyhow::Result<std::ffi::OsString> {
        let lib = self.directory.path().join("lib");
        let jars = files_with_suffix(&lib, ".jar").context("the feed generator has no lib directory")?;
        ensure!(!jars.is_empty(), "the feed generator has no jar in {}", lib.display());
        std::env::join_paths(jars.iter().map(|jar| lib.join(jar))).context("cannot join the class path")
    }
}

fn unpack(archive: &Path, directory: &Path) -> anyhow::Result<()> {
    let extract = || -> anyhow::Result<()> { Ok(ZipArchive::new(File::open(archive)?)?.extract(directory)?) };
    extract().with_context(|| format!("cannot unpack {}", archive.display()))
}

const fn main_class(kind: &Kind) -> &'static str {
    match kind {
        Kind::Product(_) => "com.jetbrains.toolbox.feedgen.jbclient.Single_product_feed_generatorKt",
        Kind::JetBrainsClient => "com.jetbrains.toolbox.feedgen.jbclient.Jb_client_feed_generatorKt",
    }
}

/// The options of the JVM. The generator takes its parameters as system properties.
fn jvm_arguments(arguments: &Arguments) -> Vec<String> {
    let mut result: Vec<String> = ["-ea", "-Xmx2048m", "-XX:+HeapDumpOnOutOfMemoryError", "-Dfile.encoding=UTF-8"]
        .map(str::to_owned)
        .into();
    let mut property = |name: &str, value: &str| result.push(format!("-D{name}={value}"));
    property("artifactQuality", arguments.quality.name());
    property("build", &arguments.build_number);
    property("productJsonCode", &arguments.product_code);
    property("localArtifactsPath", &arguments.artifacts.to_string_lossy());
    match &arguments.kind {
        Kind::Product(product) => {
            property("type", "public");
            // not the staging service of Toolbox
            property("stack", "");
            let facts = [
                ("teamCityArtifactsUrl", &product.artifacts_url),
                ("branchName", &product.branch),
                ("commitHash", &product.commit),
            ];
            for (name, value) in facts {
                if let Some(value) = value {
                    property(name, value);
                }
            }
        }
        Kind::JetBrainsClient => property("singleBuildMode", "true"),
    }
    result
}

/// The generator can log an error and exit with 0, so only a file proves the feed.
fn find_feed(feeds: &Path) -> anyhow::Result<String> {
    let mut names = files_with_suffix(feeds, FEED_SUFFIX).context("the feed generator wrote no feed")?;
    let (Some(name), true) = (names.pop(), names.is_empty()) else {
        bail!("expected one *{FEED_SUFFIX} file of the feed generator in {}", feeds.display());
    };
    Ok(name)
}

/// The names of the files of `directory` that end with `suffix`, in their order.
fn files_with_suffix(directory: &Path, suffix: &str) -> anyhow::Result<Vec<String>> {
    let read = || -> std::io::Result<Vec<String>> {
        let mut names = Vec::new();
        for entry in fs::read_dir(directory)? {
            let name = entry?.file_name().to_string_lossy().into_owned();
            if name.ends_with(suffix) {
                names.push(name);
            }
        }
        names.sort_unstable();
        Ok(names)
    };
    read().with_context(|| format!("cannot read {}", directory.display()))
}

#[cfg(test)]
mod tests;
