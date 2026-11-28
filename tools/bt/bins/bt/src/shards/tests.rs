use pretty_assertions::assert_eq;
use serde_json::json;

use super::*;
use crate::execute::execute;
use bt_core::fake::{AttemptSpec, FakeRuntime, REPO_ROOT, attempt, bep_lines, refusal, test_result_event};
use bt_core::result::INTERRUPTED_DETAIL;
use bt_core::runtime::SpawnResult;

const LABEL: &str = "//plugins/air/x:x-tests_test";
const FILE: &str = "plugins/air/x/x-tests_test.class-weights.tsv";
const BEP_PATH: &str = "/tmp/air-bazel-test-bep.json";
const HEADER: &str = "# Share of the class time of //plugins/air/x:x-tests_test, in percent, for its heavy test classes. Written by: bt shards --write //plugins/air/x:x-tests_test\n";

/// A test.xml with one suite per class and its seconds.
fn report(suites: &[(&str, f64)]) -> String {
    let body: String = suites
        .iter()
        .map(|(name, seconds)| format!(r#"<testsuite name="{name}" tests="1" time="{seconds}"/>"#))
        .collect();
    format!("<testsuites>{body}</testsuites>")
}

/// A checkout with the packages of the tests, whose `bazel test` writes no file of its own.
fn checkout() -> FakeRuntime {
    let fake = FakeRuntime::new([
        ("community/MODULE.bazel", ""),
        ("plugins/air/x/BUILD.bazel", ""),
        ("plugins/air/y/BUILD.bazel", ""),
    ]);
    fake.state().spawn_result = SpawnResult::default();
    fake
}

/// One shard of a target in the BEP of the run, with its report at `xml`, or with no report for `None`.
struct Shard {
    label: &'static str,
    shard: i64,
    status: &'static str,
    cached: bool,
    xml: Option<String>,
}

fn shard(label: &'static str, shard: i64, xml: String) -> Shard {
    Shard {
        label,
        shard,
        status: "PASSED",
        cached: false,
        xml: Some(xml),
    }
}

/// Writes the BEP of a run of these shards, and the reports of the shards.
fn run_with(fake: &FakeRuntime, shards: &[Shard]) {
    let mut events = Vec::new();
    for (index, spec) in shards.iter().enumerate() {
        let xml: &'static str = Box::leak(format!("/exec/testlogs/{index}/test.xml").into_boxed_str());
        if let Some(text) = &spec.xml {
            fake.put_absolute(xml, text);
        }
        events.push(test_result_event(&AttemptSpec {
            shard: spec.shard,
            status: spec.status,
            cached: spec.cached,
            xml,
            ..attempt(spec.label)
        }));
    }
    fake.put_absolute(BEP_PATH, &bep_lines(&events));
}

fn shards(argv: &[&str], fake: &FakeRuntime) -> Outcome {
    let mut full = vec!["shards"];
    full.extend_from_slice(argv);
    execute(full, fake).unwrap_or_else(|failure| panic!("{argv:?} refused: {failure:?}"))
}

fn file(fake: &FakeRuntime, relative: &str) -> Option<String> {
    fake.state().files.get(&format!("{REPO_ROOT}/{relative}")).cloned()
}

/// The lines of the targets, after the digest of the run.
fn target_lines(outcome: &Outcome) -> Vec<&str> {
    outcome
        .text
        .lines()
        .filter(|line| {
            ["wrote ", "same ", "would ", "add ", "refuse ", "skip "]
                .iter()
                .any(|start| line.starts_with(start))
        })
        .collect()
}

/// The command runs the target as a bt run without a filter and without the test cache, and the file holds the share of
/// each top-level class of at least 2.5 % of an even shard, in the order of the names. A nested class counts in its
/// top-level class.
#[test]
fn a_run_writes_the_heavy_top_level_classes_of_each_sharded_target() {
    let fake = checkout();
    run_with(
        &fake,
        &[
            shard(
                LABEL,
                1,
                report(&[("com.b.Second", 50.0), ("com.b.Second$Inner", 9.0), ("com.a.Light", 1.0)]),
            ),
            shard(LABEL, 2, report(&[("com.a.First$Only", 30.0), ("com.c.Split", 19.0)])),
        ],
    );
    let outcome = shards(&["--write", LABEL], &fake);

    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    let test = fake.spawned().iter().map(|argv| argv.join(" ")).collect::<Vec<_>>().join("\n");
    assert!(
        test.contains(" test ") && test.contains(" --cache_test_results=no ") && test.ends_with(LABEL),
        "{test}"
    );
    assert!(
        !test.contains("--test_sharding_strategy") && !test.contains("--test_filter"),
        "{test}"
    );
    assert_eq!(
        file(&fake, FILE),
        Some(format!("{HEADER}30.00\tcom.a.First\n50.00\tcom.b.Second\n19.00\tcom.c.Split\n"))
    );
    assert_eq!(
        target_lines(&outcome),
        [
            &*format!("wrote  {FILE}  (3 classes of 2 shards: 0 changed, 3 entered, 0 left)"),
            "add    class_weights = \"x-tests_test.class-weights.tsv\" to the jps_test call of x-tests_test in plugins/air/x/BUILD.bazel",
        ]
    );

    // the same run gives the same bytes, and bt writes no file whose text stays
    fake.state().write_failures.insert(format!("{REPO_ROOT}/{FILE}"));
    let again = shards(&["--write", LABEL], &fake);
    assert_eq!(
        target_lines(&again),
        [&*format!("same   {FILE}  (3 classes of 2 shards: 0 changed, 0 entered, 0 left)")]
    );
}

/// A refused target does not stop the others. Each gets its line, by label, and the exit is 3 at the end. A failed test
/// in a shard that wrote its report does not refuse its target. For a pattern, one line counts the targets of one
/// shard.
#[test]
fn each_target_gets_a_line_and_a_refusal_fails_the_command_at_the_end() {
    let fake = checkout();
    let timed_out = format!(
        r#"<testsuites><testsuite name="com.T" tests="1" time="300"><testcase classname="com.T" name="t"><failure><![CDATA[{INTERRUPTED_DETAIL}]]></failure></testcase></testsuite></testsuites>"#
    );
    let failed = r#"<testsuites><testsuite name="com.F" tests="1" failures="1" time="50"><testcase classname="com.F" name="f"><failure message="boom">at x</failure></testcase></testsuite></testsuites>"#;
    run_with(
        &fake,
        &[
            shard("//plugins/air/x:a_test", 1, report(&[("com.A", 40.0)])),
            Shard {
                status: "FAILED",
                ..shard("//plugins/air/x:a_test", 2, failed.to_owned())
            },
            shard("//plugins/air/x:b_test", 1, report(&[("com.B", 40.0)])),
            Shard {
                status: "TIMEOUT",
                ..shard("//plugins/air/x:b_test", 2, timed_out)
            },
            shard("//plugins/air/x:c_test", 1, report(&[("com.C", 40.0)])),
            Shard {
                xml: None,
                ..shard("//plugins/air/x:c_test", 2, String::new())
            },
            shard("//plugins/air/x:d_test", 1, report(&[("com.D", 40.0)])),
            shard("//plugins/air/x:d_test", 2, report(&[("com.D", 40.0)])),
            shard("//plugins/air/x:e_test", 1, report(&[("com.E", 300.0)])),
            shard("//plugins/air/x:e2_test", 1, report(&[("com.E2", 300.0)])),
            Shard {
                cached: true,
                ..shard("//plugins/air/x:g_test", 1, report(&[("com.G1", 40.0)]))
            },
            shard("//plugins/air/x:g_test", 2, report(&[("com.G2", 40.0)])),
            shard("//plugins/air/x:f_test", 1, report(&[("com.F1", 0.0)])),
            shard("//plugins/air/x:f_test", 2, report(&[("com.F2", 0.0)])),
        ],
    );
    let outcome = shards(&["--write", "//plugins/air/x:all"], &fake);

    assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{}", outcome.text);
    assert_eq!(
        target_lines(&outcome),
        [
            "wrote  plugins/air/x/a_test.class-weights.tsv  (2 classes of 2 shards: 0 changed, 2 entered, 0 left; 1 failed tests, whose shards wrote their reports, so their shares count)",
            "add    class_weights = \"a_test.class-weights.tsv\" to the jps_test call of a_test in plugins/air/x/BUILD.bazel",
            "refuse //plugins/air/x:b_test: a shard timed out, so its report misses the classes after the timeout",
            "refuse //plugins/air/x:c_test: 1 of its 2 shards wrote no report of the runner, so the shares miss classes",
            "refuse //plugins/air/x:d_test: the reports of two shards name com.D, so the split ran a class twice",
            "skip   //plugins/air/x:f_test: its classes took no time in the run, so it needs no file",
            "refuse //plugins/air/x:g_test: 1 of its 2 shards came from the test cache, which holds the times of another load",
            "skip   2 targets of one shard, which need no file",
        ]
    );
    assert!(file(&fake, "plugins/air/x/b_test.class-weights.tsv").is_none());
}

/// A label of `@community` writes into `community/` of an ultimate root. A target that did not build is refused.
#[test]
fn a_community_target_writes_into_community_and_an_unbuilt_target_is_refused() {
    let fake = checkout();
    let report_of = |name: &str| report(&[(name, 5.0)]);
    let xml_one: &'static str = "/exec/testlogs/t1/test.xml";
    let xml_two: &'static str = "/exec/testlogs/t2/test.xml";
    fake.put_absolute(xml_one, &report_of("com.T"));
    fake.put_absolute(xml_two, &report_of("com.U"));
    let event = |shard: i64, xml: &'static str| {
        test_result_event(&AttemptSpec {
            shard,
            xml,
            ..attempt("@@community+//tools/t:t_test")
        })
    };
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[
            event(1, xml_one),
            event(2, xml_two),
            json!({"id": {"targetCompleted": {"label": "//plugins/air/y:broken_test"}}, "completed": {}}),
        ]),
    );
    let outcome = shards(&["--write", "//community/tools/t:t_test", "//plugins/air/y:broken_test"], &fake);

    assert!(
        file(&fake, "community/tools/t/t_test.class-weights.tsv")
            .unwrap_or_default()
            .starts_with("# Share of the class time of @community//tools/t:t_test, in percent, "),
        "{}",
        outcome.text
    );
    assert!(
        target_lines(&outcome).contains(&"refuse //plugins/air/y:broken_test: it did not build"),
        "{}",
        outcome.text
    );
}

