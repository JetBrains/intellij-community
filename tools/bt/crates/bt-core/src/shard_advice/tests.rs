use pretty_assertions::assert_eq;

use super::*;
use crate::fake::timing;
use crate::result::{RunStatus, TargetResult};

/// A timing of one class per value, with the classes `com.C0`, `com.C1` and so on.
fn classes(label: &str, seconds: &[f64]) -> TargetTiming {
    TargetTiming {
        label: label.to_owned(),
        class_seconds: seconds
            .iter()
            .enumerate()
            .map(|(index, seconds)| (format!("com.C{index}"), *seconds))
            .collect(),
        shard_seconds: Vec::new(),
    }
}

/// A run whose targets ran with these shards, with these timings and lower bounds.
fn run(shards: &[(&str, u32)], timings: Vec<TargetTiming>, lower_bounds: Vec<TargetTiming>) -> RunResult {
    RunResult {
        status: RunStatus::Pass,
        exit_code: 0,
        duration_ms: 0,
        targets: shards
            .iter()
            .map(|(label, shards)| TargetResult {
                label: (*label).to_owned(),
                shards: *shards,
                ..TargetResult::default()
            })
            .collect(),
        failures: Vec::new(),
        flaky: Vec::new(),
        build_errors: Vec::new(),
        degraded: false,
        timings,
        lower_bounds,
        timeouts: Vec::new(),
        class_reports: Vec::new(),
    }
}

/// The shard count that the class times of a target want.
fn wanted_shards(timing: &TargetTiming) -> u32 {
    ClassLoad::of(timing).wanted_shards()
}

/// The counts that the advice of a run names, by label: the shards of the run, the count, and whether a shard timed out.
fn counts(result: &RunResult) -> Vec<(String, u32, Option<u32>, bool)> {
    shard_advice(result)
        .into_iter()
        .map(|advice| (advice.label, advice.shards, advice.shard_count, advice.timed_out))
        .collect()
}

#[test]
fn a_target_wants_a_shard_per_90_seconds_up_to_the_most() {
    assert_eq!(wanted_shards(&timing("//a:small", &[("A", 5.0)])), 1);
    assert_eq!(wanted_shards(&timing("//a:full", &[("A", 45.0), ("B", 45.0)])), 1);
    assert_eq!(wanted_shards(&timing("//a:medium", &[("A", 60.0), ("B", 60.0)])), 2);
    assert_eq!(wanted_shards(&classes("//a:heavy", &[90.0, 90.0, 90.0, 90.0, 90.0, 80.0])), 6);
    assert_eq!(wanted_shards(&classes("//a:heaviest", &[100.0; 20])), MAX_SHARDS);
    assert_eq!(wanted_shards(&timing("//a:empty", &[])), 1);
}

/// The runner never splits a top-level class. So a target wants at most one shard per its heaviest class, and a target of
/// one class wants one shard, whatever its seconds.
#[test]
fn a_target_wants_no_more_shards_than_its_heaviest_class_allows() {
    assert_eq!(wanted_shards(&timing("//a:one_class", &[("com.A", 2000.0)])), 1);
    let one_heavy_class = timing("//a:t", &[("com.A", 300.0), ("com.B", 10.0), ("com.C", 10.0), ("com.D", 10.0)]);
    assert_eq!(wanted_shards(&one_heavy_class), 2);
    assert_eq!(
        wanted_shards(&timing("//a:t", &[("com.A", 200.0), ("com.B", 100.0), ("com.C", 100.0)])),
        2
    );
    assert_eq!(
        wanted_shards(&timing("//a:t", &[("com.A", 100.0), ("com.B", 100.0), ("com.C", 100.0)])),
        3
    );
}

/// The test.xml names a nested class apart from its top-level class. The runner weighs the top-level class, so the count
/// does too: the suite of a top-level class holds its nested classes, and a top-level class without a suite weighs as
/// much as its nested classes.
#[test]
fn a_nested_class_counts_in_its_top_level_class() {
    // 410 s over the 400 s of com.A
    let outer_without_suite = timing("//a:t", &[("com.A$X", 200.0), ("com.A$Y", 200.0), ("com.B", 10.0)]);
    assert_eq!(wanted_shards(&outer_without_suite), 2);
    // 400 s over the 300 s of com.A, without the seconds of its nested classes
    let outer_with_suite = timing(
        "//a:t",
        &[
            ("com.A", 300.0),
            ("com.A$Inner", 290.0),
            ("com.A$Inner$Deep", 280.0),
            ("com.B", 100.0),
        ],
    );
    assert_eq!(wanted_shards(&outer_with_suite), 2);
    // three top-level classes of 100 s each
    let three_classes = timing("//a:t", &[("com.A$X", 100.0), ("com.B$X", 100.0), ("com.C$X", 100.0)]);
    assert_eq!(wanted_shards(&three_classes), 3);
}

