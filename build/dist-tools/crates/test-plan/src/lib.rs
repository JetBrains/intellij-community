// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The test plan of a test target: the test units of its jars, the weight of each unit, and the shard of each unit.
//!
//! The plan text has a header and then one line per unit, sorted by the class name. Each `\t` is a tab:
//!
//! ```text
//! version\t1
//! shards\t<count>
//! jar\t<runfiles path of a jar>
//! <shard>\t<binary class name>
//! ```
//!
//! The header has one `jar` line per jar, sorted. The weights are not in the plan text, so a change of a weight that
//! does not move a unit leaves the plan the same.

mod classfile;

use std::collections::{BTreeMap, BTreeSet};
use std::fmt::Write as _;

use anyhow::{Result, bail};

pub use classfile::{ClassFile, Nesting};

/// The version of the plan text, the value of its `version` line.
pub const FORMAT_VERSION: u32 = 1;

/// The weight of one percent of the class time of a target. A row of the weights file has two decimals, so one hundredth
/// of a percent weighs 1000.
pub const WEIGHT_PER_PERCENT: u64 = 100_000;

/// The least weight of a unit with a test method in sight and no row, for rows that sum to 100 %.
pub const SHARE_FLOOR: u64 = 1_000;

/// The weight of a unit with no test method in sight and no row, so that such units spread over the shards.
pub const MINIMAL_WEIGHT: u64 = 1;

/// The package prefixes of the JDK: `java.` and `javax.` of the Java platform, and `jdk.`, `sun.`, `com.sun.`,
/// `com.apple.` and `apple.` of the JDK implementation. No class of these packages declares a JUnit test method or a
/// test annotation. Some libraries also use these packages, such as `javax.inject` and `com.sun.jna`, and they declare
/// no test either.
///
/// Thus a supertype or a class annotation of these packages makes no class a unit. This is also necessary for a class
/// that extends a class of the JDK of one OS only, such as `com.apple.eawt` or `apple.laf` of macOS. Such a class cannot
/// load with the JDK of another OS, and the runner fails the run for a unit that cannot load.
const JDK_PREFIXES: [&str; 7] = ["java.", "javax.", "jdk.", "sun.", "com.sun.", "com.apple.", "apple."];

fn is_jdk(name: &str) -> bool {
    JDK_PREFIXES.iter().any(|prefix| name.starts_with(prefix))
}

/// Whether the supertype `name` outside the jars makes no class a unit: a class of the JDK or of the Kotlin libraries.
fn is_platform_supertype(name: &str) -> bool {
    is_jdk(name) || name.starts_with("kotlin.") || name.starts_with("kotlinx.")
}

/// Whether the class annotation `name` makes no class a unit: an annotation of the JDK or of the Kotlin standard library,
/// such as `kotlin.Metadata`.
fn is_language_annotation(name: &str) -> bool {
    is_jdk(name) || name.starts_with("kotlin.")
}

/// Whether the jar entry `name` is a class file that the plan reads. A module descriptor and an entry of a
/// multi-release version directory are not.
pub fn is_class_entry(name: &str) -> bool {
    name.ends_with(".class") && !name.starts_with("META-INF/versions/") && name.rsplit('/').next() != Some("module-info.class")
}

/// A test unit: a class that a shard runs with all its tests, its non-static inner classes included.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Unit {
    /// The binary name of the class.
    pub name: String,
    /// The weight that [`assign`] balances.
    pub weight: u64,
}

/// The rows of a class weights file: the share of each heavy top-level class in the class time of the target.
///
/// The file has one `#` comment line first, then rows `<percent>\t<binary class name>`. The percent has at most two
/// decimals. A `#` line is a comment anywhere.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ClassWeights {
    rows: BTreeMap<String, u64>,
}

impl ClassWeights {
    /// Reads the weights file `text`. A refusal names `source` and the line.
    pub fn parse(text: &str, source: &str) -> Result<Self> {
        let mut rows = BTreeMap::new();
        let mut sum = 0;
        let line_count = text.lines().count();
        for (index, line) in text.lines().enumerate() {
            if line.starts_with('#') || (line.is_empty() && index + 1 == line_count) {
                continue;
            }
            let Some((percent, name)) = line.split_once('\t').filter(|(_, name)| !name.is_empty() && !name.contains('\t')) else {
                bail!("{source}:{}: expected `<percent>\\t<class>`, but got `{line}`", index + 1);
            };
            let Some(weight) = parse_percent(percent) else {
                bail!(
                    "{source}:{}: expected a percent with at most two decimals, but got `{percent}`",
                    index + 1
                );
            };
            if weight > 100 * WEIGHT_PER_PERCENT {
                bail!("{source}:{}: the share {percent} of {name} is above 100.00", index + 1);
            }
            if rows.insert(name.to_owned(), weight).is_some() {
                bail!("{source}:{}: the class {name} has a second row", index + 1);
            }
            sum += weight;
            if sum > 100 * WEIGHT_PER_PERCENT {
                let hundredths = sum / (WEIGHT_PER_PERCENT / 100);
                bail!(
                    "{source}:{}: the shares sum to {}.{:02} with this row, above 100.00",
                    index + 1,
                    hundredths / 100,
                    hundredths % 100
                );
            }
        }
        Ok(Self { rows })
    }
}

