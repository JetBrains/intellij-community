// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The offline help plugin zip `<ProductWithoutSpaces>Help.zip`, matching `BuiltInHelpPlugin.kt` of the build scripts.

use std::collections::BTreeMap;
use std::fs::{self, File};
use std::io::{self, Cursor, Read as _};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail};
use appinfo::ApplicationInfo;
use appinfo::plugin_stamps::plugin_build_number;
use jarpack::Writer;
use walkdir::WalkDir;
use zip::ZipWriter;
use zip::write::SimpleFileOptions;

use pluginrepo::plugin_repository::{PLUGIN_XML_ENTRY, ZipItem, write_zip};

const INDEXER_PREFIX: &str = "com/jetbrains/builtInHelp/indexer/";

/// The inputs of [`write_help_plugin`].
pub struct HelpPlugin<'a> {
    /// The `ApplicationInfo.xml` of the product, which supplies `fullProductName`.
    pub application_info: &'a Path,
    /// The build number of the product, such as `263.7307.150`.
    pub build_number: &'a str,
    /// Optional expected top-level directory name (such as `GoLandHelp`), checked against `ApplicationInfo.xml`.
    pub expected_directory: Option<&'a str>,
    /// The compiled jar of `intellij.builtInHelp`.
    pub main_jar: &'a Path,
    /// The module-library runtime jars of `intellij.builtInHelp` (the Lucene jars).
    pub lib_jars: &'a [PathBuf],
    /// The `topics/` directory of the help resources.
    pub topics: &'a Path,
    /// Optional `images/` directory of the help resources.
    pub images: Option<&'a Path>,
    /// The `search/` directory that `HelpIndexer` wrote for `topics/`.
    pub search: &'a Path,
    /// Optional `zh-cn/topics/` directory of the help resources.
    pub zh_cn_topics: Option<&'a Path>,
    /// Optional `zh-cn/search/` directory that `HelpIndexer` wrote for `zh-cn/topics/`.
    pub zh_cn_search: Option<&'a Path>,
    /// The output zip path, such as `GoLandHelp.zip`.
    pub out: &'a Path,
}

/// Renders `META-INF/plugin.xml` identically to `helpPluginXml` in `BuiltInHelpPlugin.kt`.
pub fn help_plugin_xml(version: &str, build_number: &str, product_name: &str) -> String {
    let product_lower_case = product_name.replace(' ', "-").to_lowercase();
    let plugin_id = format!("bundled-{product_lower_case}-help");
    let plugin_name = format!("{product_name} Help");
    let product_module_dep = format!("com.intellij.modules.{}", product_lower_case.replace("intellij-", ""));

    format!(
        r#"<idea-plugin allow-bundled-update="true">
  <name>{plugin_name}</name>
  <id>{plugin_id}</id>
  <version>{version}</version>
  <idea-version since-build="{build_number}"/>
  <vendor>JetBrains</vendor>
  <description>{product_name} Web Help for offline use: when help is invoked, pages are delivered via built-in Web server. In the plugin settings (Settings | Tools | {product_name} Help), you can opt to always use built-in help, even when Internet connection is available.</description>

  <depends>{product_module_dep}</depends>
  <dependencies>
    <module name="intellij.libraries.jackson3"/>
    <module name="intellij.libraries.jackson3.databind"/>
    <module name="intellij.libraries.jackson3.module.kotlin"/>
    <module name="intellij.libraries.jaxb"/>
    <module name="intellij.libraries.jsoup"/>
    <module name="intellij.libraries.kotlinx.coroutines.core"/>
    <module name="intellij.libraries.lucene.common"/>
    <module name="intellij.libraries.netty.buffer"/>
    <module name="intellij.libraries.netty.codec.http"/>
    <module name="intellij.platform.builtInServer.impl"/>
    <module name="intellij.platform.core"/>
    <module name="intellij.platform.core.impl"/>
    <module name="intellij.platform.credentialStore"/>
    <module name="intellij.platform.ide"/>
    <module name="intellij.platform.ide.core"/>
    <module name="intellij.platform.ide.impl"/>
    <module name="intellij.platform.ide.util.netty"/>
    <module name="intellij.platform.projectModel"/>
    <module name="intellij.platform.util.ex"/>
  </dependencies>
  <resource-bundle>messages.BuiltInHelpBundle</resource-bundle>

  <extensions defaultExtensionNs="com.intellij">
      <helpTargetProvider implementation="com.jetbrains.builtInHelp.BuiltInHelpManager"/>
      <httpRequestHandler implementation="com.jetbrains.builtInHelp.HelpSearchRequestHandler"/>
      <httpRequestHandler implementation="com.jetbrains.builtInHelp.HelpContentRequestHandler"/>
      <applicationConfigurable instance="com.jetbrains.builtInHelp.settings.SettingsPage"
                               displayName="{product_name} Help" groupId="tools"/>
  </extensions>
</idea-plugin>"#
    )
}

