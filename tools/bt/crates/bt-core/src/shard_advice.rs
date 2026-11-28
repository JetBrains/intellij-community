//! The shard advice of a run: each test target whose class times of the run want more shards than the run gave it.
//!
//! The shard count of a target is the `shard_count` of its `BUILD.bazel`, and a target without it runs in one shard. bt
//! changes no count. It names the count that the class times of the run want, and the caller edits the `BUILD.bazel`.
//! The advice never names a lower count.
//!
//! The JUnit runner never splits a top-level class, because each shard of a class pays the setup of the class again. So
//! a target wants one shard per [`SECONDS_PER_SHARD`] of its classes, or per the seconds of its heaviest top-level
//! class when that class takes more, from 1 to [`MAX_SHARDS`]. A nested class counts in its top-level class. A target
//! of one class, such as a Rust test target with one suite, always wants one shard.
//!
//! A target that passed gets advice only when its seconds exceed [`ADVICE_MARGIN`] times the seconds of its shards. So
//! a target near a multiple of [`SECONDS_PER_SHARD`], or a loaded host, gives no line in each run.
//!
//! The times of a target with a shard timeout are lower bounds, because the classes after the timeout did not run. So
//! such a target always gets advice, without the margin: it wants at least one shard more than it ran. It never wants
//! more shards than it has top-level classes. When one more shard cannot help, the advice names no count.
//!
//! A target that ran in more than one shard and passed can also have uneven shards: the hash of the class name puts the
//! heavy classes into one shard. Its slowest shard then takes more than [`UNEVEN_MARGIN`] times an even shard, which is
//! its seconds over its shards, or its heaviest top-level class when that class takes more. The advice then names `bt
//! shards --write`, which records the shares of the heavy classes for the split. A target that wants more shards gets
//! only that advice.

use std::collections::BTreeMap;

use serde::{Deserialize, Serialize};

use crate::result::{RunResult, TargetTiming, outer_classes};

/// The test seconds that one shard takes at the least. A shard takes more when the heaviest top-level class of the
/// target takes more.
pub const SECONDS_PER_SHARD: f64 = 90.0;

/// The most shards that the advice names for one target.
pub const MAX_SHARDS: u32 = 8;

/// How much more than `shards × SECONDS_PER_SHARD` the classes of a target that passed take before the advice names a
/// higher count.
pub const ADVICE_MARGIN: f64 = 1.5;

/// How much more than an even shard the slowest shard of a target takes before the advice calls its shards uneven.
pub const UNEVEN_MARGIN: f64 = 1.5;

/// The shards of a target whose slowest shard takes more than [`UNEVEN_MARGIN`] times an even shard.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct UnevenShards {
    /// The seconds of the test classes of the slowest shard, rounded.
    pub slowest_seconds: u64,
    /// The seconds of an even shard, rounded.
    pub even_seconds: u64,
}

/// One target that wants more shards than the run gave it, or other shards.
///
/// The serde names are the `--json` contract: the payload publishes this struct in `shardAdvice`.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ShardAdvice {
    /// The label of the target, as the BEP names it.
    pub label: String,
    /// The shards of the target in this run.
    pub shards: u32,
    /// The seconds of the top-level classes of the target in this run, rounded.
    pub seconds: u64,
    /// The `shard_count` that the advice names, always above [`ShardAdvice::shards`]. `None` for a target with uneven
    /// shards, and for a target with a shard timeout that more shards cannot help: its top-level classes are no more
    /// than its shards, or one class fills a shard alone. Then the timeout or the class must change.
    pub shard_count: Option<u32>,
    /// Whether a shard of the target hit its timeout. Then [`ShardAdvice::seconds`] is a lower bound.
    pub timed_out: bool,
    /// The slowest and the even shard of a target whose shards are uneven, see [`UNEVEN_MARGIN`].
    #[serde(default)]
    pub uneven: Option<UnevenShards>,
}

