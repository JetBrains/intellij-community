//! `bt --changed`: the test classes that reach the local change, by `accio tests --changed`.
//!
//! `--affected` asks `bazel query` which test targets read a changed path and runs each whole: the gate before a
//! commit. `--changed` asks accio which tests call a changed declaration and runs those classes alone, in the test
//! target of each: the edit loop. The answer of accio is structural and can be partial, and a change outside a
//! declaration is not analysed, so the gate stays `--affected`.
//!
//! accio names each test by its file and its declaration, `Class.method`, without the FQN of the class. One
//! `accio symbol` call for the class names gives the FQN of the class of each file. bt then resolves each FQN as
//! `bt <fqn>` does: the module of its file picks the test target, so a class that several test targets of one module
//! run goes to the main one.
//!
//! The edit loop runs no slow target: a target with a tag that the fast lane of an area excludes, or with the tag
//! `manual`, is skipped. A class that `bt <fqn>` refuses, such as one of a module that only `tests.cmd` runs, is left
//! out too, because one such class must not stop the run of the others. The caller reads both in a note.
//!
//! accio names an abstract test class and not its subclasses, and no runner finds a test in an abstract class. So its
//! subclasses, from `accio implementations`, take its place.

use refusal::Refusal;
use serde::{Deserialize, Serialize};

use crate::accio::{SymbolHit, accio_failed, parse_implementations};
use crate::affected_targets::{Change, read_change};
use crate::exit;
use crate::lanes::broad_run_excluded_tags;
use crate::regex;
use crate::runtime::{Runtime, read_text_or_none};
use crate::selector::{ResolutionInputs, SYMBOL_LIMIT, Selector, SelectorKind, resolve_selector};

/// The tests that accio lists at most. A test outside the list is a class that bt does not run.
const TEST_LIMIT: &str = "2000";

/// The seconds that the walk of accio may take.
const BUDGET: &str = "120";

/// The name of the flag, for its refusals.
pub const FLAG: &str = "--changed";

/// The test classes that reach the change.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ChangedTests {
    pub change: Change,
    /// The FQN of each class that the run takes: a class of a JVM test that reaches the change and that is neither
    /// skipped nor refused. In the order of accio, each once.
    pub classes: Vec<String>,
    /// The targets that the edit loop leaves out.
    pub skipped: Vec<SkippedTarget>,
    /// The classes that `bt <fqn>` refuses.
    pub refused: Vec<RefusedClass>,
    /// The tests of accio that are no JVM test, such as the Rust tests of a crate: the files, each once. bt does not
    /// run them through this flag.
    pub other: Vec<String>,
    /// The JVM test files whose class `accio symbol` does not name, each once.
    pub unresolved: Vec<String>,
    /// Why the list of accio is not complete, when it is not.
    pub partial: Option<String>,
}

/// A test target that the edit loop leaves out, and its classes that reach the change.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SkippedTarget {
    pub label: String,
    /// The tag that excludes the target.
    pub tag: String,
    pub classes: Vec<String>,
}

/// A class that reaches the change and that bt cannot run.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct RefusedClass {
    pub fqn: String,
    /// The refusal of `bt <fqn>`.
    pub reason: String,
}

impl ChangedTests {
    /// How many classes reach the change and are left out of the run.
    pub fn left_out(&self) -> usize {
        self.refused.len() + self.skipped_classes()
    }

    fn skipped_classes(&self) -> usize {
        self.skipped.iter().map(|target| target.classes.len()).sum()
    }

