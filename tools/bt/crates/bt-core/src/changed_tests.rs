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
//! After a green run, the next run without `--base` takes only what changed since. The state of a green run is a commit of
//! the work tree, made before accio selects the tests, so an edit during the run is not a part of it. Its parent is
//! the merge base. A rebase gives another merge base, and then the run takes the whole change again. A failed run and an
//! answer that accio cut short keep the earlier state. A list that is partial for another reason does not: the earlier
//! state would give the same list again.
//!
//! accio names an abstract test class and not its subclasses, and no runner finds a test in an abstract class. So its
//! subclasses, from `accio implementations`, take its place.
//!
//! The run has only JVM tests, so accio reads only the changes of Kotlin and Java files. A change of another language
//! costs the same walk of its callers and seldom leads to a JVM test. `accio tests` has no option for the languages of
//! the changes (JetBrains/accio#5279). So bt gives it a base that differs from the work tree only in Kotlin and Java
//! files, see [`Runtime::narrow_base`]. The option will replace that base.

use refusal::Refusal;
use serde::{Deserialize, Serialize};

use crate::accio::{SymbolHit, accio_failed, parse_implementations};
use crate::affected_targets::{Change, read_change, read_merge_base};
use crate::exit::{self, fail_infra};
use crate::lanes::broad_run_excluded_tags;
use crate::regex;
use crate::runtime::{Runtime, read_text_or_none};
use crate::selector::{ResolutionInputs, SYMBOL_LIMIT, Selector, SelectorKind, resolve_selector};

/// The tests that accio lists at most. A test outside the list is a class that bt does not run.
const TEST_LIMIT: &str = "2000";

/// The seconds that the walk of accio may take.
const BUDGET: &str = "120";

/// The endings of the files whose changes accio reads and whose tests the run takes.
const JVM_SOURCES: [&str; 2] = [".kt", ".java"];

fn is_jvm_source(path: &str) -> bool {
    JVM_SOURCES.iter().any(|ending| path.ends_with(ending))
}

/// The name of the flag, for its refusals.
pub const FLAG: &str = "--changed";

/// The test classes that reach the change.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct ChangedTests {
    /// The change of the run. With [`Self::green`], the paths are the ones that changed since that snapshot.
    pub change: Change,
    /// The snapshot of the last green run, when the run takes only what changed since.
    pub green: Option<String>,
    /// The snapshot of the work tree, when git can write it.
    snapshot: Option<String>,
    /// Whether the caller named the base. The change is then not the whole one.
    base_named: bool,
    /// Whether accio cut its answer short, by the time or by a limit.
    cut: bool,
    /// Why no later run can count from this one, when git cannot write the work tree.
    snapshot_error: Option<String>,
    /// The FQN of each class that the run takes: a class of a JVM test that reaches the change and that is neither
    /// skipped nor refused. In the order of accio, each once.
    pub classes: Vec<String>,
    /// The targets that the edit loop leaves out.
    pub skipped: Vec<SkippedTarget>,
    /// The classes that `bt <fqn>` refuses.
    pub refused: Vec<RefusedClass>,
    /// The changed paths that are no Kotlin or Java file. No test of the run checks them.
    pub unchecked: Vec<String>,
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
    /// The snapshot that [`Runtime::set_green_snapshot`] keeps when every test of the run passed. `None` for a run with
    /// `--base`, whose change is not the whole one, and for an answer that accio cut short.
    pub fn green_candidate(&self) -> Option<&str> {
        self.snapshot.as_deref().filter(|_| !self.cut && !self.base_named)
    }

    /// The state that the change is counted from.
    pub fn since(&self) -> String {
        match &self.green {
            Some(green) => format!("the last green {FLAG} run ({})", green.get(..12).unwrap_or(green)),
            None => format!(
                "{} (the merge base of HEAD and {})",
                self.change.short_merge_base(),
                self.change.base
            ),
        }
    }

    /// Whether the change has a file whose callers accio can walk to a test of the run.
    pub const fn has_jvm_source(&self) -> bool {
        self.unchecked.len() < self.change.paths.len()
    }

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
        if self.green.is_some() {
            notes.push(format!(
                "an earlier green run took the rest of the change; {FLAG} --base {} takes all of it",
                self.change.base
            ));
        }
        if let Some(error) = &self.snapshot_error {
            notes.push(format!(
                "the next {FLAG} run takes the whole change again, because git cannot write the work tree: {error}"
            ));
        }
        if !self.unchecked.is_empty() {
            notes.push(format!(
                "{FLAG} checks only Kotlin and Java files; pass the label of a test target to check the {} other changed file(s): {}",
                self.unchecked.len(),
                listed(self.unchecked.iter().cloned(), UNCHECKED_PATHS)
            ));
        }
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

    /// One sentence on the selection: the classes, and since which commit.
    pub fn summary(&self) -> String {
        format!(
            "{FLAG} runs {} test class(es) that reach the change since {}",
            self.classes.len(),
            self.since()
        )
    }
}

/// How many unchecked paths a note names.
const UNCHECKED_PATHS: usize = 3;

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