/// `--dry-run` runs the targets and writes nothing.
#[test]
fn a_dry_run_runs_and_writes_nothing() {
    let fake = checkout();
    run_with(
        &fake,
        &[
            shard(LABEL, 1, report(&[("com.A", 40.0)])),
            shard(LABEL, 2, report(&[("com.B", 40.0)])),
        ],
    );
    let outcome = shards(&["--write", LABEL, "--dry-run"], &fake);
    assert_eq!(fake.spawned().len(), 1);
    assert_eq!(
        target_lines(&outcome)[0],
        format!("would  {FILE}  (2 classes of 2 shards: 0 changed, 2 entered, 0 left)")
    );
    assert_eq!(file(&fake, FILE), None);
}

/// A filter, a shard count and another host would give other seconds or another place for the files, so they are
/// refused before the run, as are a missing `--write` and a value that is no target pattern.
#[test]
fn the_command_refuses_what_changes_the_run() {
    let fake = checkout();
    for (argv, reason) in [
        (&["--write", LABEL, "--filter", "com.A"][..], "takes no --filter"),
        (&["--write", LABEL, "--shards", "1"][..], "takes no --shards"),
        (
            &["--write", LABEL, "--host", "studio"][..],
            "takes no --host, because it writes each file in the checkout where the run is",
        ),
        (&[LABEL][..], "--write"),
        (&["--write"][..], ""),
        (&["--write", "plugins/air/x"][..], "a target pattern starts with // or @"),
    ] {
        let mut full = vec!["shards"];
        full.extend_from_slice(argv);
        let failure = refusal(execute(full, &fake));
        assert_eq!(failure.exit, exit::USAGE, "{argv:?}");
        assert!(failure.message.contains(reason), "{argv:?}: {}", failure.message);
    }
    assert!(fake.spawned().is_empty(), "{:?}", fake.spawned());
    assert_eq!(shards(&["--help"], &fake).exit_code, exit::GREEN);
}