    /// What the run leaves out and what accio does not know, one line each.
    pub fn notes(&self) -> Vec<String> {
        let mut notes = Vec::new();
        if !self.skipped.is_empty() {
            let targets = self
                .skipped
                .iter()
                .map(|target| format!("{} ({}, {} class(es))", target.label, target.tag, target.classes.len()));
            notes.push(format!(
                "{FLAG} leaves out {} class(es) of slow or manual targets; pass the label of one to run it: {}",
                self.skipped_classes(),
                listed(targets, SKIPPED_TARGETS)
            ));
        }
        if !self.refused.is_empty() {
            let classes = self.refused.iter().map(|class| {
                let reason: Vec<&str> = class.reason.lines().map(str::trim).collect();
                reason.join(": ")
            });
            notes.push(format!(
                "{FLAG} cannot run {} class(es): {}",
                self.refused.len(),
                listed(classes, REFUSED_CLASSES)
            ));
        }
        if !self.unresolved.is_empty() {
            notes.push(format!(
                "accio names no class for {} test file(s), which {FLAG} does not run: {}",
                self.unresolved.len(),
                self.unresolved.join(", ")
            ));
        }
        if let Some(reason) = &self.partial {
            notes.push(format!(
                "the list of accio is partial, so a test outside it can reach the change too; the gate before a commit is --affected. accio: {reason}"
            ));
        }
        notes
    }

    /// One sentence on the selection: the classes, since which commit, and what the flag does not run.
    pub fn summary(&self) -> String {
        let mut text = format!(
            "{} runs {} test class(es) that reach the change since {} (the merge base of HEAD and {})",
            FLAG,
            self.classes.len(),
            self.change.short_merge_base(),
            self.change.base
        );
        if !self.other.is_empty() {
            text.push_str(&format!(
                ", and {} test file(s) of another framework that it does not run",
                self.other.len()
            ));
        }
        text
    }
}

/// How many skipped targets a note names.
const SKIPPED_TARGETS: usize = 8;

/// How many refused classes a note names. A refusal is a sentence or two with a command.
const REFUSED_CLASSES: usize = 2;

/// The first `limit` items, and how many are left.
fn listed(items: impl ExactSizeIterator<Item = String>, limit: usize) -> String {
    let more = items.len().saturating_sub(limit);
    let mut text = items.take(limit).collect::<Vec<_>>().join("; ");
    if more > 0 {
        text.push_str(&format!("; … (+{more} more)"));
    }
    text
}

/// Reads the change against `base`, asks accio for the tests that reach it, and names the class of each JVM test.
pub fn changed_tests(runtime: &dyn Runtime, base: Option<&str>, inputs: &ResolutionInputs<'_>) -> Result<ChangedTests, Refusal> {
    let change = read_change(runtime, base, FLAG)?;
    let answer = runtime.accio(&[
        "tests",
        "--changed",
        "--base",
        &change.merge_base,
        "--limit",
        TEST_LIMIT,
        "--budget",
        BUDGET,
    ])?;
    let parsed = parse_answer(&answer)?;
    let names: Vec<&str> = parsed.jvm.iter().map(|test| test.class.as_str()).collect();
    inputs.prefetch_symbols(&names);
    let mut named: Vec<NamedClass> = Vec::new();
    let mut unresolved: Vec<String> = Vec::new();
    for test in &parsed.jvm {
        let symbols = inputs.symbols(&test.class)?;
        let class = symbols
            .hits
            .iter()
            .find(|hit| hit.is_jvm() && hit.file == test.file)
            .and_then(NamedClass::of);
        match class {
            Some(class) => {
                if !named.contains(&class) {
                    named.push(class);
                }
            }
            None => {
                if !unresolved.contains(&test.file) {
                    unresolved.push(test.file.clone());
                }
            }
        }
    }
    let mut changed = ChangedTests {
        change,
        classes: Vec::new(),
        skipped: Vec::new(),
        refused: Vec::new(),
        other: parsed.other,
        unresolved,
        partial: parsed.partial,
    };
    let concrete = concrete_classes(runtime, named, &mut changed)?;
    sort_classes(runtime, inputs, &concrete, &mut changed)?;
    Ok(changed)
}

/// A class that accio names: where it is declared, and its FQN.
#[derive(Clone, Debug, PartialEq, Eq)]
struct NamedClass {
    file: String,
    line: u32,
    fqn: String,
}

