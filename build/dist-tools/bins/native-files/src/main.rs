// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `native-files` writes the native files of one library jar for one platform. The selection and the layout are
//! [`jarpack::plan`], the rules of `nativeLib.kt`.
//!
//! Two rules run it. `content_module_jar` writes a tree and its inventory for each platform, and the collector places
//! the tree from the inventory. The `ij_plugin` rule takes an uncompressed ustar archive, which
//! `ij_plugin_archive_data` extracts into the plugin.
//!
//! ```text
//! native-files --library=<jar> --native-lib=<name> --platform=<HOST_PLATFORMS token>|all
//!              [--tree=<dir> --metadata-file=<json>] [--archive=<tar>] [--skipped-file=<path>]
//!              [--sign-client=<exe> --sign-options=<file> --sign-credentials=<file> --signed-files=<list>]
//! native-files (--library=<jar> | --candidates=<zip>) --overlay=<zip>
//!              --sign-client=<exe> --sign-options=<file> --sign-credentials=<file> --signed-files=<list>
//! native-files --pool=<manifest> --candidates=<zip> --candidate-index=<file>
//! native-files --home=<dir> --candidates=<zip> --candidate-index=<file>
//!              --bin-candidates=<zip> --bin-candidate-index=<file>
//! native-files --materialize-overlay=<dir> [--home=<dir> | --home-spec=<file>]
//!              [--candidate-index=<file> --overlay=<zip>]...
//! native-files --check-signatures=<stamp> --sign-options=<file> (--signed=<tree, tar or zip> --signed-files=<list>)...
//! ```
//!
//! With the four signing options, the tool signs the macOS and the Windows files of the selection that carry no
//! signature with the signing client before it writes the outputs, so the tree, the inventory and the archive hold the
//! signed bytes, see [`signing`]. The list names each file that it signed. The second form signs the native entries
//! of a library jar that stay in the jar, or the signing candidates of a pool, and writes them into an overlay, see
//! [`overlay`]. The third form selects the signing candidates of a published plugin pool and signs nothing, see
//! [`pool`]. The fourth form checks that each file of a list carries a signature of the pinned certificate, and that
//! each other signable file carries a signature, see [`check`].
//!
//! A run that succeeds writes nothing to stdout or stderr.

mod archive;
mod home_spec;
mod skipped;
mod tree;

use std::collections::HashMap;
use std::ffi::OsString;
use std::fs;
use std::io::Write;
use std::path::PathBuf;
use std::process::ExitCode;

use anyhow::{Context as _, bail};
use jarpack::nativelib;
use jarpack::{Entry, Jar, Target};
use nativesign::PlannedFile;
use nativesign::signing::{self, Signing};
use nativesign::{check, home, overlay, pool};
use platform::Platform;

fn main() -> ExitCode {
    cli::main(run)
}

/// One run of the tool, as the command line states it.
#[derive(Debug)]
struct Request {
    library: PathBuf,
    native_lib: String,
    target: Target,
    /// The tree directory and its inventory.
    tree: Option<(PathBuf, PathBuf)>,
    archive: Option<PathBuf>,
    skipped_file: Option<PathBuf>,
    signing: Option<Signing>,
}

/// The check of signed outputs.
#[derive(Debug)]
struct CheckRequest {
    stamp: PathBuf,
    options: PathBuf,
    /// Each signed tree or archive with the list of the files that its run signed.
    signed: Vec<(PathBuf, PathBuf)>,
}

/// The overlay of the signed native entries of a library jar, or of the signed candidates of a pool.
#[derive(Debug)]
struct OverlayRequest {
    input: overlay::Input,
    overlay: PathBuf,
    signing: Signing,
}

/// The selection of the signing candidates of a pool.
#[derive(Debug)]
struct PoolRequest {
    manifest: PathBuf,
    candidates: PathBuf,
    index: PathBuf,
}

/// Input source for selecting signing candidates or materializing signed overlays of an installer home.
#[derive(Debug)]
enum HomeSource {
    Directory(PathBuf),
    Spec(PathBuf),
}

impl HomeSource {
    fn path(&self) -> &std::path::Path {
        match self {
            Self::Directory(path) | Self::Spec(path) => path.as_path(),
        }
    }
}

