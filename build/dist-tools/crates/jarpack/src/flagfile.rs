// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use std::fs;
use std::path::{self, Path, PathBuf};

use anyhow::{Context as _, Result, anyhow, bail};

use crate::merge::{EntryRule, LibraryOverlay, MergeSpec, Source};
use crate::natives::NativeSpec;

/// A parsed flag file: the jar to pack, and the span file of the run.
#[derive(Clone, Debug, Default)]
pub struct FlagFile {
    /// The jar of the `output=` line.
    pub spec: MergeSpec,
    /// The `trace-file=` destination, the span file of the run. Nothing about packing reads it. It comes in the flag
    /// file because a packing action passes no other argument.
    pub trace_file: Option<PathBuf>,
    /// The merge of a main jar, or `None`. See [`MainJarMerge`].
    pub main_jar: Option<MainJarMerge>,
}

/// The content modules that a main jar can merge. The layout file of the plugin selects them when the packer runs.
///
/// `main-jar-layout=` turns the merge on. Each `merge-candidate=<module>=<path>` line names the module output jar of a
/// content module that the main jar can merge. The packer reads the layout, and it appends a `module=` source for each
/// content module that the layout places in the main jar, in the order of the layout. `unused-inputs-list=` receives
/// the candidates that the layout does not merge, so that Bazel can drop them from the key of the action.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct MainJarMerge {
    /// The layout file of the plugin.
    pub layout: PathBuf,
    /// The candidates in recipe order.
    pub candidates: Vec<MergeCandidate>,
    /// The `unused_inputs_list` file of the action, or `None`.
    pub unused_inputs_list: Option<PathBuf>,
}

/// One `merge-candidate=` line.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MergeCandidate {
    /// The content module name.
    pub module: String,
    /// The resolved path of the module output jar.
    pub path: PathBuf,
    /// The path as the recipe writes it. The unused inputs list states this text, because Bazel compares it with the
    /// exec path of an input.
    pub recipe_path: String,
}

