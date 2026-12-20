// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Self-contained distribution primitives exposed by the `dist-installer` facade.

use std::collections::{BTreeMap, HashSet};
use std::fs::{self, File};
use std::io::{Read as _, Write as _};
use std::path::{Path, PathBuf};

use anyhow::{Context as _, Result, bail, ensure};
use codesign::{ClientOptions, SignUninstallerRequest, WindowsSignOptions};
use helpplugin::{HelpPluginForProduct, read_product_name, write_help_plugin_for_product};
use javaglob::JavaGlob;
use nativesign::overlay::{self, Input};
use nativesign::signing::{KindFilter, SignPolicy, Signing};
use nsis::{NsisAppInfo, NsisBuildNumber, NsisInput, NsisOptions, NsisSigningMode, WindowsArch, build_nsis_installer};
use pluginrepo::blockmap;
use pluginrepo::plugin_repository::bundles::{self, BundleInput};
use pluginrepo::plugin_repository::{self, PLUGINS_XML};
use rayon::prelude::*;
use serde::{Deserialize, Serialize};
use tararchive::{DirectoryTarGz, write_directory_tar_gz};
use zip::write::SimpleFileOptions;
use zip::{ZipArchive, ZipWriter};
use ziparchive::{DirectoryZipOptions, SpecZipOptions, write_directory_zip, write_spec_zip};

