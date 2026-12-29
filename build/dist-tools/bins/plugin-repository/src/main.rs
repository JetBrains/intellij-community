// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Writes the published plugins of an installer build into a repository directory.

#[cfg(test)]
mod test_support;
#[cfg(test)]
mod tests;

use std::collections::BTreeMap;
use std::ffi::OsString;
use std::fs;
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::process::ExitCode;

use anyhow::{Context as _, Result, anyhow, bail};
use appinfo::plugin_stamps::CompatibleBuildRange;
use pluginrepo::plugin_repository::{bundles, native_overlay};
use pluginrepo::published_plugins::{self, PluginAddition, PublishedPlugins};

const USAGE: &str = "usage: plugin-repository --index=<file> --root=<dir> --build-number=<file>
    --compatible-build-range=EXACT|NEWER_WITH_SAME_BASELINE --product-code=<code> --autoupload=<file> --keymaps=<dir>
    --out=<dir> --manifest=<file>
    [--bundles=<file> [--bundle-assets=<dir>] [--bundle-icon=<repo-path>=<file>]...] [--native-overlays=<file>]
    [--add=<module>[@<platform>][:<subdir>]=<dir>]... [--add-executables=<dir>=<file>]...
    [--extra-plugin=<path>=<zip>]... [--extra-plugin-dir=<prefix>=<dir>]...
   or: plugin-repository --check-bundles --bundles=<file> [--bundle-assets=<dir>] [--bundle-icon=<repo-path>=<file>]...";

fn main() -> ExitCode {
    cli::main(run)
}

fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, execute(args), 2)
}

fn execute(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut options = cli::parse(args)?;
    if options.flag("--help")? {
        println!("{USAGE}");
        return Ok(());
    }
    if options.flag("--check-bundles")? {
        let bundle_manifest = required(&mut options, "--bundles")?;
        let bundle_assets = options.take("--bundle-assets")?.map(PathBuf::from);
        let bundle_icons = bundle_icon_options(&mut options)?;
        finish(options)?;
        bundles::read_bundles_with_icons(&bundle_manifest, bundle_assets.as_deref(), &bundle_icons)?;
        return Ok(());
    }
    let index = required(&mut options, "--index")?;
    let root = required(&mut options, "--root")?;
    let build_number_file = required(&mut options, "--build-number")?;
    let compatible_build_range = options
        .require("--compatible-build-range")
        .map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    let compatible_build_range = CompatibleBuildRange::parse(&compatible_build_range)?;
    let product_code = options.require("--product-code").map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    let autoupload = options.take("--autoupload")?.map(PathBuf::from);
    let keymaps = required(&mut options, "--keymaps")?;
    let out = required(&mut options, "--out")?;
    let manifest = required(&mut options, "--manifest")?;
    let bundle_manifest = options.take("--bundles")?.map(PathBuf::from);
    let bundle_assets = options.take("--bundle-assets")?.map(PathBuf::from);
    let bundle_icons = bundle_icon_options(&mut options)?;
    let native_overlays = options.take("--native-overlays")?;
    let additions = addition_options(&mut options)?;
    let mut extras = zip_options(&mut options, "--extra-plugin")?;
    collect_extra_plugin_dirs(&mut options, &mut extras)?;
    finish(options)?;
    check_out_directory(&out)?;
    let build_number = read_build_number(&build_number_file)?;
    let native_overlays = match native_overlays {
        Some(list) => native_overlay::read_overlay_list(Path::new(&list), &root)?,
        None => BTreeMap::new(),
    };
    let autoupload = match &autoupload {
        Some(list) => fs::read_to_string(list).with_context(|| format!("cannot read the auto-upload list {}", list.display()))?,
        None => String::new(),
    };
    let bundles = match (bundle_manifest, bundle_assets) {
        (Some(file), assets) => {
            if assets.is_none() && bundle_icons.is_empty() {
                bail!("--bundles requires --bundle-assets or --bundle-icon");
            }
            bundles::read_bundles_with_icons(&file, assets.as_deref(), &bundle_icons)?
        }
        (None, None) if bundle_icons.is_empty() => Vec::new(),
        (None, _) => bail!("--bundle-assets and --bundle-icon require --bundles"),
    };
    published_plugins::write_published_plugins(&PublishedPlugins {
        index: &index,
        root: &root,
        build_number: &build_number,
        compatible_build_range,
        product_code: &product_code,
        autoupload: &autoupload,
        keymaps: &keymaps,
        bundles: &bundles,
        out: &out,
        manifest: &manifest,
        native_overlays: &native_overlays,
        additions: &additions,
        extras: &extras,
    })
}

fn required(options: &mut cli::Options, name: &str) -> Result<PathBuf> {
    let value = options.require(name).map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    Ok(PathBuf::from(value))
}

fn finish(mut options: cli::Options) -> Result<()> {
    let positional = options.positionals();
    options.finish().map_err(|error| anyhow!("{error:#}\n{USAGE}"))?;
    if !positional.is_empty() {
        bail!("{USAGE}");
    }
    Ok(())
}