/// The file on the disk takes part in the write, and `--fresh` ignores it. A line that is no row is refused, so a hand
/// edit is not lost.
#[test]
fn a_write_merges_with_the_file_on_the_disk_unless_fresh() {
    let fake = checkout();
    run_with(
        &fake,
        &[
            shard(LABEL, 1, report(&[("com.A", 12.0)])),
            shard(LABEL, 2, report(&[("com.B", 40.0)])),
        ],
    );
    fake.put(FILE, &format!("{HEADER}20.00\tcom.A\n80.00\tcom.B\n"));
    let merged = shards(&["--write", LABEL], &fake);
    assert_eq!(
        target_lines(&merged),
        [&*format!("same   {FILE}  (2 classes of 2 shards: 0 changed, 0 entered, 0 left)")]
    );

    let fresh = shards(&["--write", LABEL, "--fresh"], &fake);
    assert_eq!(
        target_lines(&fresh),
        [&*format!("wrote  {FILE}  (2 classes of 2 shards: 2 changed, 0 entered, 0 left)")]
    );
    assert_eq!(file(&fake, FILE), Some(format!("{HEADER}23.07\tcom.A\n76.92\tcom.B\n")));

    for (rows, reason) in [
        (
            "ten\tcom.A",
            "line 2 is no row `<percent with two decimals, at most 100.00><TAB><class>`",
        ),
        (
            "12\tcom.A",
            "line 2 is no row `<percent with two decimals, at most 100.00><TAB><class>`",
        ),
        (
            "12.3\tcom.A",
            "line 2 is no row `<percent with two decimals, at most 100.00><TAB><class>`",
        ),
        (
            "12.345\tcom.A",
            "line 2 is no row `<percent with two decimals, at most 100.00><TAB><class>`",
        ),
        (
            "12.34\t",
            "line 2 is no row `<percent with two decimals, at most 100.00><TAB><class>`",
        ),
        (
            "100.01\tcom.A",
            "line 2 is no row `<percent with two decimals, at most 100.00><TAB><class>`",
        ),
        (
            "99999999999999999999.00\tcom.A",
            "line 2 is no row `<percent with two decimals, at most 100.00><TAB><class>`",
        ),
        ("10.00\tcom.A\n10.00\tcom.A", "line 3 names com.A a second time"),
        ("60.00\tcom.A\n50.00\tcom.B", "the rows up to line 3 sum to more than 100 %"),
    ] {
        fake.put(FILE, &format!("{HEADER}{rows}\n"));
        let outcome = shards(&["--write", LABEL], &fake);
        assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{rows}");
        assert_eq!(
            target_lines(&outcome),
            [&*format!(
                "refuse {LABEL}: {FILE}: {reason}; fix the file, or pass --fresh to write it from the run alone"
            )],
            "{rows}"
        );
    }

    // a failed write is a refusal of its target too
    fake.put(FILE, &format!("{HEADER}10.00\tcom.A\n"));
    fake.state().write_failures.insert(format!("{REPO_ROOT}/{FILE}"));
    let failed = shards(&["--write", LABEL], &fake);
    assert_eq!(failed.exit_code, exit::TEST_FAILED);
    assert!(
        target_lines(&failed)[0].starts_with(&format!("refuse {LABEL}: cannot write {FILE}: ")),
        "{}",
        failed.text
    );
}