/// The weight of a percent such as `12.5` or `0.07`, `u64::MAX` for a percent of 1000 or more, or `None` for another
/// text. A percent of 1000 or more is above any share, so it gets no arithmetic that could overflow.
fn parse_percent(text: &str) -> Option<u64> {
    let (whole, fraction) = text.split_once('.').unwrap_or((text, ""));
    let digits = |part: &str| part.bytes().all(|byte| byte.is_ascii_digit());
    if whole.is_empty() || !digits(whole) || fraction.len() > 2 || !digits(fraction) || (text.contains('.') && fraction.is_empty()) {
        return None;
    }
    if whole.trim_start_matches('0').len() > 3 {
        return Some(u64::MAX);
    }
    let hundredths = whole.parse::<u64>().ok()?.checked_mul(100)? + format!("{fraction:0<2}").parse::<u64>().ok()?;
    hundredths.checked_mul(WEIGHT_PER_PERCENT / 100)
}

/// What the plan knows of a class with the shape of a unit, from the class and its supertypes in the jars.
struct Evidence {
    /// The class or a supertype in the jars has a test method, a static `suite` method, or a non-static inner class.
    test_in_sight: bool,
    /// A supertype is outside the jars, the JDK and the Kotlin libraries, so the plan cannot see its methods.
    unknown_supertype: bool,
}

impl Evidence {
    fn of(class: &ClassFile, by_name: &BTreeMap<String, ClassFile>) -> Self {
        let own = |class: &ClassFile| class.has_test_method || class.has_suite_method || class.has_non_static_inner;
        let mut evidence = Self {
            test_in_sight: own(class),
            unknown_supertype: false,
        };
        let mut pending: Vec<&str> = supertypes(class).collect();
        let mut seen = BTreeSet::new();
        while let Some(name) = pending.pop() {
            if !seen.insert(name) {
                continue;
            }
            if let Some(supertype) = by_name.get(name) {
                evidence.test_in_sight |= own(supertype);
                pending.extend(supertypes(supertype));
            } else if !is_platform_supertype(name) {
                evidence.unknown_supertype = true;
            }
        }
        evidence
    }
}

fn supertypes(class: &ClassFile) -> impl Iterator<Item = &str> {
    class
        .super_name
        .as_deref()
        .into_iter()
        .chain(class.interfaces.iter().map(String::as_str))
}

/// The units of `classes` with their weights from `weights`, sorted by name. The first class of a name counts, and a
/// later class of the same name is left out.
///
/// A class is a unit when it has the shape of one ([`ClassFile::has_unit_shape`]) and one of these holds:
/// - the class or a supertype in `classes` has a method with a runtime-visible annotation or a `test` prefix, a static
///   `suite` method, or a non-static inner class: a test method in sight;
/// - a supertype is outside `classes`, outside the JDK ([`JDK_PREFIXES`]) and outside `kotlin.` and `kotlinx.`, so its
///   methods are unknown;
/// - the class has a runtime-visible annotation whose type is outside the JDK and outside `kotlin.`, such as `@Suite`.
///
/// The weight of a unit is that of its row in `weights`. A row of a class that is no unit goes to its static nested
/// units in even parts. Each other unit with a test method in sight gets an even part of the percent that the matched
/// rows leave, at least [`SHARE_FLOOR`]. Every other unit gets [`MINIMAL_WEIGHT`]. A row that matches no unit counts
/// for nothing.
pub fn units(classes: Vec<ClassFile>, weights: &ClassWeights) -> Vec<Unit> {
    let mut by_name = BTreeMap::new();
    for class in classes {
        by_name.entry(class.name.clone()).or_insert(class);
    }

    let mut candidates = Vec::new();
    for class in by_name.values().filter(|class| class.has_unit_shape()) {
        let evidence = Evidence::of(class, &by_name);
        let annotated = class.annotations.iter().any(|annotation| !is_language_annotation(annotation));
        if evidence.test_in_sight || evidence.unknown_supertype || annotated {
            candidates.push((class.name.clone(), evidence.test_in_sight));
        }
    }

    let mut row_weights: BTreeMap<&str, u64> = BTreeMap::new();
    let mut matched = 0_u64;
    for (row, &weight) in &weights.rows {
        let targets: Vec<&str> = if candidates.iter().any(|(name, _)| name == row) {
            vec![row.as_str()]
        } else {
            let prefix = format!("{row}$");
            candidates
                .iter()
                .map(|(name, _)| name.as_str())
                .filter(|name| name.starts_with(&prefix))
                .collect()
        };
        let Some(count) = u64::try_from(targets.len()).ok().filter(|&count| count > 0) else {
            continue;
        };
        matched = matched.saturating_add(weight);
        for (index, name) in targets.into_iter().enumerate() {
            // the remainder of the even split goes to the first units by name, so the split is the same on every host
            let extra = u64::from((index as u64) < weight % count);
            *row_weights.entry(name).or_default() += weight / count + extra;
        }
    }

    let without_row = candidates
        .iter()
        .filter(|(name, in_sight)| *in_sight && !row_weights.contains_key(name.as_str()))
        .count();
    let rest = (100 * WEIGHT_PER_PERCENT).saturating_sub(matched);
    let share = u64::try_from(without_row)
        .ok()
        .filter(|&count| count > 0)
        .map_or(SHARE_FLOOR, |count| (rest / count).max(SHARE_FLOOR));
    candidates
        .iter()
        .map(|(name, in_sight)| {
            let weight = row_weights
                .get(name.as_str())
                .copied()
                .unwrap_or(if *in_sight { share } else { MINIMAL_WEIGHT });
            Unit {
                name: name.clone(),
                weight,
            }
        })
        .collect()
}

