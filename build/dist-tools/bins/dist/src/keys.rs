// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The cross-host key gate: two compact execution logs of one build on two hosts, compared spawn by spawn.
//!
//! A log is the file of `--execution_log_compact_file`: a zstd stream of length-delimited `ExecLogEntry` messages of
//! Bazel's `src/main/protobuf/spawn.proto`. The reader decodes only the fields that the gate uses, by field number, and
//! skips the other fields.

use std::collections::{BTreeMap, HashMap};
use std::fmt::Write as _;
use std::fs::{self, File};
use std::io::{BufReader, ErrorKind, Read};
use std::path::Path;

use anyhow::{Context, Result, anyhow, bail};

/// The scrubbing config of both roots, relative to the repository root in an ultimate checkout.
pub(crate) const SCRUBBING_CONFIG: &str = "community/build/bazel_scrubbing.cfg";
/// The scrubbing config relative to the repository root in a community-only checkout.
const COMMUNITY_SCRUBBING_CONFIG: &str = "build/bazel_scrubbing.cfg";

/// A mnemonic of the distribution rule of [`SCRUBBING_CONFIG`]. The gate compares the mnemonics of that rule by default.
const DIST_RULE_MNEMONIC: &str = "PackPluginJar";

/// The examples that the report prints for each class of a mnemonic.
const EXAMPLES: usize = 3;

/// One spawn of a log, with the fields that the gate compares.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub(crate) struct Spawn {
    pub(crate) mnemonic: String,
    pub(crate) args: Vec<String>,
    /// The hash of the action digest: the remote cache key, after the scrubbing. Empty for a spawn that has none.
    pub(crate) key: String,
    /// The path and the content digest of each output, sorted by path. A directory digest joins the digests of its files.
    pub(crate) outputs: Vec<(String, String)>,
}

/// How the spawns of one mnemonic compare.
#[derive(Debug, Default, PartialEq, Eq)]
pub(crate) struct MnemonicReport {
    pub(crate) equal: usize,
    /// The key and the command line differ: the action is host-specific, such as a launch file of the host platform.
    pub(crate) host_specific: usize,
    pub(crate) only_first: usize,
    pub(crate) only_second: usize,
    /// The key is equal, but an output differs. A cache would give one host the output of the other.
    pub(crate) equal_key_other_output: Vec<String>,
    /// The command lines are equal, but the key differs. An input or the environment depends on the host.
    pub(crate) other_key_same_command: Vec<String>,
    /// A spawn without a key on one side.
    pub(crate) no_key: Vec<String>,
}

impl MnemonicReport {
    pub(crate) const fn failures(&self) -> usize {
        self.equal_key_other_output.len() + self.other_key_same_command.len() + self.no_key.len()
    }
}

/// Compares the spawns of the mnemonics in two logs, and prints a table. Returns the exit code 1 on a failure.
///
/// A spawn of one log matches the spawn of the other log with the same mnemonic and the same first output path. An
/// empty `mnemonics` takes the mnemonics of the distribution rule of the scrubbing config under `root`.
pub(crate) fn keys(root: &Path, first: &Path, second: &Path, mnemonics: Vec<String>) -> Result<u8> {
    let mnemonics = if mnemonics.is_empty() {
        let config_path = [SCRUBBING_CONFIG, COMMUNITY_SCRUBBING_CONFIG]
            .into_iter()
            .map(|relative| root.join(relative))
            .find(|path| path.is_file())
            .unwrap_or_else(|| root.join(SCRUBBING_CONFIG));
        scrubbed_mnemonics(&fs::read_to_string(&config_path).with_context(|| config_path.display().to_string())?)?
    } else {
        mnemonics
    };
    let first_spawns = read_log(first)?;
    let second_spawns = read_log(second)?;
    let reports = compare(&first_spawns, &second_spawns, &mnemonics);
    print!("{}", render(&reports));
    Ok(u8::from(reports.values().any(|report| report.failures() > 0)))
}

/// Returns the mnemonics of the distribution rule of a scrubbing config: the `mnemonic` regex `^(A|B|...)$` that names
/// [`DIST_RULE_MNEMONIC`].
pub(crate) fn scrubbed_mnemonics(config: &str) -> Result<Vec<String>> {
    for line in config.lines() {
        let Some(regex) = line
            .trim()
            .strip_prefix("mnemonic: \"^(")
            .and_then(|rest| rest.strip_suffix(")$\""))
        else {
            continue;
        };
        let names: Vec<String> = regex.split('|').map(str::to_owned).collect();
        if names.iter().any(|name| name == DIST_RULE_MNEMONIC) {
            return Ok(names);
        }
    }
    bail!("no `mnemonic: \"^(...)$\"` line of {SCRUBBING_CONFIG} names {DIST_RULE_MNEMONIC}")
}

