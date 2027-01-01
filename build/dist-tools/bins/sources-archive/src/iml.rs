// Copyright 2000-2027 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The production source roots of an `.iml` file.

use anyhow::{Context as _, Result, anyhow, bail};
use quick_xml::events::{BytesStart, Event};
use quick_xml::{Reader, XmlVersion};

#[derive(Debug, PartialEq, Eq)]
pub(crate) struct SourceRoot {
    /// The path of the root in the form of `directory` of [`source_roots`].
    pub(crate) path: String,
    /// The directory of the files of the root in the archive, empty for a root without a prefix.
    pub(crate) prefix: String,
}

/// The production source roots and resource roots of the module file `text`, which lies in `directory`.
pub(crate) fn source_roots(text: &str, directory: &str) -> Result<Vec<SourceRoot>> {
    let mut reader = Reader::from_str(text);
    let mut roots = Vec::new();
    loop {
        match reader.read_event()? {
            Event::Start(tag) | Event::Empty(tag) if tag.name().as_ref() == "sourceFolder" => roots.extend(source_root(&tag, directory)?),
            Event::Eof => return Ok(roots),
            _ => {}
        }
    }
}

fn source_root(tag: &BytesStart<'_>, directory: &str) -> Result<Option<SourceRoot>> {
    let attribute = |name: &str| -> Result<Option<String>> {
        tag.try_get_attribute(name)?
            .map(|attribute| Ok(attribute.normalized_value(XmlVersion::Implicit1_0)?.into_owned()))
            .transpose()
    };
    let url = attribute("url")?.context("a sourceFolder has no url")?;
    let prefix = match attribute("type")?.as_deref() {
        None if attribute("isTestSource")?.as_deref() == Some("true") => return Ok(None),
        None | Some("java-source") => attribute("packagePrefix")?.unwrap_or_default().replace('.', "/"),
        Some("java-resource") => attribute("relativeOutputPath")?.unwrap_or_default(),
        // The types of the tests, and of other languages whose files the archive does not hold.
        Some(_) => return Ok(None),
    };
    let relative = url
        .strip_prefix("file://$MODULE_DIR$")
        .ok_or_else(|| anyhow!("the source root {url} is not below $MODULE_DIR$"))?;
    Ok(Some(SourceRoot {
        path: join(directory, relative)?,
        prefix: prefix.trim_matches('/').to_owned(),
    }))
}

/// Joins `relative` to `directory` and resolves `..`, because Bazel gives each file without it.
fn join(directory: &str, relative: &str) -> Result<String> {
    let mut parts: Vec<&str> = directory.split('/').filter(|part| !part.is_empty()).collect();
    for part in relative.split('/').filter(|part| !part.is_empty() && *part != ".") {
        if part != ".." {
            parts.push(part);
        } else if parts.pop().is_none() {
            bail!("the source root {relative} of {directory} is outside the repository");
        }
    }
    let root = if directory.starts_with('/') { "/" } else { "" };
    Ok(format!("{root}{}", parts.join("/")))
}