/// The shard of each unit of `units`, in the order of `units`.
///
/// The units go to the shards by weight, the heaviest first and the names in order for an equal weight. Each unit goes
/// to the shard with the least load, and to the lowest index of an equal load. The answer depends only on the names and
/// the weights.
///
/// # Panics
///
/// When `shard_count` is 0.
pub fn assign(units: &[Unit], shard_count: u32) -> Vec<u32> {
    assert!(shard_count > 0, "a plan has at least one shard");
    let mut order: Vec<usize> = (0..units.len()).collect();
    order.sort_by(|&a, &b| {
        units[b]
            .weight
            .cmp(&units[a].weight)
            .then_with(|| units[a].name.cmp(&units[b].name))
    });
    let mut loads = vec![0_u64; shard_count as usize];
    let mut shards = vec![0; units.len()];
    for index in order {
        let lightest = (0..loads.len())
            .min_by_key(|&shard| loads[shard])
            .expect("a plan has at least one shard");
        loads[lightest] += units[index].weight;
        shards[index] = u32::try_from(lightest).expect("the shard index fits the shard count");
    }
    shards
}

/// The plan of one test target.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Plan {
    shard_count: u32,
    jars: Vec<String>,
    units: Vec<Unit>,
    shards: Vec<u32>,
}

impl Plan {
    /// Plans the `classes` of the jars with the runfiles paths `jars` for `shard_count` shards, with the unit weights of
    /// `weights`. It refuses a shard count of 0 or above the number of units, and a jar that occurs twice.
    pub fn new(shard_count: u32, mut jars: Vec<String>, classes: Vec<ClassFile>, weights: &ClassWeights) -> Result<Self> {
        jars.sort();
        if let Some(name) = jars.windows(2).find_map(|pair| (pair[0] == pair[1]).then_some(&pair[0])) {
            bail!("the jar {name} occurs twice");
        }
        let units = units(classes, weights);
        if shard_count == 0 {
            bail!("the shard count is 0, but a plan has at least one shard");
        }
        // one shard with no unit is a target without tests, and the runner exits 42 for it as before
        if shard_count > 1 && units.is_empty() {
            bail!(
                "the jars {} hold no test unit, so the {shard_count} shards of the target would run nothing: the target needs no `shard_count`",
                jars.join(", ")
            );
        }
        if shard_count > 1 && shard_count as usize > units.len() {
            bail!(
                "the shard count {shard_count} is greater than the {} test units of the jars {}: lower `shard_count` of the target",
                units.len(),
                jars.join(", ")
            );
        }
        let shards = assign(&units, shard_count);
        Ok(Self {
            shard_count,
            jars,
            units,
            shards,
        })
    }

    /// The units, sorted by name.
    pub fn units(&self) -> &[Unit] {
        &self.units
    }

    /// The shard of each unit of [`Plan::units`].
    pub fn shards(&self) -> &[u32] {
        &self.shards
    }

    /// The plan text that the module doc states.
    pub fn text(&self) -> String {
        let mut text = format!("version\t{FORMAT_VERSION}\nshards\t{}\n", self.shard_count);
        for jar in &self.jars {
            let _ = writeln!(text, "jar\t{jar}");
        }
        for (unit, shard) in self.units.iter().zip(&self.shards) {
            let _ = writeln!(text, "{shard}\t{}", unit.name);
        }
        text
    }

    /// One line `<shard>\t<weight>\t<class>` per unit, sorted by the class name, for a person who checks the split.
    pub fn weights_text(&self) -> String {
        let mut text = String::new();
        for (unit, shard) in self.units.iter().zip(&self.shards) {
            let _ = writeln!(text, "{shard}\t{}\t{}", unit.weight, unit.name);
        }
        text
    }
}

#[cfg(test)]
mod test_support;
#[cfg(test)]
mod tests;
