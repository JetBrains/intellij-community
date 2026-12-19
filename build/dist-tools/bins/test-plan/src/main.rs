// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `test-plan` writes the test plan of a test target from its jars:
//!
//! ```text
//! test-plan --output=<file> --shards=<count> --jar=<runfiles path>=<file>... [--empty-jar=<runfiles path>]...
//!           [--class-weights=<file>] [--weights=<file>]
//! ```
//!
//! The crate `test_plan` states the plan text and the rules. A `--jar` gives the runfiles path that the header names and
//! the file to read. `--empty-jar` names a jar that has no class, such as the jar that `java_test` writes for a test
//! without sources: the plan names it in its header and does not read it. `--class-weights` names the class weights file
//! of the target, which `test_plan::ClassWeights` states. `--weights` also writes the weight and the shard of each unit,
//! for a person who checks the split.

use std::collections::HashMap;
use std::ffi::OsString;
use std::fs::{self, File};
use std::io::{BufReader, Read as _, Write};
use std::path::Path;
use std::process::ExitCode;

use anyhow::{Context as _, Result, bail};
use test_plan::{ClassFile, ClassWeights, Plan, is_class_entry};

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool and returns the exit code: 1 for every error, after the message on `errors`.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    cli::exit_code(errors, write_plan(args), 1)
}

fn write_plan(args: impl IntoIterator<Item = OsString>) -> Result<()> {
    let mut options = cli::parse(args)?;
    let output = options.require("--output")?;
    let shards = options.require("--shards")?;
    let jars = options.take_all("--jar")?;
    let empty_jars = options.take_all("--empty-jar")?;
    let class_weights = options.take("--class-weights")?;
    let weights = options.take("--weights")?;
    options.finish()?;
    let Ok(shards) = shards.parse::<u32>() else {
        bail!("--shards takes a count, but got {shards:?}");
    };
    if jars.is_empty() {
        bail!("--jar is required");
    }

    let mut names = empty_jars;
    let mut classes = Vec::new();
    let mut jar_of_class: HashMap<String, String> = HashMap::new();
    for jar in &jars {
        let Some((name, file)) = jar.split_once('=').filter(|(name, file)| !name.is_empty() && !file.is_empty()) else {
            bail!("--jar takes <runfiles path>=<file>, but got {jar:?}");
        };
        names.push(name.to_owned());
        let start = classes.len();
        read_jar(Path::new(file), &mut classes).with_context(|| format!("cannot read the jar {file}"))?;
        for class in &classes[start..] {
            // the JVM loads the copy of the first jar of the classpath, and nothing proves that the order of `--jar` is that one
            if let Some(other) = jar_of_class.insert(class.name.clone(), name.to_owned()) {
                bail!(
                    "the jars {other} and {name} both hold the class {}, so the plan cannot tell which copy runs",
                    class.name
                );
            }
        }
    }

    let class_weights = match class_weights {
        Some(path) => {
            let text = fs::read_to_string(&path).with_context(|| format!("cannot read {path}"))?;
            ClassWeights::parse(&text, &path)?
        }
        None => ClassWeights::default(),
    };
    let plan = Plan::new(shards, names, classes, &class_weights)?;
    fs::write(&output, plan.text()).with_context(|| format!("cannot write {output}"))?;
    if let Some(weights) = weights {
        fs::write(&weights, plan.weights_text()).with_context(|| format!("cannot write {weights}"))?;
    }
    Ok(())
}

/// Adds the class files of the jar `path` to `classes`, in the order of the entries.
fn read_jar(path: &Path, classes: &mut Vec<ClassFile>) -> Result<()> {
    let mut archive = zip::ZipArchive::new(BufReader::new(File::open(path)?))?;
    let mut bytes = Vec::new();
    for index in 0..archive.len() {
        let mut entry = archive.by_index(index)?;
        if entry.is_dir() {
            continue;
        }
        let name = entry.name()?;
        if !is_class_entry(&name) {
            continue;
        }
        let name = name.into_owned();
        bytes.clear();
        entry
            .read_to_end(&mut bytes)
            .with_context(|| format!("cannot read the entry {name}"))?;
        classes.push(ClassFile::read(&bytes).with_context(|| format!("cannot read the class file {name}"))?);
    }
    Ok(())
}

#[cfg(test)]
mod tests;