/// The merge keeps a row of the file whose share stays within the factor. When the kept rows and the new rows sum to more
/// than 100 %, every row comes from the run, and the line says so. The rows of the run then sum to at most 100 %, also
/// where rounding half up would give 50.01, 40.01 and 9.99.
#[test]
fn a_merge_above_one_hundred_percent_takes_every_row_from_the_run() {
    let fake = checkout();
    run_with(
        &fake,
        &[
            shard(LABEL, 1, report(&[("com.A", 50006.0)])),
            shard(LABEL, 2, report(&[("com.B", 40006.0), ("com.C", 9988.0)])),
        ],
    );
    fake.put(FILE, &format!("{HEADER}70.00\tcom.A\n25.00\tcom.B\n"));
    let outcome = shards(&["--write", LABEL], &fake);
    assert_eq!(
        target_lines(&outcome),
        [&*format!(
            "wrote  {FILE}  (3 classes of 2 shards: 2 changed, 1 entered, 0 left; the merged rows summed to more than 100 %, so every row comes from the run)"
        )]
    );
    assert_eq!(
        file(&fake, FILE),
        Some(format!("{HEADER}50.00\tcom.A\n40.00\tcom.B\n9.98\tcom.C\n"))
    );
}

/// The exit is never below the exit of the run: a red run writes its files and exits 3. A run that Bazel ended without a
/// verdict writes nothing, refuses each target, and exits 6. A target with fewer reports than the shard count of its
/// report paths is refused, as after an interrupt.
#[test]
fn the_exit_follows_the_run_and_an_unfinished_run_writes_nothing() {
    let failed = r#"<testsuites><testsuite name="com.B" tests="1" failures="1" time="40"><testcase classname="com.B" name="b"><failure message="boom">at x</failure></testcase></testsuite></testsuites>"#;
    let fake = checkout();
    run_with(
        &fake,
        &[
            shard(LABEL, 1, report(&[("com.A", 40.0)])),
            Shard {
                status: "FAILED",
                ..shard(LABEL, 2, failed.to_owned())
            },
        ],
    );
    let red = shards(&["--write", LABEL], &fake);
    assert_eq!(red.exit_code, exit::TEST_FAILED, "{}", red.text);
    assert!(file(&fake, FILE).is_some(), "{}", red.text);

    let fake = checkout();
    run_with(
        &fake,
        &[
            shard(LABEL, 1, report(&[("com.A", 40.0)])),
            shard(LABEL, 2, report(&[("com.B", 40.0)])),
        ],
    );
    fake.state().spawn_result = SpawnResult {
        exit_code: 8,
        output: "interrupted".to_owned(),
    };
    let interrupted = shards(&["--write", LABEL], &fake);
    assert_eq!(interrupted.exit_code, exit::INFRA, "{}", interrupted.text);
    assert_eq!(
        target_lines(&interrupted),
        [&*format!(
            "refuse {LABEL}: the run ended without a verdict of bazel (exit 8), so its reports can miss classes"
        )]
    );
    assert_eq!(file(&fake, FILE), None);

    let fake = checkout();
    for (shard, class) in [(1, "com.A"), (2, "com.B")] {
        fake.put_absolute(&format!("/exec/testlogs/x/shard_{shard}_of_3/test.xml"), &report(&[(class, 40.0)]));
    }
    let event = |shard: i64, xml: &'static str| {
        test_result_event(&AttemptSpec {
            shard,
            xml,
            ..attempt(LABEL)
        })
    };
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[
            event(1, "/exec/testlogs/x/shard_1_of_3/test.xml"),
            event(2, "/exec/testlogs/x/shard_2_of_3/test.xml"),
        ]),
    );
    let early = shards(&["--write", LABEL], &fake);
    assert_eq!(early.exit_code, exit::TEST_FAILED, "{}", early.text);
    assert_eq!(
        target_lines(&early),
        [&*format!("refuse {LABEL}: 2 of its 3 shards reported, so the run ended early")]
    );
}