/// The selection of the signing candidates of an installer home, split into stable and `bin/`/`MacOS/` buckets.
#[derive(Debug)]
struct HomeRequest {
    source: HomeSource,
    /// The directories of the home whose signed macOS libraries are candidates too.
    resigned_dirs: Vec<String>,
    stable_candidates: PathBuf,
    stable_index: PathBuf,
    bin_candidates: PathBuf,
    bin_index: PathBuf,
}

/// The materialization of signed home overlays into a replacement tree.
#[derive(Debug)]
struct MaterializeOverlayRequest {
    out_dir: PathBuf,
    source: Option<HomeSource>,
    overlays: Vec<(PathBuf, PathBuf)>,
}

/// The forms of the command line.
#[derive(Debug)]
enum Mode {
    Write(Box<Request>),
    Overlay(OverlayRequest),
    Pool(PoolRequest),
    Home(HomeRequest),
    MaterializeOverlay(MaterializeOverlayRequest),
    Check(CheckRequest),
}

/// Runs the tool and returns the exit code: 0, or 1 for any error.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let result = parse_options(args).and_then(|mode| match mode {
        Mode::Write(request) => execute(&request),
        Mode::Overlay(request) => overlay::write(&request.input, &request.overlay, &request.signing),
        Mode::Pool(request) => pool::select(&request.manifest, &request.candidates, &request.index),
        Mode::Home(request) => match &request.source {
            HomeSource::Directory(home_dir) => home::select(
                home_dir,
                &request.resigned_dirs,
                &request.stable_candidates,
                &request.stable_index,
                &request.bin_candidates,
                &request.bin_index,
            ),
            HomeSource::Spec(spec_file) => {
                let files = home_spec::read_files(spec_file)?;
                home::select_files(
                    &files,
                    &request.resigned_dirs,
                    &request.stable_candidates,
                    &request.stable_index,
                    &request.bin_candidates,
                    &request.bin_index,
                )
            }
        },
        Mode::MaterializeOverlay(request) => match &request.source {
            None => home::materialize_overlay(&request.overlays, None, &request.out_dir),
            Some(HomeSource::Directory(home_dir)) => home::materialize_overlay(
                &request.overlays,
                Some(home::MaterializeSource::Directory(home_dir)),
                &request.out_dir,
            ),
            Some(HomeSource::Spec(spec_file)) => {
                let files = home_spec::read_files(spec_file)?;
                home::materialize_overlay(&request.overlays, Some(home::MaterializeSource::Files(&files)), &request.out_dir)
            }
        },
        Mode::Check(request) => check::check(&request.options, &request.signed, &request.stamp),
    });
    cli::exit_code(errors, result, 1)
}