/// The shard advice of a run, in the order of the labels.
///
/// A caller asks for it only after a run that gives each target all its classes and the shards of its `shard_count`. A
/// run with a test filter times only some classes of a target, so its times want too few shards.
pub fn shard_advice(result: &RunResult) -> Vec<ShardAdvice> {
    let shards_of = |label: &str| {
        result
            .targets
            .iter()
            .find(|target| target.label == label)
            .map_or(0, |target| target.shards)
    };
    let mut advice: Vec<ShardAdvice> = Vec::new();
    for timing in &result.timings {
        let shards = shards_of(&timing.label);
        let load = ClassLoad::of(timing);
        let wanted = load.wanted_shards();
        if wanted > shards && load.seconds > f64::from(shards) * SECONDS_PER_SHARD * ADVICE_MARGIN {
            advice.push(load.advice(timing, shards, Some(wanted), false));
        } else if let Some(uneven) = load.uneven(timing, shards) {
            advice.push(ShardAdvice {
                uneven: Some(uneven),
                ..load.advice(timing, shards, None, false)
            });
        }
    }
    for timing in &result.lower_bounds {
        let shards = shards_of(&timing.label);
        let load = ClassLoad::of(timing);
        let wanted = load.wanted_shards().max(shards.saturating_add(1)).min(load.classes).min(MAX_SHARDS);
        let one_class_fills_a_shard = shards > 0 && load.heaviest >= load.seconds / f64::from(shards);
        let count = (wanted > shards && !one_class_fills_a_shard).then_some(wanted);
        advice.push(load.advice(timing, shards, count, true));
    }
    advice.sort_by(|left, right| left.label.cmp(&right.label));
    advice
}

/// The shard count that the class times of a target want: its seconds over [`SECONDS_PER_SHARD`] or over its heaviest
/// top-level class, whichever is more, from 1 to [`MAX_SHARDS`].
pub fn wanted_shards(timing: &TargetTiming) -> u32 {
    ClassLoad::of(timing).wanted_shards()
}

/// The top-level classes of a target: their seconds, the seconds of the heaviest, and their count.
struct ClassLoad {
    seconds: f64,
    heaviest: f64,
    classes: u32,
}

impl ClassLoad {
    fn of(timing: &TargetTiming) -> Self {
        let top_level = top_level_seconds(&timing.class_seconds);
        Self {
            seconds: top_level.values().sum(),
            heaviest: top_level.values().copied().fold(0.0, f64::max),
            classes: u32::try_from(top_level.len()).unwrap_or(u32::MAX),
        }
    }

    fn wanted_shards(&self) -> u32 {
        let wanted = (self.seconds / self.heaviest.max(SECONDS_PER_SHARD)).ceil();
        #[expect(clippy::cast_possible_truncation, clippy::cast_sign_loss, reason = "clamped into 1..=MAX_SHARDS")]
        let shards = wanted.clamp(1.0, f64::from(MAX_SHARDS)) as u32;
        shards
    }

    fn advice(&self, timing: &TargetTiming, shards: u32, shard_count: Option<u32>, timed_out: bool) -> ShardAdvice {
        ShardAdvice {
            label: timing.label.clone(),
            shards,
            seconds: whole_seconds(self.seconds),
            shard_count,
            timed_out,
            uneven: None,
        }
    }

    /// The slowest and the even shard of a target of more than one shard, when the slowest takes more than
    /// [`UNEVEN_MARGIN`] times the even one.
    fn uneven(&self, timing: &TargetTiming, shards: u32) -> Option<UnevenShards> {
        if shards < 2 {
            return None;
        }
        let slowest = timing.shard_seconds.iter().copied().fold(0.0, f64::max);
        let even = (self.seconds / f64::from(shards)).max(self.heaviest);
        (slowest > even * UNEVEN_MARGIN).then(|| UnevenShards {
            slowest_seconds: whole_seconds(slowest),
            even_seconds: whole_seconds(even),
        })
    }
}

/// Nonnegative seconds, rounded to whole seconds.
pub const fn whole_seconds(seconds: f64) -> u64 {
    #[expect(
        clippy::cast_possible_truncation,
        clippy::cast_sign_loss,
        reason = "a nonnegative time far below u64::MAX"
    )]
    let whole = seconds.round().max(0.0) as u64;
    whole
}

/// The seconds of each top-level class. A nested class counts in its top-level class, as [`outer_classes`] counts it.
pub fn top_level_seconds(classes: &BTreeMap<String, f64>) -> BTreeMap<&str, f64> {
    let mut top_level: BTreeMap<&str, f64> = BTreeMap::new();
    for (class, seconds) in outer_classes(classes) {
        let outer = class.split_once('$').map_or(class, |(outer, _)| outer);
        *top_level.entry(outer).or_default() += seconds;
    }
    top_level
}

#[cfg(test)]
mod tests;