use crate::overlay_cache;

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PluginRepositorySpec {
    build_number: String,
    #[serde(default)]
    plugins: Vec<PluginSpec>,
    #[serde(default)]
    bundles: Vec<BundleSpec>,
    bundles_file: Option<PathBuf>,
    bundle_assets_dir: Option<PathBuf>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct PluginSpec {
    zip: PathBuf,
    relative_path: Option<String>,
    plugin_xml: Option<String>,
    plugin_xml_file: Option<PathBuf>,
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BundleSpec {
    id: String,
    name: String,
    vendor: String,
    description: String,
    included: Vec<String>,
    #[serde(default)]
    recommended: Vec<String>,
    icon_svg: Option<PathBuf>,
    product_code: Option<String>,
    replaces: Option<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct PluginRepositoryXmlSummary {
    pub(crate) plugins_xml: String,
    pub(crate) plugin_count: usize,
    pub(crate) bundle_count: usize,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct BlockMapOutput {
    pub(crate) file: String,
    pub(crate) blockmap: String,
    pub(crate) hash: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct BlockMapSummary {
    pub(crate) outputs: Vec<BlockMapOutput>,
}

pub(crate) enum ProductSource {
    ApplicationInfo(PathBuf),
    ProductName(String),
}

pub(crate) enum BuildNumberSource {
    Value(String),
    File(PathBuf),
}

pub(crate) struct HelpPluginRequest {
    pub(crate) product: ProductSource,
    pub(crate) build_number: BuildNumberSource,
    pub(crate) plugin_version: Option<String>,
    pub(crate) expected_directory: Option<String>,
    pub(crate) main_jar: PathBuf,
    pub(crate) lib_jars: Vec<PathBuf>,
    pub(crate) topics: PathBuf,
    pub(crate) images: Option<PathBuf>,
    pub(crate) search: PathBuf,
    pub(crate) zh_cn_topics: Option<PathBuf>,
    pub(crate) zh_cn_search: Option<PathBuf>,
    pub(crate) out: PathBuf,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct HelpPluginSummary {
    pub(crate) out: String,
    pub(crate) directory_name: String,
    pub(crate) plugin_xml: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct KeymapPluginOutput {
    pub(crate) zip: String,
    pub(crate) plugin_xml: String,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct KeymapPluginsSummary {
    pub(crate) plugins: Vec<KeymapPluginOutput>,
}

pub(crate) enum SignNativeJarTarget {
    Overlay {
        input: Input,
        overlay: PathBuf,
        cache_dir: Option<PathBuf>,
    },
    SignedJar {
        library: PathBuf,
        out: PathBuf,
    },
}

pub(crate) struct SignNativeJarRequest {
    pub(crate) target: SignNativeJarTarget,
    pub(crate) client: PathBuf,
    pub(crate) options: PathBuf,
    pub(crate) credentials: PathBuf,
    pub(crate) signed_files: Option<PathBuf>,
    pub(crate) kinds: KindFilter,
    pub(crate) verify_signed: bool,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct SignNativeJarSummary {
    pub(crate) output: String,
    pub(crate) signed_files: Vec<String>,
}

pub(crate) enum SignUninstallerOptions {
    File(PathBuf),
    Inline {
        content_type: String,
        extensions: Vec<(String, String)>,
    },
}

pub(crate) struct SignUninstallerCommandRequest {
    pub(crate) target: PathBuf,
    pub(crate) copy_out: PathBuf,
    pub(crate) work_dir: PathBuf,
    pub(crate) client: PathBuf,
    pub(crate) options: SignUninstallerOptions,
    pub(crate) credentials: Option<PathBuf>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct SignUninstallerSummary {
    pub(crate) target: String,
    pub(crate) copy_out: String,
}

pub(crate) fn plugin_repository_xml(spec_path: &Path, dir: &Path) -> Result<PluginRepositoryXmlSummary> {
    let raw = fs::read(spec_path).with_context(|| format!("cannot read {}", spec_path.display()))?;
    let spec: PluginRepositorySpec = serde_json::from_slice(&raw).with_context(|| format!("cannot parse {}", spec_path.display()))?;
    ensure!(!spec.build_number.trim().is_empty(), "buildNumber must not be empty");

    let mut plugins = Vec::with_capacity(spec.plugins.len());
    for entry in spec.plugins {
        let zip_path = if entry.zip.is_absolute() { entry.zip } else { dir.join(entry.zip) };
        let relative_path = match entry.relative_path {
            Some(path) if !path.trim().is_empty() => path,
            Some(_) => bail!("relativePath for {} must not be empty", zip_path.display()),
            None => slash_relative_path(dir, &zip_path)?,
        };
        let descriptor = match (entry.plugin_xml, entry.plugin_xml_file) {
            (Some(xml), None) => xml,
            (None, Some(file)) => fs::read_to_string(&file).with_context(|| format!("cannot read {}", file.display()))?,
            (Some(_), Some(_)) => bail!("{} sets both pluginXml and pluginXmlFile", zip_path.display()),
            (None, None) => bail!("{} must set pluginXml or pluginXmlFile", zip_path.display()),
        };
        let size = fs::metadata(&zip_path)
            .with_context(|| format!("cannot read {}", zip_path.display()))?
            .len();
        plugins.push(plugin_repository::read_plugin(
            &descriptor,
            &relative_path,
            size,
            &spec.build_number,
        )?);
    }

    let bundles = match (spec.bundles_file, spec.bundle_assets_dir) {
        (Some(file), Some(assets)) => {
            ensure!(spec.bundles.is_empty(), "cannot set both bundles and bundlesFile");
            bundles::read_bundles(&file, &assets)?
        }
        (None, None) => bundles::from_inputs(
            spec.bundles
                .into_iter()
                .map(|bundle| BundleInput {
                    id: bundle.id,
                    name: bundle.name,
                    vendor: bundle.vendor,
                    description: bundle.description,
                    included: bundle.included,
                    recommended: bundle.recommended,
                    icon_svg: bundle.icon_svg,
                    product_code: bundle.product_code,
                    replaces: bundle.replaces,
                })
                .collect(),
        )?,
        _ => bail!("bundlesFile and bundleAssetsDir must be set together"),
    };

    fs::create_dir_all(dir).with_context(|| format!("cannot create {}", dir.display()))?;
    for bundle in &bundles {
        bundle.write_descriptor(dir, &spec.build_number)?;
    }

    let plugin_count = plugins.len();
    let bundle_count = bundles.len();
    let plugins_xml_path = dir.join(PLUGINS_XML);
    let xml = plugin_repository::plugins_xml(plugins, &bundles, &spec.build_number);
    fs::write(&plugins_xml_path, xml).with_context(|| format!("cannot write {}", plugins_xml_path.display()))?;

    Ok(PluginRepositoryXmlSummary {
        plugins_xml: plugins_xml_path.display().to_string(),
        plugin_count,
        bundle_count,
    })
}

pub(crate) fn write_blockmaps(files: &[PathBuf]) -> Result<BlockMapSummary> {
    let outputs: Vec<BlockMapOutput> = if files.len() > 1 {
        files.par_iter().map(|file| write_one_blockmap(file)).collect::<Result<_>>()?
    } else {
        files.iter().map(|file| write_one_blockmap(file)).collect::<Result<_>>()?
    };
    Ok(BlockMapSummary { outputs })
}

fn write_one_blockmap(file: &Path) -> Result<BlockMapOutput> {
    blockmap::write_block_map(file)?;
    Ok(BlockMapOutput {
        file: file.display().to_string(),
        blockmap: append_suffix(file, ".blockmap.zip").display().to_string(),
        hash: append_suffix(file, ".hash.json").display().to_string(),
    })
}

fn append_suffix(file: &Path, suffix: &str) -> PathBuf {
    let mut name = file.as_os_str().to_owned();
    name.push(suffix);
    PathBuf::from(name)
}

pub(crate) fn help_plugin(request: &HelpPluginRequest) -> Result<HelpPluginSummary> {
    let product_name = match &request.product {
        ProductSource::ApplicationInfo(path) => read_product_name(path)?,
        ProductSource::ProductName(name) => name.clone(),
    };
    let build_number = match &request.build_number {
        BuildNumberSource::Value(value) => value.clone(),
        BuildNumberSource::File(path) => {
            let text = fs::read_to_string(path).with_context(|| format!("cannot read the build number of {}", path.display()))?;
            let trimmed = text.trim();
            if trimmed.is_empty() {
                bail!("the build number file {} is empty", path.display());
            }
            trimmed.to_owned()
        }
    };
    let output = write_help_plugin_for_product(&HelpPluginForProduct {
        product_name: &product_name,
        build_number: &build_number,
        plugin_version: request.plugin_version.as_deref(),
        expected_directory: request.expected_directory.as_deref(),
        main_jar: &request.main_jar,
        lib_jars: &request.lib_jars,
        topics: &request.topics,
        images: request.images.as_deref(),
        search: &request.search,
        zh_cn_topics: request.zh_cn_topics.as_deref(),
        zh_cn_search: request.zh_cn_search.as_deref(),
        out: &request.out,
    })?;
    Ok(HelpPluginSummary {
        out: request.out.display().to_string(),
        directory_name: output.directory_name,
        plugin_xml: output.plugin_xml,
    })
}

pub(crate) fn write_keymap_plugins(keymaps: &Path, build_number: &str, out: &Path) -> Result<KeymapPluginsSummary> {
    fs::create_dir_all(out).with_context(|| format!("cannot create {}", out.display()))?;
    let written = pluginrepo::published_plugins::keymaps::write_keymap_plugins(keymaps, build_number, out)?;
    let plugins = written
        .into_iter()
        .map(|plugin| KeymapPluginOutput {
            zip: out.join(&plugin.file_name).display().to_string(),
            plugin_xml: plugin.descriptor,
        })
        .collect();
    Ok(KeymapPluginsSummary { plugins })
}

pub(crate) fn sign_native_jar(request: &SignNativeJarRequest) -> Result<SignNativeJarSummary> {
    let write_signed_files = request.signed_files.is_some();
    let signing = Signing {
        client: request.client.clone(),
        options: request.options.clone(),
        credentials: request.credentials.clone(),
        signed_files: request.signed_files.clone().unwrap_or_default(),
    };
    let policy = SignPolicy {
        kinds: request.kinds,
        verify_signed: request.verify_signed,
    };
    match &request.target {
        SignNativeJarTarget::Overlay { input, overlay, cache_dir } => {
            let signed_files = match cache_dir {
                Some(cache_dir) => overlay_cache::write_cached_overlay(input, overlay, cache_dir, &signing, policy, write_signed_files)?,
                None => overlay::write_overlay_with_policy(input, overlay, &signing, policy, write_signed_files)?,
            };
            Ok(SignNativeJarSummary {
                output: overlay.display().to_string(),
                signed_files,
            })
        }
        SignNativeJarTarget::SignedJar { library, out } => {
            let signed_map = overlay::sign_library_entries(library, &signing, policy, write_signed_files)?;
            write_signed_jar(library, out, &signed_map)?;
            Ok(SignNativeJarSummary {
                output: out.display().to_string(),
                signed_files: signed_map.into_keys().collect(),
            })
        }
    }
}

pub(crate) fn sign_uninstaller(request: &SignUninstallerCommandRequest) -> Result<SignUninstallerSummary> {
    let options = match &request.options {
        SignUninstallerOptions::File(path) => WindowsSignOptions::File(path),
        SignUninstallerOptions::Inline { content_type, extensions } => WindowsSignOptions::Inline(ClientOptions {
            content_type: content_type.clone(),
            extensions: extensions.clone(),
        }),
    };
    codesign::sign_uninstaller(&SignUninstallerRequest {
        target: &request.target,
        copy_out: &request.copy_out,
        work_dir: &request.work_dir,
        client: &request.client,
        options,
        credentials: request.credentials.as_deref(),
    })?;
    Ok(SignUninstallerSummary {
        target: request.target.display().to_string(),
        copy_out: request.copy_out.display().to_string(),
    })
}

fn write_signed_jar(library: &Path, out: &Path, signed_map: &BTreeMap<String, Vec<u8>>) -> Result<()> {
    if let Some(parent) = out.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let temp = overlay::temp_sibling(out);
    let write_result = (|| -> Result<()> {
        {
            let input = File::open(library).with_context(|| format!("cannot open {}", library.display()))?;
            let mut archive = ZipArchive::new(input).with_context(|| format!("cannot read {}", library.display()))?;
            let mut writer = ZipWriter::new(File::create(&temp).with_context(|| format!("cannot create {}", temp.display()))?);
            for index in 0..archive.len() {
                let file = archive
                    .by_index(index)
                    .with_context(|| format!("cannot read entry {index} of {}", library.display()))?;
                let replacement = {
                    let name = file
                        .name()
                        .with_context(|| format!("cannot read entry {index} name of {}", library.display()))?;
                    signed_map.get(name.as_ref()).map(|signed_bytes| (name.into_owned(), signed_bytes))
                };
                if let Some((name, signed_bytes)) = replacement {
                    let mut options = SimpleFileOptions::default().compression_method(file.compression());
                    if let Some(modified) = file.last_modified() {
                        options = options.last_modified_time(modified);
                    }
                    if let Some(mode) = file.unix_mode() {
                        options = options.unix_permissions(mode);
                    }
                    drop(file);
                    writer
                        .start_file(name.as_str(), options)
                        .with_context(|| format!("cannot write {name} to {}", temp.display()))?;
                    writer
                        .write_all(signed_bytes)
                        .with_context(|| format!("cannot write {name} to {}", temp.display()))?;
                } else {
                    writer
                        .raw_copy_file(file)
                        .with_context(|| format!("cannot copy entry {index} to {}", temp.display()))?;
                }
            }
            writer.finish().with_context(|| format!("cannot finish {}", temp.display()))?;
        }
        overlay::replace_file(&temp, out)?;
        Ok(())
    })();
    if write_result.is_err() {
        let _ = fs::remove_file(&temp);
    }
    write_result
}

fn slash_relative_path(dir: &Path, path: &Path) -> Result<String> {
    let relative = path
        .strip_prefix(dir)
        .with_context(|| format!("{} is not inside {}", path.display(), dir.display()))?;
    let parts: Vec<String> = relative
        .components()
        .map(|component| component.as_os_str().to_string_lossy().into_owned())
        .collect();
    ensure!(
        !parts.is_empty(),
        "zip path {} equals target directory {}",
        path.display(),
        dir.display()
    );
    Ok(parts.join("/"))
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct ArchiveSummary {
    pub(crate) out: String,
    pub(crate) entries: usize,
}

pub(crate) fn write_tar_gz(dirs: &[PathBuf], root: &str, executable_globs: &[String], mtime: u64, out: &Path) -> Result<ArchiveSummary> {
    let globs: Vec<JavaGlob> = executable_globs
        .iter()
        .map(|pattern| JavaGlob::compile(pattern))
        .collect::<Result<_>>()?;
    let is_executable = |rel_path: &str| globs.iter().any(|glob| glob.matches(rel_path));
    let entries = write_directory_tar_gz(&DirectoryTarGz {
        dirs,
        root,
        is_executable: &is_executable,
        mtime,
        out,
    })?;
    Ok(ArchiveSummary {
        out: out.display().to_string(),
        entries,
    })
}

pub(crate) fn write_zip_dir(dirs: &[PathBuf], root: &str, compression_level: u32, mtime: u64, out: &Path) -> Result<ArchiveSummary> {
    let entries = write_directory_zip(&DirectoryZipOptions {
        dirs,
        root,
        mtime,
        compression_level,
        out,
    })?;
    Ok(ArchiveSummary {
        out: out.display().to_string(),
        entries,
    })
}

pub(crate) fn write_zip_spec(spec: &Path, compression_level: u32, mtime: u64, out: &Path) -> Result<ArchiveSummary> {
    let entries = write_spec_zip(&SpecZipOptions {
        spec,
        mtime,
        compression_level,
        out,
    })?;
    Ok(ArchiveSummary {
        out: out.display().to_string(),
        entries,
    })
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct CheckNsisZipSummary {
    pub(crate) checked_files: usize,
}

pub(crate) fn check_nsis_zip(exe: &Path, zip: &Path) -> Result<CheckNsisZipSummary> {
    let checked_files = nsis::check_nsis_zip(exe, zip)?;
    Ok(CheckNsisZipSummary { checked_files })
}

pub(crate) enum NsisAppInfoSource {
    XmlFile(PathBuf),
    Explicit {
        short_company_name: String,
        full_product_name: String,
        major_version: String,
        minor_version: String,
        version: String,
        is_eap: bool,
    },
}

pub(crate) struct NsisUninstallerSigningRequest {
    pub(crate) client: PathBuf,
    pub(crate) options: SignUninstallerOptions,
    pub(crate) credentials: Option<PathBuf>,
}

pub(crate) struct NsisCommandRequest {
    pub(crate) dirs: Vec<PathBuf>,
    pub(crate) nsis_dir: PathBuf,
    pub(crate) nsis_conf_dir: PathBuf,
    pub(crate) community_dir: Option<PathBuf>,
    pub(crate) images: Vec<PathBuf>,
    pub(crate) custom_nsi_files: Vec<PathBuf>,
    pub(crate) app_info: NsisAppInfoSource,
    pub(crate) build_number: BuildNumberSource,
    pub(crate) mtime: u64,
    pub(crate) arch: WindowsArch,
    pub(crate) base_file_name: String,
    pub(crate) product_code: String,
    pub(crate) associate_ipr: bool,
    pub(crate) file_associations: Vec<String>,
    pub(crate) full_name_override: Option<String>,
    pub(crate) alternative_full_name: Option<String>,
    pub(crate) uninstall_feedback_url: Option<String>,
    pub(crate) install_dir_name_override: Option<String>,
    pub(crate) system_selector_override: Option<String>,
    pub(crate) excluded_runtime_paths: Vec<String>,
    pub(crate) log_dir: Option<PathBuf>,
    pub(crate) out: PathBuf,
    pub(crate) uninstaller_out: Option<PathBuf>,
    pub(crate) uninstaller_signing: Option<NsisUninstallerSigningRequest>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct NsisSummary {
    pub(crate) out: String,
    #[serde(skip_serializing_if = "Option::is_none")]
    pub(crate) uninstaller_out: Option<String>,
}

pub(crate) fn build_nsis(request: &NsisCommandRequest) -> Result<NsisSummary> {
    let app_info = match &request.app_info {
        NsisAppInfoSource::XmlFile(path) => NsisAppInfo::XmlFile(path),
        NsisAppInfoSource::Explicit {
            short_company_name,
            full_product_name,
            major_version,
            minor_version,
            version,
            is_eap,
        } => NsisAppInfo::Explicit {
            short_company_name,
            full_product_name,
            major_version,
            minor_version,
            version,
            is_eap: *is_eap,
        },
    };
    let build_number = match &request.build_number {
        BuildNumberSource::File(path) => NsisBuildNumber::File(path),
        BuildNumberSource::Value(value) => NsisBuildNumber::Value(value),
    };
    let signing = request.uninstaller_signing.as_ref().map(|signing| {
        let options = match &signing.options {
            SignUninstallerOptions::File(path) => WindowsSignOptions::File(path),
            SignUninstallerOptions::Inline { content_type, extensions } => WindowsSignOptions::Inline(ClientOptions {
                content_type: content_type.clone(),
                extensions: extensions.clone(),
            }),
        };
        NsisSigningMode::UninstallerOnly {
            client: &signing.client,
            options,
            credentials: signing.credentials.as_deref(),
        }
    });

    build_nsis_installer(&NsisOptions {
        input: NsisInput::Directories(&request.dirs),
        nsis_dir: &request.nsis_dir,
        nsis_conf_dir: &request.nsis_conf_dir,
        community_dir: request.community_dir.as_deref(),
        images: &request.images,
        custom_nsi_files: &request.custom_nsi_files,
        app_info,
        build_number,
        mtime: request.mtime,
        arch: request.arch,
        base_file_name: &request.base_file_name,
        product_code: &request.product_code,
        associate_ipr: request.associate_ipr,
        file_associations: &request.file_associations,
        full_name_override: request.full_name_override.as_deref(),
        alternative_full_name: request.alternative_full_name.as_deref(),
        uninstall_feedback_url: request.uninstall_feedback_url.as_deref(),
        install_dir_name_override: request.install_dir_name_override.as_deref(),
        system_selector_override: request.system_selector_override.as_deref(),
        excluded_runtime_paths: &request.excluded_runtime_paths,
        log_dir: request.log_dir.as_deref(),
        out: &request.out,
        uninstaller_out: request.uninstaller_out.as_deref(),
        signing,
    })?;

    Ok(NsisSummary {
        out: request.out.display().to_string(),
        uninstaller_out: request.uninstaller_out.as_ref().map(|path| path.display().to_string()),
    })
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct PluginDescriptorSummary {
    pub(crate) out: String,
    pub(crate) source_jar: String,
}

const PLUGIN_XML_ENTRY: &str = "META-INF/plugin.xml";

pub(crate) fn extract_plugin_descriptor(jars: &[PathBuf], out: &Path) -> Result<PluginDescriptorSummary> {
    ensure!(!jars.is_empty(), "at least one --jar is required");
    let mut found: Option<(PathBuf, Vec<u8>)> = None;
    for jar in jars {
        let file = File::open(jar).with_context(|| format!("cannot open {}", jar.display()))?;
        let mut archive = ZipArchive::new(file).with_context(|| format!("cannot read {}", jar.display()))?;
        match archive.by_name(PLUGIN_XML_ENTRY) {
            Ok(mut entry) => {
                if let Some((previous, _)) = &found {
                    bail!(
                        "multiple jars contain {PLUGIN_XML_ENTRY}: {} and {}",
                        previous.display(),
                        jar.display()
                    );
                }
                let mut bytes = Vec::new();
                entry
                    .read_to_end(&mut bytes)
                    .with_context(|| format!("cannot read {PLUGIN_XML_ENTRY} from {}", jar.display()))?;
                found = Some((jar.clone(), bytes));
            }
            Err(zip::result::ZipError::FileNotFound) => {}
            Err(error) => {
                return Err(error).with_context(|| format!("cannot read {PLUGIN_XML_ENTRY} from {}", jar.display()));
            }
        }
    }
    let Some((source_jar, bytes)) = found else {
        bail!("no jar contains {PLUGIN_XML_ENTRY}");
    };
    if let Some(parent) = out.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    fs::write(out, &bytes).with_context(|| format!("cannot write {}", out.display()))?;
    Ok(PluginDescriptorSummary {
        out: out.display().to_string(),
        source_jar: source_jar.display().to_string(),
    })
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BuiltinModulesFileData {
    #[serde(default)]
    plugins: Vec<String>,
    #[serde(default)]
    layout: Vec<BuiltinModuleLayoutItem>,
    #[serde(default)]
    file_extensions: Vec<String>,
}

#[derive(Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase", deny_unknown_fields)]
struct BuiltinModuleLayoutItem {
    name: String,
    kind: String,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    class_path: Vec<String>,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct FilterBuiltinModulesSummary {
    pub(crate) out: String,
    pub(crate) layout_count: usize,
    pub(crate) file_extensions_count: usize,
}

pub(crate) fn filter_builtin_modules(
    input: &Path,
    out: &Path,
    allowed_plugin_aliases: &[String],
    clear_file_extensions: bool,
) -> Result<FilterBuiltinModulesSummary> {
    let text = fs::read_to_string(input).with_context(|| format!("cannot read {}", input.display()))?;
    let mut data: BuiltinModulesFileData =
        serde_json::from_str(&text).with_context(|| format!("{} is not a builtin modules file", input.display()))?;

    if !allowed_plugin_aliases.is_empty() {
        let existing: HashSet<&str> = data.layout.iter().map(|item| item.name.as_str()).collect();
        for alias in allowed_plugin_aliases {
            ensure!(
                existing.contains(alias.as_str()),
                "plugin alias '{alias}' was not found in {}",
                input.display()
            );
        }
        let allowed: HashSet<&str> = allowed_plugin_aliases.iter().map(String::as_str).collect();
        data.layout
            .retain(|item| item.kind != "pluginAlias" || allowed.contains(item.name.as_str()));
    }

    if clear_file_extensions {
        data.file_extensions.clear();
    }

    if let Some(parent) = out.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent).with_context(|| format!("cannot create {}", parent.display()))?;
    }
    let rendered = serde_json::to_string(&data).context("cannot serialize builtin modules")?;
    fs::write(out, rendered).with_context(|| format!("cannot write {}", out.display()))?;
    Ok(FilterBuiltinModulesSummary {
        out: out.display().to_string(),
        layout_count: data.layout.len(),
        file_extensions_count: data.file_extensions.len(),
    })
}