impl NamedClass {
    fn of(hit: &SymbolHit) -> Option<Self> {
        let fqn = hit
            .fqn
            .clone()
            .or_else(|| hit.package.as_ref().map(|package| format!("{package}.{}", hit.name)))?;
        Some(Self {
            file: hit.file.clone(),
            line: hit.line,
            fqn,
        })
    }

    /// Whether the line of the declaration says that the type has no instance of its own.
    fn is_abstract(&self, runtime: &dyn Runtime) -> bool {
        let index = usize::try_from(self.line).unwrap_or_default().saturating_sub(1);
        read_text_or_none(runtime, &self.file).is_some_and(|text| {
            text.lines()
                .nth(index)
                .is_some_and(|line| regex!(r"^[^(:{/]*\b(?:(?:abstract|sealed)\s(?:[^(:{/]*\s)?class|interface)\s").is_match(line))
        })
    }
}

/// `named` with the concrete subclasses of each abstract class in its place. An abstract class without one is refused.
fn concrete_classes(runtime: &dyn Runtime, named: Vec<NamedClass>, changed: &mut ChangedTests) -> Result<Vec<NamedClass>, Refusal> {
    let (bases, mut concrete): (Vec<_>, Vec<_>) = named.into_iter().partition(|class| class.is_abstract(runtime));
    if bases.is_empty() {
        return Ok(concrete);
    }
    let names: Vec<&str> = bases.iter().map(|class| class.fqn.as_str()).collect();
    let limit = SYMBOL_LIMIT.to_string();
    let mut args = vec!["implementations"];
    args.extend(&names);
    args.extend(["--limit", &limit]);
    let answers = parse_implementations(&runtime.accio(&args)?, &names)?;
    for (base, answer) in bases.iter().zip(answers) {
        if !answer.complete && changed.partial.is_none() {
            changed.partial = Some(format!("not every subclass of {} is known", base.fqn));
        }
        let subclasses: Vec<NamedClass> = answer
            .hits
            .iter()
            .filter(|hit| hit.is_jvm())
            .filter_map(NamedClass::of)
            .filter(|class| !class.is_abstract(runtime))
            .collect();
        if subclasses.is_empty() {
            changed.refused.push(RefusedClass {
                fqn: base.fqn.clone(),
                reason: format!("{} is abstract, and accio names no subclass that runs its tests", base.fqn),
            });
        }
        for class in subclasses {
            if !concrete.iter().any(|known| known.fqn == class.fqn) {
                concrete.push(class);
            }
        }
    }
    Ok(concrete)
}

/// Resolves each class as `bt <fqn>` does, and sorts it into the run, the skipped targets, or the refused classes.
///
/// Only a usage refusal is about one class. Each other refusal, such as a failed call of accio, stops the run.
fn sort_classes(
    runtime: &dyn Runtime,
    inputs: &ResolutionInputs<'_>,
    named: &[NamedClass],
    changed: &mut ChangedTests,
) -> Result<(), Refusal> {
    let fqns: Vec<&str> = named.iter().map(|class| class.fqn.as_str()).collect();
    let files: Vec<&str> = named.iter().map(|class| class.file.as_str()).collect();
    inputs.prefetch_symbols(&fqns);
    inputs.prefetch_modules(&files);
    let excluded = broad_run_excluded_tags(inputs.areas());
    for fqn in fqns {
        let resolution = match resolve_selector(runtime, &Selector::new(SelectorKind::Fqn, fqn), inputs) {
            Ok(resolution) => resolution,
            Err(refusal) if refusal.exit == exit::USAGE => {
                changed.refused.push(RefusedClass {
                    fqn: fqn.to_owned(),
                    reason: refusal.message,
                });
                continue;
            }
            Err(refusal) => return Err(refusal),
        };
        let tags = resolution.rule.as_ref().map_or_else(|| Ok(Vec::new()), |rule| rule.tags(runtime))?;
        let Some(tag) = excluded.iter().find(|tag| tags.iter().any(|known| known == *tag)) else {
            changed.classes.push(fqn.to_owned());
            continue;
        };
        for label in resolution.labels {
            match changed.skipped.iter_mut().find(|target| target.label == label) {
                Some(target) => target.classes.push(fqn.to_owned()),
                None => changed.skipped.push(SkippedTarget {
                    label,
                    tag: (*tag).to_owned(),
                    classes: vec![fqn.to_owned()],
                }),
            }
        }
    }
    Ok(())
}