fn parse_options(args: impl IntoIterator<Item = OsString>) -> anyhow::Result<Mode> {
    let mut options = cli::parse(args)?;
    if let Some(stamp) = options.take("--check-signatures")? {
        let sign_options = PathBuf::from(options.require("--sign-options")?);
        let outputs = options.take_all("--signed")?;
        let lists = options.take_all("--signed-files")?;
        options.finish()?;
        if outputs.is_empty() {
            bail!("--check-signatures needs at least one --signed output");
        }
        if outputs.len() != lists.len() {
            bail!(
                "--check-signatures needs one --signed-files list for each --signed output, in the same order, and got {} outputs and {} lists",
                outputs.len(),
                lists.len()
            );
        }
        return Ok(Mode::Check(CheckRequest {
            stamp: PathBuf::from(stamp),
            options: sign_options,
            signed: outputs
                .into_iter()
                .map(PathBuf::from)
                .zip(lists.into_iter().map(PathBuf::from))
                .collect(),
        }));
    }
    if let Some(manifest) = options.take("--pool")? {
        let request = PoolRequest {
            manifest: PathBuf::from(manifest),
            candidates: PathBuf::from(options.require("--candidates")?),
            index: PathBuf::from(options.require("--candidate-index")?),
        };
        options.finish()?;
        if request.candidates == request.index {
            bail!("the output {} is named twice", request.index.display());
        }
        for output in [&request.candidates, &request.index] {
            if *output == request.manifest {
                bail!("the output {} is an input", output.display());
            }
        }
        return Ok(Mode::Pool(request));
    }
    if let Some(out_dir) = options.take("--materialize-overlay")? {
        let out_dir = PathBuf::from(out_dir);
        let source = match (options.take("--home")?, options.take("--home-spec")?) {
            (Some(dir), None) => Some(HomeSource::Directory(PathBuf::from(dir))),
            (None, Some(spec)) => Some(HomeSource::Spec(PathBuf::from(spec))),
            (None, None) => None,
            (Some(_), Some(_)) => bail!("--home and --home-spec are mutually exclusive"),
        };
        let indexes = options.take_all("--candidate-index")?;
        let overlays = options.take_all("--overlay")?;
        options.finish()?;
        if indexes.len() != overlays.len() {
            bail!(
                "--materialize-overlay needs one --overlay for each --candidate-index, in the same order, and got {} indexes and {} overlays",
                indexes.len(),
                overlays.len()
            );
        }
        let pairs: Vec<(PathBuf, PathBuf)> = indexes
            .into_iter()
            .map(PathBuf::from)
            .zip(overlays.into_iter().map(PathBuf::from))
            .collect();
        if let Some(source) = &source
            && source.path() == out_dir.as_path()
        {
            bail!("the output {} is an input", out_dir.display());
        }
        for (index, overlay) in &pairs {
            if *index == out_dir || *overlay == out_dir {
                bail!("the output {} is an input", out_dir.display());
            }
        }
        return Ok(Mode::MaterializeOverlay(MaterializeOverlayRequest {
            out_dir,
            source,
            overlays: pairs,
        }));
    }
    let home_dir = options.take("--home")?;
    let home_spec_file = options.take("--home-spec")?;
    if home_dir.is_some() || home_spec_file.is_some() {
        let source = match (home_dir, home_spec_file) {
            (Some(dir), None) => HomeSource::Directory(PathBuf::from(dir)),
            (None, Some(spec)) => HomeSource::Spec(PathBuf::from(spec)),
            _ => bail!("--home and --home-spec are mutually exclusive"),
        };
        let request = HomeRequest {
            source,
            resigned_dirs: options.take_all("--resign-mac-libraries")?,
            stable_candidates: PathBuf::from(options.require("--candidates")?),
            stable_index: PathBuf::from(options.require("--candidate-index")?),
            bin_candidates: PathBuf::from(options.require("--bin-candidates")?),
            bin_index: PathBuf::from(options.require("--bin-candidate-index")?),
        };
        options.finish()?;
        let outputs = [
            request.stable_candidates.as_path(),
            request.stable_index.as_path(),
            request.bin_candidates.as_path(),
            request.bin_index.as_path(),
        ];
        for (index, output) in outputs.iter().enumerate() {
            if *output == request.source.path() {
                bail!("the output {} is an input", output.display());
            }
            if outputs[..index].contains(output) {
                bail!("the output {} is named twice", output.display());
            }
        }
        return Ok(Mode::Home(request));
    }
    if let Some(overlay) = options.take("--overlay")? {
        let overlay = PathBuf::from(overlay);
        let input = match (options.take("--library")?, options.take("--candidates")?) {
            (Some(library), None) => overlay::Input::Library(PathBuf::from(library)),
            (None, Some(candidates)) => overlay::Input::Candidates(PathBuf::from(candidates)),
            _ => bail!("--overlay needs one input: --library or --candidates"),
        };
        let signing = Signing {
            client: PathBuf::from(options.require("--sign-client")?),
            options: PathBuf::from(options.require("--sign-options")?),
            credentials: PathBuf::from(options.require("--sign-credentials")?),
            signed_files: PathBuf::from(options.require("--signed-files")?),
        };
        options.finish()?;
        let inputs = [input.path(), &signing.client, &signing.options, &signing.credentials];
        for output in [&overlay, &signing.signed_files] {
            if inputs.contains(&output.as_path()) {
                bail!("the output {} is an input", output.display());
            }
        }
        if overlay == signing.signed_files {
            bail!("the output {} is named twice", overlay.display());
        }
        return Ok(Mode::Overlay(OverlayRequest { input, overlay, signing }));
    }
    let library = PathBuf::from(options.require("--library")?);
    let native_lib = options.require("--native-lib")?;
    let platform = options.require("--platform")?;
    let tree = options.take("--tree")?.map(PathBuf::from);
    let metadata_file = options.take("--metadata-file")?.map(PathBuf::from);
    let archive = options.take("--archive")?.map(PathBuf::from);
    let skipped_file = options.take("--skipped-file")?.map(PathBuf::from);
    let signing = match (
        options.take("--sign-client")?,
        options.take("--sign-options")?,
        options.take("--sign-credentials")?,
        options.take("--signed-files")?,
    ) {
        (Some(client), Some(options), Some(credentials), Some(signed_files)) => Some(Signing {
            client: PathBuf::from(client),
            options: PathBuf::from(options),
            credentials: PathBuf::from(credentials),
            signed_files: PathBuf::from(signed_files),
        }),
        (None, None, None, None) => None,
        _ => bail!("--sign-client, --sign-options, --sign-credentials and --signed-files are required together"),
    };
    options.finish()?;
    let target = if platform == "all" {
        Target::All
    } else {
        Target::Platform(Platform::parse(&platform).context("--platform")?)
    };
    let tree = match (tree, metadata_file) {
        (Some(tree), Some(metadata_file)) => Some((tree, metadata_file)),
        (None, None) => None,
        _ => bail!("--tree and --metadata-file are required together"),
    };
    if tree.is_none() && archive.is_none() {
        bail!("at least one output is required: --tree with --metadata-file, or --archive");
    }
    let outputs = [
        tree.as_ref().map(|(dir, _)| dir.as_path()),
        tree.as_ref().map(|(_, metadata)| metadata.as_path()),
        archive.as_deref(),
        signing.as_ref().map(|signing| signing.signed_files.as_path()),
    ];
    let mut inputs = vec![library.as_path()];
    inputs.extend(skipped_file.as_deref());
    if let Some(signing) = &signing {
        inputs.extend([signing.client.as_path(), signing.options.as_path(), signing.credentials.as_path()]);
    }
    for (index, output) in outputs.iter().enumerate() {
        let Some(output) = output else { continue };
        if inputs.contains(output) {
            bail!("the output {} is an input", output.display());
        }
        if outputs[..index].contains(&Some(*output)) {
            bail!("the output {} is named twice", output.display());
        }
    }
    Ok(Mode::Write(Box::new(Request {
        library,
        native_lib,
        target,
        tree,
        archive,
        skipped_file,
        signing,
    })))
}