/// The inputs of [`write_help_plugin_for_product`].
pub struct HelpPluginForProduct<'a> {
    /// The full product name, such as `IntelliJ IDEA` or `GoLand`.
    pub product_name: &'a str,
    /// The build number of the product, such as `263.7307.150`.
    pub build_number: &'a str,
    /// Optional explicit plugin version; defaults to `plugin_build_number(build_number)`.
    pub plugin_version: Option<&'a str>,
    /// Optional expected top-level directory name (such as `GoLandHelp`), checked against `product_name`.
    pub expected_directory: Option<&'a str>,
    /// The compiled jar or classes directory of `intellij.builtInHelp`.
    pub main_jar: &'a Path,
    /// The module-library runtime jars of `intellij.builtInHelp` (the Lucene jars).
    pub lib_jars: &'a [PathBuf],
    /// The `topics/` directory of the help resources.
    pub topics: &'a Path,
    /// Optional `images/` directory of the help resources.
    pub images: Option<&'a Path>,
    /// The `search/` directory that `HelpIndexer` wrote for `topics/`.
    pub search: &'a Path,
    /// Optional `zh-cn/topics/` directory of the help resources.
    pub zh_cn_topics: Option<&'a Path>,
    /// Optional `zh-cn/search/` directory that `HelpIndexer` wrote for `zh-cn/topics/`.
    pub zh_cn_search: Option<&'a Path>,
    /// The output zip path, such as `GoLandHelp.zip`.
    pub out: &'a Path,
}

/// The metadata produced by [`write_help_plugin_for_product`].
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct HelpPluginOutput {
    pub directory_name: String,
    pub plugin_xml: String,
}

/// Reads `fullProductName` from an `ApplicationInfo.xml` file.
pub fn read_product_name(application_info: &Path) -> Result<String> {
    let app_info = ApplicationInfo::load(application_info, &[], None, 0)?;
    Ok(app_info.full_product_name)
}

/// Writes the offline help plugin zip `<ProductWithoutSpaces>Help.zip` with deterministic bytes.
pub fn write_help_plugin(request: &HelpPlugin<'_>) -> Result<()> {
    let product_name = read_product_name(request.application_info)?;
    write_help_plugin_for_product(&HelpPluginForProduct {
        product_name: &product_name,
        build_number: request.build_number,
        plugin_version: None,
        expected_directory: request.expected_directory,
        main_jar: request.main_jar,
        lib_jars: request.lib_jars,
        topics: request.topics,
        images: request.images,
        search: request.search,
        zh_cn_topics: request.zh_cn_topics,
        zh_cn_search: request.zh_cn_search,
        out: request.out,
    })
    .map(|_| ())
}

/// Writes the offline help plugin zip `<ProductWithoutSpaces>Help.zip` and returns its directory name and `plugin.xml`.
pub fn write_help_plugin_for_product(request: &HelpPluginForProduct<'_>) -> Result<HelpPluginOutput> {
    if request.zh_cn_topics.is_some() != request.zh_cn_search.is_some() {
        bail!("--zh-cn-topics and --zh-cn-search must be passed together");
    }
    let product_name = request.product_name;
    if product_name.trim().is_empty() {
        bail!("product name must not be empty");
    }
    let directory_name = format!("{}Help", product_name.replace(' ', ""));
    if let Some(expected) = request.expected_directory
        && expected != directory_name
    {
        bail!("--expected-directory={expected} does not match {directory_name} for product {product_name}");
    }
    let product_lower_case = product_name.replace(' ', "-").to_lowercase();
    let plugin_version = match request.plugin_version {
        Some(version) => version.to_owned(),
        None => plugin_build_number(request.build_number)?,
    };
    let descriptor = help_plugin_xml(&plugin_version, request.build_number, product_name);

    let main_jar = build_main_jar(request.main_jar, descriptor.as_bytes())?;
    let assets_jar = build_assets_jar(
        request.topics,
        request.images,
        request.search,
        request.zh_cn_topics,
        request.zh_cn_search,
    )?;

    let mut entries = BTreeMap::new();
    let main_jar_entry = format!("{directory_name}/lib/{product_lower_case}-help.jar");
    let assets_jar_entry = format!("{directory_name}/lib/help-{product_lower_case}-assets.jar");
    entries.insert(
        main_jar_entry,
        ZipItem::Bytes {
            data: main_jar,
            mode: 0o644,
        },
    );
    entries.insert(
        assets_jar_entry,
        ZipItem::Bytes {
            data: assets_jar,
            mode: 0o644,
        },
    );
    for lib_jar in request.lib_jars {
        let Some(file_name) = lib_jar.file_name().and_then(|name| name.to_str()) else {
            bail!("--lib-jar {} has no UTF-8 file name", lib_jar.display());
        };
        let entry = format!("{directory_name}/lib/{file_name}");
        if entries.contains_key(&entry) {
            bail!("duplicate jar entry {entry} from {}", lib_jar.display());
        }
        entries.insert(
            entry,
            ZipItem::File {
                source: lib_jar.clone(),
                mode: 0o644,
            },
        );
    }

    if let Some(parent) = request.out.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    write_zip(request.out, &entries)?;
    Ok(HelpPluginOutput {
        directory_name,
        plugin_xml: descriptor,
    })
}

