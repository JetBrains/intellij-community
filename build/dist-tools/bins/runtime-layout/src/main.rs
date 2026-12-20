// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! `runtime-layout` writes the layout file that the runtime module repository generator reads. The file is the
//! `RuntimeModuleRepositoryLayout` of `RuntimeModuleRepositoryMain`. It lists the files of each plugin of a
//! distribution, in the order in which `JarPackager` reports them.
//!
//! Each producer of plugin jars states what its jars merge in a part file, and the runtime module facts of its modules
//! in a facts file. The assembly joins the parts, gives each library container its runtime module, folds a library into
//! the module that alone depends on it, and derives the order of the entries. It also writes the module facts of the
//! layout to `--selected-facts`, see `facts` and `libraries`:
//!
//! ```text
//! runtime-layout --part=<file>... [--frontend-only-part=<file>...] --facts=<file>... --output=<file> \
//!   --selected-facts=<file>
//! ```

mod assemble;
mod descriptor;
mod facts;
mod libraries;
mod part;

use std::ffi::OsString;
use std::io::Write;
use std::path::Path;
use std::process::ExitCode;

use anyhow::bail;

use crate::assemble::{AssembledPart, assemble};
use crate::part::{PLUGIN_ORDER, read_part, write_json};

fn main() -> ExitCode {
    cli::main(run)
}

/// Runs the tool and returns the exit code: 1 for every error. A run that succeeds writes nothing.
fn run(args: impl IntoIterator<Item = OsString>, errors: &mut dyn Write) -> u8 {
    let args: Vec<OsString> = args.into_iter().collect();
    let result = run_assemble(args);
    cli::exit_code(errors, result, 1)
}

fn run_assemble(args: Vec<OsString>) -> anyhow::Result<()> {
    let mut options = cli::parse(args)?;
    let part_files = values(&mut options, "--part")?;
    let frontend_only_files = values(&mut options, "--frontend-only-part")?;
    let facts_files = values(&mut options, "--facts")?;
    let output = options.require("--output")?;
    let selected_facts = options.require("--selected-facts")?;
    options.finish()?;
    if part_files.is_empty() {
        bail!("--part is required");
    }
    let facts = facts::read_facts(&facts_files)?;
    let mut parts = Vec::with_capacity(part_files.len() + frontend_only_files.len());
    for (files, frontend_only) in [(part_files.as_slice(), false), (frontend_only_files.as_slice(), true)] {
        for file in files {
            let part = read_part(Path::new(file))?;
            let mut assembled = AssembledPart {
                frontend_only,
                ..AssembledPart::default()
            };
            if part.order == PLUGIN_ORDER {
                assembled.content = descriptor::read_content_order(Path::new(&part.descriptor))?;
            }
            assembled.part = part;
            parts.push(assembled);
        }
    }
    let assembly = assemble(&parts, &facts)?;
    write_json(Path::new(&output), &assembly.layout, true)?;
    write_json(
        Path::new(&selected_facts),
        &facts::select_facts(&facts, &assembly.layout, &assembly.folded)?,
        true,
    )?;
    Ok(())
}

/// Takes every value of a list option. A value must not be empty, because each one names a file or a module.
fn values(options: &mut cli::Options, name: &str) -> anyhow::Result<Vec<String>> {
    let values = options.take_all(name)?;
    if values.iter().any(String::is_empty) {
        bail!("{name} must not be empty");
    }
    Ok(values)
}

#[cfg(test)]
mod tests;