fn execute(request: &Request) -> anyhow::Result<()> {
    let library = &request.library;
    let file_name = library
        .file_name()
        .map_or_else(String::new, |name| name.to_string_lossy().into_owned());
    let lib_name = nativelib::lib_name_from_file(&file_name);
    if lib_name != request.native_lib {
        bail!(
            "{}: the jar is of the library {lib_name:?}, not of the native library {:?}",
            library.display(),
            request.native_lib
        );
    }
    let jar = Jar::open(library)?;
    if let Some(rules) = &request.skipped_file {
        skipped::check(&jar, library, rules)?;
    }
    let entries = jarpack::native_entries(&jar);
    if entries.is_empty() {
        bail!("{} holds no native entry", library.display());
    }
    let names: Vec<&str> = entries.iter().map(|entry| entry.name).collect();
    let by_name: HashMap<&str, Entry<'_>> = entries.iter().map(|entry| (entry.name, *entry)).collect();
    let files = jarpack::plan(&request.native_lib, &names, request.target).with_context(|| library.display().to_string())?;
    let mut planned = Vec::with_capacity(files.len());
    for file in files {
        let entry: &Entry<'_> = &by_name[file.entry_name.as_str()];
        let data = jar.data(entry).with_context(|| library.display().to_string())?;
        planned.push(PlannedFile { file, data });
    }
    let signed = match &request.signing {
        Some(signing) => Some((signing, signing::sign(&mut planned, signing)?)),
        None => None,
    };
    if let Some((dir, metadata_file)) = &request.tree {
        tree::write(&planned, dir, metadata_file)?;
    }
    if let Some(archive) = &request.archive {
        archive::write(&planned, archive)?;
    }
    if let Some((signing, paths)) = signed {
        let list: String = paths.iter().map(|path| format!("{path}\n")).collect();
        fs::write(&signing.signed_files, list).with_context(|| signing.signed_files.display().to_string())?;
    }
    Ok(())
}

#[cfg(test)]
mod test_support;
#[cfg(test)]
mod tests;