/// Reads the argument grammar of the packer: one `output=` line, then the `module=`, `library=` and `file=` lines that
/// the jar is built from.
///
/// A jar can merge thousands of inputs, which do not fit a command line, so the recipe is a flag file. One action packs
/// one jar, so the parser refuses a second `output=` line. The order of the source lines is the precedence that the
/// merge uses for duplicates. A relative path is resolved against `base_dir`.
///
/// `trace-file=` is here and not on the command line, because a packing action passes one argument, `--flagfile=`.
///
/// `native-lib=` reserves the native entries of the library. See [`NativeSpec`]. The native files tool writes the files
/// of a platform, so the packer takes no tree and no platform.
///
/// `rename=<rule>=<entry>=<target>` and `skip=<rule>=<entry>` follow a `library=` line or another such line, and add
/// an [`EntryRule`] to that library source. The cut is at each `=`, so no part holds one. A `skip=` entry that ends
/// with `/` skips each entry under that directory.
///
/// `overlay=<path>` follows a `library=` line or a rule line of it, and states the [`LibraryOverlay`] of that library
/// source.
///
/// `main-jar-layout=`, `merge-candidate=` and `unused-inputs-list=` state a [`MainJarMerge`].
///
/// The parser takes only the forms that the Starlark rules and the recipe replay write:
///
/// - `keep-manifest=`, `merge-entities=` and `reject-native-entries=` take only `true`. A producer omits a false flag.
///   `keep-manifest=true` keeps the manifest of a library source. A module output keeps its manifest without it.
/// - A path has no `.` and no `..` component, so the parser compares the paths as they are written. See
///   [`resolve_path`].
///
/// The flag file must be UTF-8, because no Bazel path needs other bytes.
pub fn parse_flag_file(path: &Path, base_dir: &Path) -> Result<FlagFile> {
    let content = fs::read(path).with_context(|| path.display().to_string())?;
    let content = String::from_utf8(content).map_err(|error| anyhow!("{}: the flag file is not valid UTF-8: {error}", path.display()))?;
    let resolve = |value: &str| resolve_path(value, base_dir);

    let mut trace_file: Option<PathBuf> = None;
    let mut current: Option<MergeSpec> = None;
    let mut native_lib: Option<String> = None;
    let mut main_jar = MainJarLines::default();
    // The index of the library source that a rule line applies to. Every line but a rule line clears it.
    let mut rule_source: Option<usize> = None;

    for line in content.split('\n') {
        let line = line.trim_end_matches('\r');
        if line.trim().is_empty() {
            continue;
        }
        let Some((option, value)) = line.split_once('=') else {
            bail!("expected `option=value`, got {line:?}");
        };
        if option == "output" {
            if current.is_some() {
                bail!("a second `output=` line {value:?}: a recipe packs one jar");
            }
            current = Some(MergeSpec {
                output: resolve(value)?,
                ..MergeSpec::default()
            });
            continue;
        }
        let Some(spec) = current.as_mut() else {
            bail!("`{line}` before any `output=`");
        };
        if option == "overlay" {
            let Some(source) = rule_source else {
                bail!("`overlay=` must follow a `library=` line, got {line:?}");
            };
            if value.is_empty() {
                bail!("`overlay=` states an empty path in {line:?}");
            }
            spec.library_overlays.push(LibraryOverlay {
                source,
                path: resolve(value)?,
            });
            continue;
        }
        if option == "rename" || option == "skip" {
            let Some(source) = rule_source else {
                bail!("`{option}=` must follow a `library=` line, got {line:?}");
            };
            spec.entry_rules.push(parse_entry_rule(option, value, source, line)?);
            continue;
        }
        rule_source = None;
        match option {
            "keep-manifest" => spec.keep_manifest = parse_true(option, value)?,
            "merge-entities" => spec.merge_entities = parse_true(option, value)?,
            "trace-file" => {
                if value.is_empty() || trace_file.is_some() {
                    bail!("expected one nonempty `trace-file=`");
                }
                trace_file = Some(resolve(value)?);
            }
            "metadata-file" => {
                if value.is_empty() || spec.metadata_file.is_some() {
                    bail!("expected one nonempty `metadata-file=` per output");
                }
                spec.metadata_file = Some(resolve(value)?);
            }
            "reject-native-entries" => spec.reject_native_entries = parse_true(option, value)?,
            "native-lib" => {
                if value.is_empty() || native_lib.is_some() {
                    bail!("expected one nonempty `native-lib=` per output");
                }
                native_lib = Some(value.to_owned());
            }
            "module" => spec.sources.push(Source::module(resolve(value)?)),
            "library" => {
                spec.sources.push(Source::library(resolve(value)?));
                rule_source = Some(spec.sources.len() - 1);
            }
            "main-jar-layout" => main_jar.set_layout(resolve(value)?)?,
            "unused-inputs-list" => main_jar.set_unused_inputs_list(resolve(value)?)?,
            "merge-candidate" => {
                let Some((module, candidate)) = value
                    .split_once('=')
                    .filter(|(module, path)| !module.is_empty() && !path.is_empty())
                else {
                    bail!("expected `merge-candidate=<module>=<path>`, got {line:?}");
                };
                main_jar.candidates.push(MergeCandidate {
                    module: module.to_owned(),
                    path: resolve(candidate)?,
                    recipe_path: candidate.to_owned(),
                });
            }
            "file" | "patch" => {
                // `file=<entry name>=<path>`, cut at the first `=`. So the entry name has no `=` and the path can have
                // one. A jar entry name has none, and a `bazel-out` path can have one.
                let Some((name, file_path)) = value.split_once('=') else {
                    bail!("expected `file=<entry name>=<path>`, got {line:?}");
                };
                if name.is_empty() || file_path.is_empty() {
                    bail!("`file=` states an empty entry name or path in {line:?}");
                }
                let file_path = resolve(file_path)?;
                spec.sources.push(if option == "patch" {
                    Source::patch(name, file_path)
                } else {
                    Source::file(name, file_path)
                });
            }
            _ => bail!("unknown option {option:?} in {line:?}"),
        }
    }
    let Some(mut spec) = current else {
        bail!("{}: the flag file has no `output=` line", path.display());
    };
    spec.native = native_lib.map(|lib_name| NativeSpec { lib_name });
    let main_jar = main_jar.merge().with_context(|| spec.output.display().to_string())?;
    check_destinations(&spec, trace_file.as_deref(), main_jar.as_ref())?;
    Ok(FlagFile {
        spec,
        trace_file,
        main_jar,
    })
}

/// Reads `rename=<rule>=<entry>=<target>` or `skip=<rule>=<entry>` of the library source `source`.
fn parse_entry_rule(option: &str, value: &str, source: usize, line: &str) -> Result<EntryRule> {
    let parts: Vec<&str> = value.split('=').collect();
    let (id, entry, target) = match (option, parts.as_slice()) {
        ("rename", [id, entry, target]) => (*id, *entry, Some((*target).to_owned())),
        ("skip", [id, entry]) => (*id, *entry, None),
        _ => bail!("expected `rename=<rule>=<entry>=<target>` or `skip=<rule>=<entry>`, got {line:?}"),
    };
    if id.is_empty() || entry.is_empty() || target.as_ref().is_some_and(String::is_empty) {
        bail!("`{option}=` states an empty part in {line:?}");
    }
    Ok(EntryRule {
        id: id.to_owned(),
        source,
        entry: entry.to_owned(),
        target,
    })
}