fn read_build_number(path: &Path) -> Result<String> {
    let text = fs::read_to_string(path).with_context(|| format!("cannot read the build number of {}", path.display()))?;
    let trimmed = text.trim();
    if trimmed.is_empty() {
        bail!("the build number file {} is empty", path.display());
    }
    Ok(trimmed.to_owned())
}

/// Kept local instead of sharing in `cli` so edits do not re-key unrelated tools.
fn check_out_directory(out: &Path) -> Result<()> {
    match fs::read_dir(out) {
        Ok(mut entries) => {
            if entries.next().is_some() {
                bail!("the output directory {} is not empty", out.display());
            }
            Ok(())
        }
        Err(error) if error.kind() == io::ErrorKind::NotFound => Ok(()),
        Err(error) => Err(error).with_context(|| format!("the output directory {} is not a directory", out.display())),
    }
}

fn addition_options(options: &mut cli::Options) -> Result<Vec<PluginAddition>> {
    let mut additions: Vec<PluginAddition> = options
        .take_all("--add")?
        .into_iter()
        .map(|value| PluginAddition::parse(&value).map_err(|error| anyhow!("{error:#}\n{USAGE}")))
        .collect::<Result<_>>()?;
    let mut executables: BTreeMap<PathBuf, PathBuf> = BTreeMap::new();
    for value in options.take_all("--add-executables")? {
        let Some((dir, file)) = value.split_once('=').filter(|(dir, file)| !dir.is_empty() && !file.is_empty()) else {
            bail!("--add-executables={value} is not <dir>=<file>\n{USAGE}");
        };
        let dir = PathBuf::from(dir);
        if executables.insert(dir.clone(), PathBuf::from(file)).is_some() {
            bail!("--add-executables names the directory {} twice\n{USAGE}", dir.display());
        }
    }
    for (dir, file) in executables {
        let mut matched = false;
        for addition in &mut additions {
            if addition.source == dir {
                addition.executables = Some(file.clone());
                matched = true;
            }
        }
        if !matched {
            bail!(
                "--add-executables names {}, and no --add option uses that directory\n{USAGE}",
                dir.display()
            );
        }
    }
    Ok(additions)
}

fn bundle_icon_options(options: &mut cli::Options) -> Result<BTreeMap<String, PathBuf>> {
    let mut result = BTreeMap::new();
    for value in options.take_all("--bundle-icon")? {
        let Some((repo_path, file)) = value.split_once('=').filter(|(key, file)| !key.is_empty() && !file.is_empty()) else {
            bail!("--bundle-icon={value} is not <repo-path>=<file>\n{USAGE}");
        };
        if result.insert(repo_path.to_owned(), PathBuf::from(file)).is_some() {
            bail!("--bundle-icon names the icon {repo_path} twice\n{USAGE}");
        }
    }
    Ok(result)
}

fn zip_options(options: &mut cli::Options, name: &str) -> Result<BTreeMap<String, PathBuf>> {
    let mut result = BTreeMap::new();
    for value in options.take_all(name)? {
        let Some((zip, path)) = value.split_once('=').filter(|(zip, path)| !zip.is_empty() && !path.is_empty()) else {
            bail!("{name}={value} is not <path>=<zip>\n{USAGE}");
        };
        if result.insert(zip.to_owned(), PathBuf::from(path)).is_some() {
            bail!("{name} names the zip {zip} twice\n{USAGE}");
        }
    }
    Ok(result)
}

fn collect_extra_plugin_dirs(options: &mut cli::Options, extras: &mut BTreeMap<String, PathBuf>) -> Result<()> {
    for value in options.take_all("--extra-plugin-dir")? {
        let Some((prefix, dir)) = value.split_once('=').filter(|(_, dir)| !dir.is_empty()) else {
            bail!("--extra-plugin-dir={value} is not <prefix>=<dir>\n{USAGE}");
        };
        let prefix = prefix.trim_end_matches('/');
        let dir_path = Path::new(dir);
        let entries = fs::read_dir(dir_path).with_context(|| format!("cannot read extra plugin directory {}", dir_path.display()))?;
        let mut zips: Vec<(String, PathBuf)> = Vec::new();
        for entry in entries {
            let entry = entry.with_context(|| format!("cannot read an entry of {}", dir_path.display()))?;
            let path = entry.path();
            if path.is_file()
                && let Some(name) = entry.file_name().to_str()
                && name.ends_with(".zip")
            {
                zips.push((name.to_owned(), path));
            }
        }
        zips.sort_by(|first, second| first.0.cmp(&second.0));
        if zips.is_empty() {
            bail!("--extra-plugin-dir directory {} contains no .zip files", dir_path.display());
        }
        for (name, path) in zips {
            let rel_path = if prefix.is_empty() { name } else { format!("{prefix}/{name}") };
            if extras.insert(rel_path.clone(), path).is_some() {
                bail!("--extra-plugin-dir names the zip {rel_path} twice\n{USAGE}");
            }
        }
    }
    Ok(())
}