/// One JVM test of the answer of accio: its file and the simple name of its outer class.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct JvmTest {
    pub file: String,
    pub class: String,
}

/// What bt reads out of the answer of `accio tests --changed`.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct ParsedAnswer {
    /// The JVM tests, one per file and outer class, in the order of accio.
    pub jvm: Vec<JvmTest>,
    /// The files of the other tests, each once.
    pub other: Vec<String>,
    pub partial: Option<String>,
}

/// The JSON answer of `accio tests --changed`, the fields that bt reads.
#[derive(Deserialize)]
struct Answer {
    #[serde(default)]
    tests: Vec<ListedTest>,
    #[serde(default)]
    complete: bool,
    #[serde(default)]
    note: Option<String>,
    #[serde(default)]
    available: Option<bool>,
}

/// One test of the answer: its file, and its declaration as `Class.method`, or `Outer.Inner.method`.
#[derive(Deserialize)]
struct ListedTest {
    file: String,
    declaration: String,
}

/// Reads the tests and the completeness out of the answer of accio. A Kotlin or a Java file holds a JVM test; its
/// class is the first segment of the declaration, which is its outer class, the one a runner filter names.
pub fn parse_answer(text: &str) -> Result<ParsedAnswer, Refusal> {
    let answer: Answer =
        serde_json::from_str(text).map_err(|error| accio_failed(format!("accio tests printed an answer that bt cannot read: {error}")))?;
    if answer.available == Some(false) {
        return Err(accio_failed(format!(
            "accio tests is unavailable{}",
            answer.note.as_deref().map_or_else(String::new, |note| format!(": {note}"))
        )));
    }
    let mut parsed = ParsedAnswer {
        partial: (!answer.complete).then(|| {
            answer
                .note
                .as_deref()
                .map_or_else(|| "the answer of accio is partial".to_owned(), short_reason)
        }),
        ..ParsedAnswer::default()
    };
    for test in answer.tests {
        if test.file.ends_with(".kt") || test.file.ends_with(".java") {
            let class = test.declaration.split('.').next().unwrap_or_default().to_owned();
            let jvm = JvmTest { file: test.file, class };
            if !parsed.jvm.contains(&jvm) {
                parsed.jvm.push(jvm);
            }
        } else if !parsed.other.contains(&test.file) {
            parsed.other.push(test.file);
        }
    }
    Ok(parsed)
}

/// The characters of the note of accio that a `note` line of bt keeps.
const REASON_CHARS: usize = 200;

/// The first clauses of the note of accio within [`REASON_CHARS`]: the note is a paragraph of clauses after `; `,
/// and its first ones say what the answer left out.
fn short_reason(note: &str) -> String {
    let mut kept = String::new();
    for clause in note.split("; ") {
        let longer = if kept.is_empty() {
            clause.len()
        } else {
            kept.len() + 2 + clause.len()
        };
        if longer > REASON_CHARS {
            break;
        }
        if !kept.is_empty() {
            kept.push_str("; ");
        }
        kept.push_str(clause);
    }
    if kept.is_empty() {
        let end = note
            .char_indices()
            .map(|(at, _)| at)
            .take_while(|at| *at <= REASON_CHARS)
            .last()
            .unwrap_or(0);
        kept = note[..end].to_owned();
    }
    if kept.len() < note.len() {
        kept.push('…');
    }
    kept
}

#[cfg(test)]
mod tests;