pub(crate) fn compare(first: &[Spawn], second: &[Spawn], mnemonics: &[String]) -> BTreeMap<String, MnemonicReport> {
    let index = |spawns: &[Spawn]| -> BTreeMap<(String, String), Spawn> {
        spawns
            .iter()
            .filter(|spawn| mnemonics.contains(&spawn.mnemonic))
            .map(|spawn| {
                let output = spawn.outputs.first().map_or_default(|(path, _)| path.clone());
                ((spawn.mnemonic.clone(), output), spawn.clone())
            })
            .collect()
    };
    let first = index(first);
    let second = index(second);
    let mut reports: BTreeMap<String, MnemonicReport> = mnemonics
        .iter()
        .filter(|mnemonic| first.keys().chain(second.keys()).any(|(name, _)| name == *mnemonic))
        .map(|mnemonic| (mnemonic.clone(), MnemonicReport::default()))
        .collect();
    for (id, a) in &first {
        let report = reports.get_mut(&id.0).expect("a report per mnemonic of the logs");
        let output = id.1.clone();
        let Some(b) = second.get(id) else {
            report.only_first += 1;
            continue;
        };
        if a.key.is_empty() || b.key.is_empty() {
            report.no_key.push(output);
        } else if a.key == b.key {
            if a.outputs == b.outputs {
                report.equal += 1;
            } else {
                report.equal_key_other_output.push(output);
            }
        } else if a.args == b.args {
            report.other_key_same_command.push(output);
        } else {
            report.host_specific += 1;
        }
    }
    for id in second.keys().filter(|id| !first.contains_key(*id)) {
        reports.get_mut(&id.0).expect("a report per mnemonic of the logs").only_second += 1;
    }
    for report in reports.values_mut() {
        report.equal_key_other_output.sort();
        report.other_key_same_command.sort();
        report.no_key.sort();
    }
    reports
}

pub(crate) fn render(reports: &BTreeMap<String, MnemonicReport>) -> String {
    let mut text = String::from("mnemonic | equal | host-specific | only first | only second | failures\n");
    for (mnemonic, report) in reports {
        let _ = writeln!(
            text,
            "{mnemonic} | {} | {} | {} | {} | {}",
            report.equal,
            report.host_specific,
            report.only_first,
            report.only_second,
            report.failures()
        );
    }
    for (mnemonic, report) in reports {
        for (class, outputs) in [
            ("an equal key gives another output", &report.equal_key_other_output),
            ("an equal command line gives another key", &report.other_key_same_command),
            ("a spawn has no key", &report.no_key),
        ] {
            if outputs.is_empty() {
                continue;
            }
            let _ = writeln!(text, "{mnemonic}: {class} in {} spawn(s), such as:", outputs.len());
            for output in outputs.iter().take(EXAMPLES) {
                let _ = writeln!(text, "  {output}");
            }
        }
    }
    text
}

/// Reads the spawns of a compact execution log.
pub(crate) fn read_log(path: &Path) -> Result<Vec<Spawn>> {
    let file = File::open(path).with_context(|| path.display().to_string())?;
    let mut input = BufReader::new(file);
    let mut decoder = ruzstd::decoding::StreamingDecoder::new(&mut input).map_err(|error| anyhow!("{}: {error}", path.display()))?;
    read_entries(&mut decoder).with_context(|| path.display().to_string())
}

/// Reads the length-delimited `ExecLogEntry` messages of a decompressed log.
pub(crate) fn read_entries(input: &mut dyn Read) -> Result<Vec<Spawn>> {
    let mut outputs: HashMap<u64, (String, String)> = HashMap::new();
    let mut spawns = Vec::new();
    let mut entry = Vec::new();
    while let Some(length) = read_length(input)? {
        entry.resize(usize::try_from(length)?, 0);
        input.read_exact(&mut entry).context("a truncated entry")?;
        let mut id = 0;
        for field in Fields::new(&entry) {
            match field? {
                (1, Value::Varint(value)) => id = value,
                // `File`: the path in field 1 and the `Digest` in field 2.
                (3, Value::Bytes(file)) => {
                    outputs.insert(id, read_file(file)?);
                }
                // `Directory`: the path in field 1 and each `File` in field 2.
                (4, Value::Bytes(directory)) => {
                    outputs.insert(id, read_directory(directory)?);
                }
                (7, Value::Bytes(spawn)) => spawns.push(read_spawn(spawn, &outputs)?),
                _ => {}
            }
        }
    }
    Ok(spawns)
}