/// A target that passed gets advice only above 1.5 times 90 s per shard, and the advice names one shard per 90 s. Just
/// below the margin, at 0 s, with one class heavier than 90 s, and at the most shards, it gets none.
#[test]
fn a_target_that_passed_gets_advice_only_above_the_margin() {
    let result = run(
        &[
            ("//a:below", 1),
            ("//a:above", 1),
            ("//a:below_three", 3),
            ("//a:above_three", 3),
            ("//a:zero", 1),
            ("//a:one_heavy_class", 1),
            ("//a:most", 8),
        ],
        vec![
            classes("//a:below", &[90.0, 45.0]),
            classes("//a:above", &[90.0, 45.5]),
            classes("//a:below_three", &[90.0, 90.0, 90.0, 90.0, 45.0]),
            classes("//a:above_three", &[90.0, 90.0, 90.0, 90.0, 45.5]),
            classes("//a:zero", &[0.0, 0.0]),
            classes("//a:one_heavy_class", &[2000.0]),
            classes("//a:most", &[100.0; 20]),
        ],
        Vec::new(),
    );
    assert_eq!(
        counts(&result),
        [
            ("//a:above".to_owned(), 1, Some(2), false),
            ("//a:above_three".to_owned(), 3, Some(5), false),
        ]
    );
    assert_eq!(
        shard_advice(&result)[0],
        ShardAdvice {
            label: "//a:above".to_owned(),
            shards: 1,
            seconds: 136,
            shard_count: Some(2),
            timed_out: false,
            uneven: None,
        }
    );
}

/// The times of a target with a shard timeout are lower bounds. So it wants at least one shard more than it ran, also
/// when its times alone want fewer and without the margin. It wants no more shards than its top-level classes and the
/// most. When one more shard cannot help, the advice names no count.
#[test]
fn a_target_with_a_shard_timeout_wants_one_shard_more_while_a_shard_can_help() {
    let result = run(
        &[
            ("//a:one_class", 1),
            ("//a:two_classes", 1),
            ("//a:long", 1),
            ("//a:few_classes", 2),
            ("//a:one_class_fills_a_shard", 2),
            ("//a:most", 8),
        ],
        Vec::new(),
        vec![
            classes("//a:one_class", &[250.0]),
            classes("//a:two_classes", &[40.0, 30.0]),
            classes("//a:long", &[90.0, 90.0, 90.0]),
            classes("//a:few_classes", &[100.0, 100.0]),
            classes("//a:one_class_fills_a_shard", &[200.0, 10.0, 10.0]),
            classes("//a:most", &[100.0; 10]),
        ],
    );
    assert_eq!(
        counts(&result),
        [
            ("//a:few_classes".to_owned(), 2, None, true),
            ("//a:long".to_owned(), 1, Some(3), true),
            ("//a:most".to_owned(), 8, None, true),
            ("//a:one_class".to_owned(), 1, None, true),
            ("//a:one_class_fills_a_shard".to_owned(), 2, None, true),
            ("//a:two_classes".to_owned(), 1, Some(2), true),
        ]
    );
}

/// A timing whose classes take these seconds and whose shards took these seconds of test classes.
fn sharded(label: &str, seconds: &[f64], shard_seconds: &[f64]) -> TargetTiming {
    TargetTiming {
        shard_seconds: shard_seconds.to_vec(),
        ..classes(label, seconds)
    }
}

/// The slowest shard of an uneven target takes more than 1.5 times an even shard: its seconds over its shards, or its
/// heaviest class when that class takes more. A target of one shard, a target that wants more shards, and a target
/// with a shard timeout get no such line.
#[test]
fn a_target_whose_slowest_shard_takes_more_than_one_and_a_half_even_shards_is_uneven() {
    let result = run(
        &[
            ("//a:uneven", 4),
            ("//a:even_enough", 4),
            ("//a:heavy_class", 2),
            ("//a:one_shard", 1),
            ("//a:wants_more", 2),
            ("//a:timed_out", 4),
        ],
        vec![
            sharded("//a:uneven", &[60.0; 6], &[200.0, 60.0, 60.0, 40.0]),
            sharded("//a:even_enough", &[60.0; 6], &[135.0, 90.0, 75.0, 60.0]),
            sharded("//a:heavy_class", &[100.0, 10.0, 10.0], &[110.0, 10.0]),
            sharded("//a:one_shard", &[60.0, 60.0], &[120.0]),
            sharded("//a:wants_more", &[90.0, 90.0, 90.0, 90.0], &[270.0, 90.0]),
        ],
        vec![sharded("//a:timed_out", &[60.0; 6], &[200.0])],
    );
    let advice = shard_advice(&result);
    let uneven: Vec<(&str, Option<&UnevenShards>)> = advice
        .iter()
        .map(|advice| (advice.label.as_str(), advice.uneven.as_ref()))
        .collect();
    assert_eq!(
        uneven,
        [
            ("//a:timed_out", None),
            (
                "//a:uneven",
                Some(&UnevenShards {
                    slowest_seconds: 200,
                    even_seconds: 90,
                })
            ),
            ("//a:wants_more", None),
        ]
    );
    assert_eq!(advice[1].shard_count, None);
}