/// Packs `<product>-help.jar` from `main_jar` (jar file or classes directory), excluding
/// `com/jetbrains/builtInHelp/indexer/**` and writing `descriptor` as `META-INF/plugin.xml`.
fn build_main_jar(main_jar: &Path, descriptor: &[u8]) -> Result<Vec<u8>> {
    let mut files: BTreeMap<String, Vec<u8>> = BTreeMap::new();
    if main_jar.is_dir() {
        for entry in WalkDir::new(main_jar).sort_by_file_name() {
            let entry = entry.with_context(|| format!("cannot walk {}", main_jar.display()))?;
            if entry.file_type().is_dir() {
                continue;
            }
            let relative = entry
                .path()
                .strip_prefix(main_jar)
                .with_context(|| format!("cannot relativize {}", entry.path().display()))?;
            let name: String = relative
                .components()
                .map(|component| component.as_os_str().to_string_lossy())
                .collect::<Vec<_>>()
                .join("/");
            if name == PLUGIN_XML_ENTRY || name.starts_with(INDEXER_PREFIX) {
                continue;
            }
            let bytes = fs::read(entry.path()).with_context(|| format!("cannot read {}", entry.path().display()))?;
            files.insert(name, bytes);
        }
    } else {
        let file = File::open(main_jar).with_context(|| format!("cannot open {}", main_jar.display()))?;
        let mut archive = zip::ZipArchive::new(file).with_context(|| format!("{} is not a jar", main_jar.display()))?;
        for index in 0..archive.len() {
            let mut entry = archive.by_index(index)?;
            if entry.is_dir() {
                continue;
            }
            let name = entry.name().to_owned();
            if name == PLUGIN_XML_ENTRY || name.starts_with(INDEXER_PREFIX) {
                continue;
            }
            let mut bytes = Vec::with_capacity(usize::try_from(entry.size()).unwrap_or(0));
            entry
                .read_to_end(&mut bytes)
                .with_context(|| format!("cannot read {name} of {}", main_jar.display()))?;
            files.insert(name, bytes);
        }
    }
    files.insert(PLUGIN_XML_ENTRY.to_owned(), descriptor.to_vec());

    let mut writer = Writer::new(Vec::new());
    for (name, data) in &files {
        writer.add(name, data, crc32(data), true)?;
    }
    Ok(writer.close()?.0)
}

/// Packs `help-<product>-assets.jar` as a compressed zip without a jar index, matching `writeNewZipWithoutIndex(..., compress = true)`.
fn build_assets_jar(
    topics: &Path,
    images: Option<&Path>,
    search: &Path,
    zh_cn_topics: Option<&Path>,
    zh_cn_search: Option<&Path>,
) -> Result<Vec<u8>> {
    let mut files: BTreeMap<String, PathBuf> = BTreeMap::new();
    collect_directory("topics", topics, &mut files)?;
    if let Some(images) = images {
        collect_directory("images", images, &mut files)?;
    }
    collect_directory("search", search, &mut files)?;
    if let Some(zh_cn_topics) = zh_cn_topics {
        collect_directory("zh-cn/topics", zh_cn_topics, &mut files)?;
    }
    if let Some(zh_cn_search) = zh_cn_search {
        collect_directory("zh-cn/search", zh_cn_search, &mut files)?;
    }

    let options = SimpleFileOptions::default()
        .compression_method(zip::CompressionMethod::Deflated)
        .last_modified_time(zip::DateTime::default())
        .unix_permissions(0o644);
    let mut zip = ZipWriter::new(Cursor::new(Vec::new()));
    for (name, source) in &files {
        zip.start_file(name, options)?;
        let mut reader = File::open(source).with_context(|| format!("cannot read {}", source.display()))?;
        io::copy(&mut reader, &mut zip).with_context(|| format!("cannot pack {name} from {}", source.display()))?;
    }
    Ok(zip.finish()?.into_inner())
}

fn collect_directory(prefix: &str, directory: &Path, files: &mut BTreeMap<String, PathBuf>) -> Result<()> {
    let metadata = fs::metadata(directory).with_context(|| format!("cannot read {}", directory.display()))?;
    if !metadata.is_dir() {
        bail!("{} is not a directory", directory.display());
    }
    for entry in WalkDir::new(directory).follow_links(true).min_depth(1).sort_by_file_name() {
        let entry = entry.with_context(|| format!("cannot walk {}", directory.display()))?;
        if entry.file_type().is_dir() {
            continue;
        }
        let Some(relative) = entry.path().strip_prefix(directory).ok().and_then(distpath::slash_path) else {
            bail!("{} is not a UTF-8 path below {}", entry.path().display(), directory.display());
        };
        let target = format!("{prefix}/{relative}");
        distpath::validate_path(&target)?;
        if files.insert(target.clone(), entry.into_path()).is_some() {
            bail!("duplicate help asset entry {target}");
        }
    }
    Ok(())
}

fn crc32(data: &[u8]) -> u32 {
    let mut crc = flate2::Crc::new();
    crc.update(data);
    crc.sum()
}

#[cfg(test)]
mod tests;