/// The main-jar lines of the recipe.
#[derive(Default)]
struct MainJarLines {
    layout: Option<PathBuf>,
    candidates: Vec<MergeCandidate>,
    unused_inputs_list: Option<PathBuf>,
}

impl MainJarLines {
    fn set_layout(&mut self, path: PathBuf) -> Result<()> {
        if self.layout.replace(path).is_some() {
            bail!("expected one `main-jar-layout=` per output");
        }
        Ok(())
    }

    fn set_unused_inputs_list(&mut self, path: PathBuf) -> Result<()> {
        if self.unused_inputs_list.replace(path).is_some() {
            bail!("expected one `unused-inputs-list=` per output");
        }
        Ok(())
    }

    /// The [`MainJarMerge`] of the recipe, or `None` for a recipe with none of the three lines. A candidate or an unused
    /// inputs list without a layout says nothing that the packer can act on, so the parser refuses it, and so a
    /// candidate named twice.
    fn merge(self) -> Result<Option<MainJarMerge>> {
        let Some(layout) = self.layout else {
            if !self.candidates.is_empty() || self.unused_inputs_list.is_some() {
                bail!("`merge-candidate=` and `unused-inputs-list=` require `main-jar-layout=`");
            }
            return Ok(None);
        };
        for (index, candidate) in self.candidates.iter().enumerate() {
            if self.candidates[..index].iter().any(|other| other.module == candidate.module) {
                bail!("the merge candidate {} is named twice", candidate.module);
            }
        }
        Ok(Some(MainJarMerge {
            layout,
            candidates: self.candidates,
            unused_inputs_list: self.unused_inputs_list,
        }))
    }
}

/// Resolves a path of a recipe against `base_dir`, and keeps an absolute path as it is. It refuses a path with a `.` or
/// a `..` component. Such a path has two spellings, and the recipe checks compare the paths as they are written.
pub fn resolve_path(value: &str, base_dir: &Path) -> Result<PathBuf> {
    if value
        .split(['/', path::MAIN_SEPARATOR])
        .any(|component| component == "." || component == "..")
    {
        bail!("the path {value:?} has a `.` or `..` component");
    }
    Ok(base_dir.join(value))
}

/// Refuses a recipe whose outputs collide with each other or with an input. The jar, the metadata file, the trace file
/// and the unused inputs list are four destinations, and no source may be one of them.
#[expect(
    clippy::unnecessary_debug_formatting,
    reason = "the Debug form quotes the path, and a refusal keeps its text"
)]
fn check_destinations(spec: &MergeSpec, trace: Option<&Path>, main_jar: Option<&MainJarMerge>) -> Result<()> {
    if spec.sources.is_empty() {
        bail!("no inputs for {:?}", spec.output);
    }
    if spec.native.is_some() && spec.reject_native_entries {
        bail!(
            "{}: `reject-native-entries=true` cannot be combined with the natives mode",
            spec.output.display()
        );
    }
    let destinations = [
        ("a jar output", Some(spec.output.as_path())),
        ("a metadata destination", spec.metadata_file.as_deref()),
        ("a trace destination", trace),
        (
            "an unused inputs destination",
            main_jar.and_then(|merge| merge.unused_inputs_list.as_deref()),
        ),
    ];
    let main_jar_inputs: Vec<&Path> = main_jar
        .into_iter()
        .flat_map(|merge| std::iter::once(merge.layout.as_path()).chain(merge.candidates.iter().map(|candidate| candidate.path.as_path())))
        .collect();
    for (index, (kind, path)) in destinations.iter().enumerate() {
        let Some(path) = path else { continue };
        if destinations[..index].iter().any(|(_, other)| other == &Some(*path)) {
            bail!("{kind} is another output of the recipe: {}", path.display());
        }
        if spec.sources.iter().any(|source| source.path() == Some(*path)) || main_jar_inputs.contains(path) {
            bail!("{kind} is an input: {}", path.display());
        }
    }
    if main_jar.is_some() && spec.native.is_some() {
        bail!(
            "{}: a main jar merge cannot be combined with the natives mode",
            spec.output.display()
        );
    }
    Ok(())
}

/// Reads a flag that a producer writes only as `true`. So a typo is an error, and not a silently false flag that
/// changes the bytes.
fn parse_true(option: &str, value: &str) -> Result<bool> {
    if value != "true" {
        bail!("expected `{option}=true`, got `{option}={value}`: a recipe omits a false flag");
    }
    Ok(true)
}

#[cfg(test)]
mod tests;