/// Reads the change that the run takes: since `base`, or without it since the last green run.
///
/// Two snapshots compare as trees. A diff of a snapshot with the work tree would read an untracked file of the
/// snapshot as deleted.
fn read_changed(runtime: &dyn Runtime, base: Option<&str>) -> Result<ChangedTests, Refusal> {
    let base_named = base.is_some();
    let of = |change: Change| ChangedTests {
        unchecked: change.paths.iter().filter(|path| !is_jvm_source(path)).cloned().collect(),
        change,
        green: None,
        snapshot: None,
        base_named,
        cut: false,
        snapshot_error: None,
        classes: Vec::new(),
        skipped: Vec::new(),
        refused: Vec::new(),
        unresolved: Vec::new(),
        partial: None,
    };
    let (revision, merge_base) = read_merge_base(runtime, base, FLAG)?;
    let snapshot = match runtime.snapshot(&merge_base) {
        Ok(snapshot) => snapshot,
        Err(error) => {
            return Ok(ChangedTests {
                snapshot_error: (!base_named).then(|| error.to_string()),
                ..of(read_change(runtime, base, FLAG)?)
            });
        }
    };
    // A green run that git cannot read any more only costs its tests once more.
    let last_green = if base_named {
        None
    } else {
        runtime.green_snapshot().ok().flatten()
    };
    let since_green = last_green
        .filter(|green| green.parent == merge_base)
        .and_then(|green| Some((runtime.paths_between(&green.commit, &snapshot).ok()?, green.commit)));
    let (paths, green) = if let Some((paths, green)) = since_green {
        (paths, Some(green))
    } else {
        let paths = runtime
            .paths_between(&merge_base, &snapshot)
            .map_err(|error| fail_infra(format!("{FLAG} cannot list the paths changed since {merge_base}: {error}")))?;
        (paths, None)
    };
    Ok(ChangedTests {
        green,
        snapshot: Some(snapshot),
        ..of(Change {
            base: revision,
            merge_base,
            paths,
        })
    })
}

/// The commit that accio compares with the work tree: the state that the change is counted from, or, when a file of
/// another language changed too, the base of [`Runtime::narrow_base`]. When git cannot write it, accio walks each
/// change, which only costs more time.
fn accio_base(runtime: &dyn Runtime, changed: &ChangedTests) -> String {
    let base = changed.green.as_deref().unwrap_or(&changed.change.merge_base);
    changed
        .snapshot
        .as_deref()
        .filter(|_| !changed.unchecked.is_empty())
        .and_then(|snapshot| runtime.narrow_base(base, snapshot, &JVM_SOURCES).ok())
        .unwrap_or_else(|| base.to_owned())
}

/// Reads the change, asks accio for the tests that reach it, and names the class of each JVM test. A change without a
/// Kotlin or Java file asks nothing.
pub fn changed_tests(runtime: &dyn Runtime, base: Option<&str>, inputs: &ResolutionInputs<'_>) -> Result<ChangedTests, Refusal> {
    let mut changed = read_changed(runtime, base)?;
    if !changed.has_jvm_source() {
        return Ok(changed);
    }
    let answer = runtime.accio(&[
        "tests",
        "--changed",
        "--base",
        &accio_base(runtime, &changed),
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
    changed.cut = parsed.cut;
    changed.unresolved = unresolved;
    changed.partial = parsed.partial;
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
    pub partial: Option<String>,
    /// Whether the time or a limit cut the answer short. Another call can then name more tests.
    pub cut: bool,
}

/// The JSON answer of `accio tests --changed`, the fields that bt reads.
#[derive(Deserialize)]
struct Answer {
    #[serde(default)]
    tests: Vec<ListedTest>,
    #[serde(default)]
    changes: Vec<serde::de::IgnoredAny>,
    /// The changes and the tests that accio found. The lists hold fewer when `--limit` cut them.
    #[serde(default)]
    total_changes: usize,
    #[serde(default)]
    total_tests: usize,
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

/// Reads the JVM tests and the completeness out of the answer of accio. A Kotlin or a Java file holds a JVM test; its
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
        cut: answer.total_changes > answer.changes.len()
            || answer.total_tests > answer.tests.len()
            || answer.note.as_deref().is_some_and(|note| note.contains(OUT_OF_TIME)),
        partial: (!answer.complete).then(|| {
            answer
                .note
                .as_deref()
                .map_or_else(|| "the answer of accio is partial".to_owned(), short_reason)
        }),
        ..ParsedAnswer::default()
    };
    for test in answer.tests {
        if !is_jvm_source(&test.file) {
            continue;
        }
        let class = test.declaration.split('.').next().unwrap_or_default().to_owned();
        let jvm = JvmTest { file: test.file, class };
        if !parsed.jvm.contains(&jvm) {
            parsed.jvm.push(jvm);
        }
    }
    Ok(parsed)
}

/// The words of accio for a walk that `--budget` ended. No field of the answer says so.
const OUT_OF_TIME: &str = "the budget of the clock ran out";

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
