//! The command line of the tool.

use std::ffi::OsString;
use std::path::{Path, PathBuf};

use anyhow::{Context as _, bail};
use appinfo::ApplicationInfo;

#[derive(Debug, Eq, PartialEq)]
pub(crate) struct Arguments {
    pub(crate) kind: Kind,
    /// The code of the product in the feed, such as `CL`. The feed of JetBrains Client states the code of its IDE.
    pub(crate) product_code: String,
    pub(crate) build_number: String,
    pub(crate) quality: Quality,
    /// The directory with the installers. The feed goes into its `feed` directory.
    pub(crate) artifacts: PathBuf,
    pub(crate) java: PathBuf,
    pub(crate) generator: GeneratorSource,
}

#[derive(Debug, Eq, PartialEq)]
pub(crate) enum Kind {
    Product(ProductBuild),
    JetBrainsClient,
}

/// The facts of a TeamCity build that the feed of a product states. A build outside TeamCity has none of them.
#[derive(Debug, Default, Eq, PartialEq)]
pub(crate) struct ProductBuild {
    /// The URL of the artifacts of the build that publishes the feed.
    pub(crate) artifacts_url: Option<String>,
    pub(crate) branch: Option<String>,
    pub(crate) commit: Option<String>,
}

#[derive(Debug, Eq, PartialEq)]
pub(crate) enum GeneratorSource {
    Archive(PathBuf),
    /// The credentials file has the user name on its first line and the password on its second line.
    Url {
        url: String,
        credentials: PathBuf,
    },
}

#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub(crate) enum Quality {
    Nightly,
    Eap,
    Public,
}

impl Quality {
    /// A nightly build has a build number with two parts at most, such as `271.6438`. A nightly build of an EAP product is
    /// a nightly build.
    fn of(build_number: &str, is_eap: bool) -> Self {
        if build_number.matches('.').count() <= 1 {
            Self::Nightly
        } else if is_eap {
            Self::Eap
        } else {
            Self::Public
        }
    }

    pub(crate) const fn name(self) -> &'static str {
        match self {
            Self::Nightly => "nightly",
            Self::Eap => "eap",
            Self::Public => "public",
        }
    }
}

/// Reads the arguments. `--flagfile` names a file with one more argument on each line.
pub(crate) fn parse(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Arguments> {
    let mut args: Vec<OsString> = args.into_iter().collect();
    if let Some(flag_file) = cli::parse(args.iter().cloned())?.take("--flagfile")? {
        let content = std::fs::read_to_string(&flag_file).with_context(|| format!("cannot read {flag_file}"))?;
        args.extend(content.lines().map(OsString::from));
    }

    let mut options = cli::parse(args)?;
    options.take("--flagfile")?;
    let build_number = options.require("--build-number")?;
    let is_eap = match (options.take("--application-info")?, options.take("--eap")?.as_deref()) {
        (Some(file), None) => ApplicationInfo::load(Path::new(&file), &[], None, 0)?.is_eap,
        (None, Some("true")) => true,
        (None, Some("false")) => false,
        (None, Some(value)) => bail!("--eap must be true or false, but got {value:?}"),
        (Some(_), Some(_)) | (None, None) => bail!("expected either --application-info or --eap"),
    };
    let kind = match options.require("--kind")?.as_str() {
        "product" => Kind::Product(ProductBuild {
            artifacts_url: options.take("--artifacts-url")?,
            branch: options.take("--branch")?,
            commit: options.take("--commit")?,
        }),
        "jetbrains-client" => Kind::JetBrainsClient,
        kind => bail!("--kind must be product or jetbrains-client, but got {kind:?}"),
    };
    let generator = match (options.take("--generator")?, options.take("--generator-url")?) {
        (Some(archive), None) => GeneratorSource::Archive(archive.into()),
        (None, Some(url)) => GeneratorSource::Url {
            url,
            credentials: options.require("--credentials")?.into(),
        },
        (Some(_), Some(_)) | (None, None) => bail!("expected either --generator or --generator-url"),
    };
    let arguments = Arguments {
        kind,
        product_code: options.require("--product-code")?,
        quality: Quality::of(&build_number, is_eap),
        build_number,
        artifacts: absolute(&options.require("--artifacts")?)?,
        java: absolute(&options.require("--java")?)?,
        generator,
    };
    options.finish()?;
    Ok(arguments)
}

/// The generator starts in another directory, so it gets absolute paths only.
fn absolute(path: &str) -> anyhow::Result<PathBuf> {
    std::path::absolute(path).with_context(|| format!("cannot resolve {path}"))
}

#[cfg(test)]
mod tests;