fn read_spawn(message: &[u8], entries: &HashMap<u64, (String, String)>) -> Result<Spawn> {
    let mut spawn = Spawn::default();
    for field in Fields::new(message) {
        match field? {
            (1, Value::Bytes(arg)) => spawn.args.push(text(arg)?),
            // `Output`: the entry ID in field 5, or a path that names no output in field 4.
            (6, Value::Bytes(output)) => {
                for field in Fields::new(output) {
                    match field? {
                        (5, Value::Varint(id)) => {
                            let entry = entries
                                .get(&id)
                                .ok_or_else(|| anyhow!("a spawn names the entry {id}, which no earlier entry is"))?;
                            spawn.outputs.push(entry.clone());
                        }
                        (4, Value::Bytes(path)) => spawn.outputs.push((text(path)?, String::new())),
                        _ => {}
                    }
                }
            }
            (8, Value::Bytes(mnemonic)) => spawn.mnemonic = text(mnemonic)?,
            (16, Value::Bytes(digest)) => spawn.key = digest_hash(digest)?,
            _ => {}
        }
    }
    spawn.outputs.sort();
    Ok(spawn)
}

fn read_file(message: &[u8]) -> Result<(String, String)> {
    let mut path = String::new();
    let mut digest = String::new();
    for field in Fields::new(message) {
        match field? {
            (1, Value::Bytes(value)) => path = text(value)?,
            (2, Value::Bytes(value)) => digest = digest_hash(value)?,
            _ => {}
        }
    }
    Ok((path, digest))
}

fn read_directory(message: &[u8]) -> Result<(String, String)> {
    let mut path = String::new();
    let mut files = Vec::new();
    for field in Fields::new(message) {
        match field? {
            (1, Value::Bytes(value)) => path = text(value)?,
            (2, Value::Bytes(value)) => files.push(read_file(value)?),
            _ => {}
        }
    }
    files.sort();
    let digest = files
        .iter()
        .map(|(file, digest)| format!("{file}:{digest}"))
        .collect::<Vec<_>>()
        .join(",");
    Ok((path, digest))
}

fn digest_hash(message: &[u8]) -> Result<String> {
    for field in Fields::new(message) {
        if let (1, Value::Bytes(hash)) = field? {
            return text(hash);
        }
    }
    Ok(String::new())
}

fn text(bytes: &[u8]) -> Result<String> {
    String::from_utf8(bytes.to_vec()).map_err(|error| anyhow!("a string field is not UTF-8: {error}"))
}

/// Reads the length of the next entry, or `None` at the end of the stream.
fn read_length(input: &mut dyn Read) -> Result<Option<u64>> {
    let mut value = 0u64;
    for shift in (0..64).step_by(7) {
        let mut byte = [0u8];
        match input.read_exact(&mut byte) {
            Ok(()) => {}
            Err(error) if error.kind() == ErrorKind::UnexpectedEof && shift == 0 => return Ok(None),
            Err(error) => return Err(error).context("a truncated entry length"),
        }
        value |= u64::from(byte[0] & 0x7F) << shift;
        if byte[0] < 0x80 {
            return Ok(Some(value));
        }
    }
    bail!("an entry length longer than 10 bytes")
}

/// The value of one protobuf field.
#[derive(Debug, PartialEq, Eq)]
pub(crate) enum Value<'a> {
    Varint(u64),
    Bytes(&'a [u8]),
    Fixed,
}

/// The fields of one protobuf message, as the field number and the value.
pub(crate) struct Fields<'a> {
    data: &'a [u8],
    position: usize,
}

impl<'a> Fields<'a> {
    pub(crate) const fn new(data: &'a [u8]) -> Self {
        Self { data, position: 0 }
    }

    fn varint(&mut self) -> Result<u64> {
        let mut value = 0u64;
        for shift in (0..64).step_by(7) {
            let byte = *self.data.get(self.position).ok_or_else(|| anyhow!("a truncated varint"))?;
            self.position += 1;
            value |= u64::from(byte & 0x7F) << shift;
            if byte < 0x80 {
                return Ok(value);
            }
        }
        bail!("a varint longer than 10 bytes")
    }

    fn take(&mut self, length: usize) -> Result<&'a [u8]> {
        let end = self.position.checked_add(length).filter(|end| *end <= self.data.len());
        let end = end.ok_or_else(|| anyhow!("a field of {length} bytes past the end of its message"))?;
        let bytes = &self.data[self.position..end];
        self.position = end;
        Ok(bytes)
    }

    fn field(&mut self) -> Result<(u64, Value<'a>)> {
        let tag = self.varint()?;
        let value = match tag & 7 {
            0 => Value::Varint(self.varint()?),
            1 => {
                self.take(8)?;
                Value::Fixed
            }
            2 => {
                let length = usize::try_from(self.varint()?)?;
                Value::Bytes(self.take(length)?)
            }
            5 => {
                self.take(4)?;
                Value::Fixed
            }
            wire => bail!("the wire type {wire} of the field {}", tag >> 3),
        };
        Ok((tag >> 3, value))
    }
}

impl<'a> Iterator for Fields<'a> {
    type Item = Result<(u64, Value<'a>)>;

    fn next(&mut self) -> Option<Self::Item> {
        if self.position >= self.data.len() {
            return None;
        }
        let field = self.field();
        if field.is_err() {
            self.position = self.data.len();
        }
        Some(field)
    }
}

#[cfg(test)]
mod tests;