/// The merge of recorded rows with a run of two shards whose classes take these seconds. The seconds sum to 10 000, so
/// the seconds of a class are its share in hundredths of a percent, exactly.
fn merge(recorded: &[(&str, u64)], run: &[(&'static str, f64)]) -> (Vec<(String, u64)>, (usize, usize, usize)) {
    let recorded: BTreeMap<String, u64> = recorded.iter().map(|(class, share)| ((*class).to_owned(), *share)).collect();
    let run: BTreeMap<&str, f64> = run.iter().copied().collect();
    assert!(
        (run.values().sum::<f64>() - 10_000.0).abs() < f64::EPSILON,
        "the seconds of the test sum to 10 000"
    );
    let rows = merge_rows(&recorded, &run, 2);
    let counts = RowCounts::of(&recorded, &rows);
    (rows.into_iter().collect(), (counts.changed, counts.entered, counts.left))
}

/// A recorded row keeps its value while the new share stays within a factor of 1.5, both edges included. It changes
/// outside it, and it leaves when its class is gone from the run or falls below the entry share over 1.5: for two
/// shards, 1.25 % over 1.5.
#[test]
fn a_write_keeps_the_rows_whose_shares_stay_within_the_factor() {
    let (rows, counts) = merge(
        &[
            ("com.Kept", 1000),
            ("com.KeptHigh", 1000),
            ("com.KeptLow", 300),
            ("com.Changed", 1000),
            ("com.Gone", 1000),
            ("com.Faded", 200),
            ("com.Stays", 100),
            ("com.FallsLow", 300),
        ],
        &[
            ("com.Kept", 1490.0),
            ("com.KeptHigh", 1500.0),
            ("com.KeptLow", 200.0),
            ("com.Changed", 1560.0),
            ("com.Faded", 83.0),
            ("com.Stays", 84.0),
            ("com.FallsLow", 90.0),
            ("com.Rest", 4993.0),
        ],
    );
    let rows: Vec<(&str, u64)> = rows.iter().map(|(class, share)| (class.as_str(), *share)).collect();
    assert_eq!(
        rows,
        [
            ("com.Changed", 1560),
            // the ratio 0.3 is outside the factor, and 0.90 % is not below the leave edge of 0.83 %
            ("com.FallsLow", 90),
            ("com.Kept", 1000),
            ("com.KeptHigh", 1000),
            ("com.KeptLow", 300),
            ("com.Rest", 4993),
            ("com.Stays", 100),
        ]
    );
    assert_eq!(counts, (2, 1, 2));
}

/// A class without a row enters at 2.5 % of an even shard or more, 1.25 % for two shards, by its exact share. Its row
/// holds the share rounded down to hundredths.
#[test]
fn a_class_enters_at_its_share_of_an_even_shard() {
    let (rows, counts) = merge(
        &[],
        &[
            ("com.Below", 124.75),
            ("com.AtEntry", 125.0),
            ("com.Half", 200.5),
            ("com.Quarter", 200.25),
            ("com.Rest", 9349.5),
        ],
    );
    let rows: Vec<(&str, u64)> = rows.iter().map(|(class, share)| (class.as_str(), *share)).collect();
    assert_eq!(
        rows,
        [("com.AtEntry", 125), ("com.Half", 200), ("com.Quarter", 200), ("com.Rest", 9349)]
    );
    assert_eq!(counts, (0, 4, 0));
    assert_eq!(
        rows_text(
            "//p:t",
            &[("com.A".to_owned(), 5), ("com.B".to_owned(), 9350)].into_iter().collect()
        ),
        "# Share of the class time of //p:t, in percent, for its heavy test classes. Written by: bt shards --write //p:t\n0.05\tcom.A\n93.50\tcom.B\n"
    );
}

/// Rounded half away from zero, the shares 20.006, 30.006 and 49.988 % would give rows of 100.01 %. Rounded down, the
/// rows of a run sum to at most 100 %, so bt never writes a file that it refuses to read.
#[test]
fn the_rows_of_a_run_sum_to_at_most_one_hundred_percent() {
    let run: BTreeMap<&str, f64> = [("com.A", 20_006.0), ("com.B", 30_006.0), ("com.C", 49_988.0)]
        .into_iter()
        .collect();
    let rows = merge_rows(&BTreeMap::new(), &run, 2);
    let shares: Vec<(&str, u64)> = rows.iter().map(|(class, share)| (class.as_str(), *share)).collect();
    assert_eq!(shares, [("com.A", 2000), ("com.B", 3000), ("com.C", 4998)]);
    let text = rows_text("//p:t", &rows);
    assert_eq!(parse_rows(&text), Ok(rows));
}
