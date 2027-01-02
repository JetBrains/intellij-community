//! Tests of a full run: the spawn of Bazel, the digest, the JSON payload and the BEP file.

use super::*;
use pretty_assertions::assert_eq;

fn green_run(cases: Vec<CaseSpec>) -> FakeRuntime {
    let fake = fake_sample_tree();
    fake.put_absolute(XML_PATH, &suite_xml(&suite("AgentThreadIdentityTest", cases)));
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[
            test_result_event(&AttemptSpec {
                xml: XML_PATH,
                ..attempt(CORE_LABEL)
            }),
            json!({"id": {"buildFinished": {}}, "finished": {"overallSuccess": true}}),
        ]),
    );
    fake
}

#[test]
fn a_full_run_spawns_bazel_once_digests_the_result_and_deletes_the_bep_file() {
    let fake = green_run(vec![case("a"), case("b")]);
    let outcome = run(&["AgentThreadIdentityTest"], &fake);
    let spawned = fake.spawned();
    assert_eq!(spawned.len(), 1);
    assert_eq!(spawned[0][..2], ["/bin/sh", &format!("{REPO_ROOT}/bazel.cmd")]);
    assert!(
        spawned[0]
            .iter()
            .any(|argument| argument == "--test_filter=com.intellij.sample.shared.core.AgentThreadIdentityTest"),
        "{:?}",
        spawned[0]
    );
    assert_eq!(outcome.exit_code, exit::GREEN);
    // The fake bazel takes 5 s, a short part, so the digest has no time line.
    assert_eq!(outcome.text, format!("PASS  2 tests  5.0s  {CORE_LABEL}"));
    // No payload without --json: stdout stays untouched for a caller that did not ask for one.
    assert_eq!(outcome.json, None);
    assert_eq!(fake.state().removed, [BEP_PATH]);
}

/// The `--json` payload is the stable contract.
#[test]
fn json_returns_a_structured_payload_alongside_the_digest() {
    let fake = fake_sample_tree();
    one_attempt(
        &fake,
        "FAILED",
        &suite_xml(&suite(
            "AgentThreadIdentityTest",
            vec![failing(
                "a",
                "org.opentest4j.AssertionFailedError",
                "boom",
                "\tat com.intellij.sample.shared.core.AgentThreadIdentityTest.a(X.kt:9)",
            )],
        )),
    );
    spawn_answers(&fake, 3, "");

    let outcome = run(&["AgentThreadIdentityTest", "--json"], &fake);
    assert_eq!(outcome.exit_code, exit::TEST_FAILED);
    assert!(outcome.text.starts_with("FAIL"), "the digest travels beside the payload");
    let payload = outcome.json.expect("--json builds a payload");
    assert_eq!((payload.status, payload.exit_code), (RunStatus::Fail, exit::TEST_FAILED));
    assert_eq!(payload.failures.len(), 1);
    assert_eq!(payload.failures[0].name, "a");
    assert!(
        payload.failures[0]
            .frames
            .first()
            .is_some_and(|frame| frame.contains("AgentThreadIdentityTest.a(X.kt:9)")),
        "{:?}",
        payload.failures[0].frames
    );

    // The payload has to round-trip, so a downstream skill can parse stdout unconditionally, and the empty
    // collections have to be `[]` rather than `null`, or every reader needs a null check.
    let decoded: serde_json::Value = serde_json::from_str(&serde_json::to_string(&payload).expect("encodes")).expect("decodes");
    assert_eq!(decoded["targets"][0]["label"], CORE_LABEL);
    assert_eq!(decoded["flaky"], json!([]));
    assert_eq!(decoded["errors"], json!([]));
    assert_eq!(decoded["shardTimeouts"], json!([]));
    assert_eq!(decoded["shardAdvice"], json!([]));
    // Every key of the published contract, in its published order, so a rename cannot pass unnoticed.
    let mut keys: Vec<&str> = decoded.as_object().expect("an object").keys().map(String::as_str).collect();
    keys.sort_unstable();
    let mut sorted_contract = [
        "status",
        "exitCode",
        "durationMs",
        "cachedTargets",
        "ranTargets",
        "targets",
        "failures",
        "flaky",
        "shardTimeouts",
        "errors",
        "shardAdvice",
        "degraded",
    ];
    sorted_contract.sort_unstable();
    assert_eq!(keys, sorted_contract);
    let wire = serde_json::to_string(&payload).expect("encodes");
    assert!(
        wire.starts_with(r#"{"status":"FAIL","exitCode":3,"durationMs":5000,"cachedTargets":0,"ranTargets":1,"targets":[{"label":"#),
        "{wire}"
    );
    let failure = decoded["failures"][0].as_object().expect("an object");
    for key in ["className", "name", "type", "message", "frames", "framesOmitted"] {
        assert!(failure.contains_key(key), "a failure has no {key:?}");
    }
    assert_eq!(
        serde_json::from_value::<JsonPayload>(decoded).expect("the payload reads back"),
        payload
    );
}

/// The digest goes to the caller and progress goes to stderr, which is what keeps `--json` stdout machine-clean. A
/// quiet run echoes no command line: the digest names the target, and the echo only grew a captured stderr. A
/// `--verbose` run echoes it, without the BEP path.
#[test]
fn the_command_line_is_echoed_to_stderr_only_in_a_verbose_run_and_never_to_stdout() {
    let fake = fake_sample_tree();
    fake.put_absolute(BEP_PATH, "");
    run(&["AgentThreadIdentityTest"], &fake);
    let state = fake.state();
    assert!(!state.stderr.iter().any(|line| line.starts_with("> bazel")), "{:?}", state.stderr);
    assert!(state.stdout.is_empty(), "{:?}", state.stdout);
    drop(state);

    let fake = fake_sample_tree();
    fake.put_absolute(BEP_PATH, "");
    run(&["AgentThreadIdentityTest", "--verbose"], &fake);
    let state = fake.state();
    assert!(
        state.stderr.iter().any(|line| line.starts_with("> bazel test ")),
        "{:?}",
        state.stderr
    );
    // The BEP path is a temporary file nobody can act on, and it would make every echo differ.
    assert!(
        !state.stderr.iter().any(|line| line.contains("--build_event_json_file")),
        "{:?}",
        state.stderr
    );
    assert!(state.stdout.is_empty(), "{:?}", state.stdout);
}

#[test]
fn a_bazel_that_cannot_even_start_is_infrastructure() {
    let fake = fake_sample_tree();
    fake.put_absolute(BEP_PATH, "");
    spawn_answers(&fake, 127, "bazel.cmd: not found");
    let outcome = run(&["AgentThreadIdentityTest"], &fake);
    assert_eq!(outcome.exit_code, exit::INFRA);
    assert!(outcome.text.contains("INFRA"), "{}", outcome.text);
    // INFRA is the one status where bazel's own words are the only evidence there is.
    assert!(
        fake.state().stderr.join("\n").contains("bazel.cmd: not found"),
        "{:?}",
        fake.state().stderr
    );
}

/// Passthrough args land last and win, so this flag used to redirect the events away from the file the wrapper then
/// parsed, reported as INFRA on a run that had in fact passed.
#[test]
fn a_passthrough_bep_path_is_adopted_rather_than_breaking_result_collection() {
    for passthrough in [
        &["--build_event_json_file=/tmp/mine.json"][..],
        &["--build_event_json_file", "/tmp/mine.json"][..],
    ] {
        let fake = fake_sample_tree();
        fake.put_absolute(XML_PATH, &suite_xml(&suite("AgentThreadIdentityTest", vec![case("a")])));
        fake.put_absolute(
            "/tmp/mine.json",
            &bep_lines(&[test_result_event(&AttemptSpec {
                xml: XML_PATH,
                ..attempt(CORE_LABEL)
            })]),
        );
        let mut argv = vec!["AgentThreadIdentityTest", "--"];
        argv.extend_from_slice(passthrough);
        let outcome = run(&argv, &fake);
        assert_eq!(outcome.exit_code, exit::GREEN, "{passthrough:?}: {}", outcome.text);
        assert!(outcome.text.contains("PASS  1 test"), "{}", outcome.text);
        // The file is the caller's, so it outlives the run.
        assert!(fake.state().removed.is_empty(), "{passthrough:?}");
    }
}

#[test]
fn the_bep_file_is_deleted_even_when_the_run_blows_up() {
    // No BEP file written at all: the reader sees nothing, and the cleanup must still happen.
    let fake = fake_sample_tree();
    spawn_answers(&fake, 1, "boom");
    run(&["AgentThreadIdentityTest"], &fake);
    assert_eq!(fake.state().removed, [BEP_PATH]);

    // And a run that unwinds: the guard runs on the panic's way out.
    struct Exploding(FakeRuntime);
    impl Runtime for Exploding {
        fn repo_root(&self) -> &Path {
            self.0.repo_root()
        }
        fn platform(&self) -> Platform {
            self.0.platform()
        }
        fn read_text_file(&self, path: &Path) -> std::io::Result<String> {
            self.0.read_text_file(path)
        }
        fn write_text_file(&self, path: &Path, text: &str) -> std::io::Result<()> {
            self.0.write_text_file(path, text)
        }
        fn read_lines(&self, _: &Path) -> Box<dyn Iterator<Item = String> + '_> {
            panic!("the BEP reader blew up")
        }
        fn read_dir(&self, path: &Path) -> std::io::Result<Vec<bt_core::runtime::DirEntry>> {
            self.0.read_dir(path)
        }
        fn revision_text(&self, revision: &str, path: &str) -> std::io::Result<Option<String>> {
            self.0.revision_text(revision, path)
        }
        fn merge_base(&self, revision: &str) -> std::io::Result<String> {
            self.0.merge_base(revision)
        }
        fn changed_paths(&self, commit: &str) -> std::io::Result<Vec<String>> {
            self.0.changed_paths(commit)
        }
        fn snapshot(&self, parent: &str) -> std::io::Result<String> {
            self.0.snapshot(parent)
        }
        fn paths_between(&self, from: &str, to: &str) -> std::io::Result<Vec<String>> {
            self.0.paths_between(from, to)
        }
        fn narrow_base(&self, base: &str, snapshot: &str, endings: &[&str]) -> std::io::Result<String> {
            self.0.narrow_base(base, snapshot, endings)
        }
        fn green_snapshot(&self) -> std::io::Result<Option<bt_core::runtime::Snapshot>> {
            self.0.green_snapshot()
        }
        fn set_green_snapshot(&self, commit: &str) -> std::io::Result<()> {
            self.0.set_green_snapshot(commit)
        }
        fn exists(&self, path: &Path) -> bool {
            self.0.exists(path)
        }
        fn spawn(&self, command: &[OsString], heartbeat: Option<bt_core::runtime::Heartbeat<'_>>) -> SpawnResult {
            self.0.spawn(command, heartbeat)
        }
        fn home_dir(&self) -> Option<PathBuf> {
            self.0.home_dir()
        }
        fn accio(&self, args: &[&str]) -> Result<String, Refusal> {
            self.0.accio(args)
        }
        fn temp_file(&self, prefix: &str) -> PathBuf {
            self.0.temp_file(prefix)
        }
        fn remove(&self, path: &Path) -> std::io::Result<()> {
            self.0.remove(path)
        }
        fn copy_file(&self, from: &Path, to: &Path) -> std::io::Result<()> {
            self.0.copy_file(from, to)
        }
        fn create_dir_all(&self, path: &Path) -> std::io::Result<()> {
            self.0.create_dir_all(path)
        }
        fn remove_dir_all(&self, path: &Path) -> std::io::Result<()> {
            self.0.remove_dir_all(path)
        }
        fn now_ms(&self) -> u64 {
            self.0.now_ms()
        }
        fn write(&self, text: &str) {
            self.0.write(text);
        }
        fn write_error(&self, text: &str) {
            self.0.write_error(text);
        }
    }
    let exploding = Exploding(fake_sample_tree());
    let unwound = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| execute(["AgentThreadIdentityTest"], &exploding)));
    assert!(unwound.is_err(), "the run was supposed to blow up");
    assert_eq!(exploding.0.state().removed, [BEP_PATH]);
}

/// A `#method` run that executes nothing has one known cause, and the digest has to name it: the reader's next
/// command is the class rerun, not a third guess at what went wrong.
#[test]
fn a_method_filtered_run_that_executes_nothing_names_the_method_filter() {
    let fake = fake_sample_tree();
    one_attempt(&fake, "FAILED", &suite_xml(&suite("AgentThreadIdentityTest", Vec::new())));
    spawn_answers(&fake, 3, "");
    let outcome = run(&["AgentThreadIdentityTest#no such method"], &fake);
    // Zero executed tests never read as green, whatever the runner did with the filter.
    assert_eq!(outcome.exit_code, exit::NO_TESTS, "{}", outcome.text);
    assert_mentions(&outcome.text, &["the #method filter matched no method"]);
    // The class-level run of the same class keeps the generic cause: nothing narrowed to a method there.
    let class_level = run(&["AgentThreadIdentityTest"], &fake);
    assert!(!class_level.text.contains("#method filter"), "{}", class_level.text);
}

/// A long run reports that it is still running, through the progress sink and never in the answer. A runtime
/// without a terminal, such as the captured stderr of an agent, gets no such line.
#[test]
fn the_heartbeat_reaches_stderr_as_a_progress_line_for_a_terminal_only() {
    let fake = green_run(vec![case("a")]);
    let outcome = run(&["AgentThreadIdentityTest"], &fake);
    assert!(
        fake.state().stderr.iter().any(|line| line == "  … still running, 30.0s elapsed"),
        "{:?}",
        fake.state().stderr
    );
    assert!(!outcome.text.contains("still running"), "{}", outcome.text);

    let fake = green_run(vec![case("a")]);
    fake.state().no_heartbeats = true;
    run(&["AgentThreadIdentityTest"], &fake);
    assert!(
        !fake.state().stderr.iter().any(|line| line.contains("still running")),
        "{:?}",
        fake.state().stderr
    );
}

#[test]
fn verbose_and_streaming_test_output_stream_live_once_without_heartbeat() {
    for argv in [
        &["AgentThreadIdentityTest", "--verbose"][..],
        &["AgentThreadIdentityTest", "--test_output=all"][..],
        &["AgentThreadIdentityTest", "--test_output=streamed"][..],
        &["AgentThreadIdentityTest", "--", "--test_output=all"][..],
        &["AgentThreadIdentityTest", "--", "--test_output", "streamed"][..],
    ] {
        let fake = green_run(vec![case("a")]);
        spawn_answers(&fake, 0, "first bazel line\nsecond bazel line");
        let outcome = run(argv, &fake);
        assert_eq!(outcome.exit_code, exit::GREEN, "{argv:?}: {}", outcome.text);
        let stderr = fake.state().stderr.join("\n");
        assert_eq!(stderr.matches("first bazel line").count(), 1, "{argv:?}:\n{stderr}");
        assert_eq!(stderr.matches("second bazel line").count(), 1, "{argv:?}:\n{stderr}");
        assert!(!stderr.contains("still running"), "{argv:?}:\n{stderr}");
    }

    // INFRA in streaming mode does not double-print the output tail.
    let fake = fake_sample_tree();
    fake.put_absolute(BEP_PATH, "");
    spawn_answers(&fake, 127, "bazel.cmd: not found");
    let outcome = run(&["AgentThreadIdentityTest", "--test_output=streamed"], &fake);
    assert_eq!(outcome.exit_code, exit::INFRA);
    let stderr = fake.state().stderr.join("\n");
    assert_eq!(stderr.matches("bazel.cmd: not found").count(), 1, "{stderr}");

    // `--test_output=errors` forwards the mode without overriding to summary, and stays in quiet buffered mode.
    let fake = green_run(vec![case("a")]);
    spawn_answers(&fake, 0, "quiet bazel line");
    let outcome = run(&["AgentThreadIdentityTest", "--test_output=errors"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN);
    let command = single_test_command(&fake);
    assert_mentions(&command, &["--test_output=errors"]);
    assert!(!command.contains("--test_output=summary"), "{command}");
    let stderr = fake.state().stderr.join("\n");
    assert!(!stderr.contains("quiet bazel line"), "{stderr}");
    assert!(stderr.contains("still running"), "{stderr}");
}

#[test]
fn native_bazel_flags_forward_to_bazel_test() {
    let fake = green_run(vec![case("a")]);
    let outcome = run(
        &[
            CORE_LABEL,
            "--nocache_test_results",
            "--test_env=FOO=1",
            "--test_filter=local_ahp_tests::",
            "--unsharded",
        ],
        &fake,
    );
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert_mentions(
        &single_test_command(&fake),
        &[
            "--cache_test_results=no",
            "--test_env=FOO=1",
            "--test_filter=local_ahp_tests::",
            "--test_sharding_strategy=disabled",
        ],
    );
}

#[test]
fn multi_target_runs_inject_adaptive_local_test_jobs_outside_ci() {
    let fake = fake_sample_tree();
    fake.state().host_cpus = Some(20);
    let outcome = run(&["--lane", "fast", "--dry-run"], &fake);
    assert_eq!(outcome.exit_code, exit::GREEN, "{}", outcome.text);
    assert_mentions(&outcome.text, &["--local_test_jobs=16"]);

    // CI keeps its own `--local_test_jobs` policy.
    fake.state().is_ci = true;
    let ci_outcome = run(&["--lane", "fast", "--dry-run"], &fake);
    assert_eq!(ci_outcome.exit_code, exit::GREEN, "{}", ci_outcome.text);
    assert!(!ci_outcome.text.contains("--local_test_jobs"), "{}", ci_outcome.text);

    // A single-target run never injects `--local_test_jobs`.
    fake.state().is_ci = false;
    let single_outcome = run(&["AgentThreadIdentityTest", "--dry-run"], &fake);
    assert_eq!(single_outcome.exit_code, exit::GREEN, "{}", single_outcome.text);
    assert!(!single_outcome.text.contains("--local_test_jobs"), "{}", single_outcome.text);
}

/// `--runs N` repeats a class in one JVM without the test cache, and the digest counts the failed runs of each test:
/// a test that also passed makes the run FLAKY, with the exit code of a failed run.
#[test]
fn a_repeated_run_reports_the_failed_runs_of_each_test_and_is_flaky_when_a_run_passed() {
    let fake = fake_sample_tree();
    let green = suite_xml(&suite(FAILED_CLASS, vec![case("stable"), case("shaky")]));
    let red = suite_xml(&suite(
        FAILED_CLASS,
        vec![
            case("stable"),
            failing("shaky", "E", "boom", "\tat com.intellij.sample.X.y(X.kt:1)"),
        ],
    ));
    fake.put_absolute("/exec/testlogs/r1/test.xml", &green);
    fake.put_absolute("/exec/testlogs/r2/test.xml", &red);
    fake.put_absolute("/exec/testlogs/r3/test.xml", &red);
    let event = |run: i64, status: &'static str, xml: &'static str| {
        test_result_event(&AttemptSpec {
            run,
            status,
            xml,
            ..attempt(CORE_LABEL)
        })
    };
    fake.put_absolute(
        BEP_PATH,
        &bep_lines(&[
            event(1, "PASSED", "/exec/testlogs/r1/test.xml"),
            event(2, "FAILED", "/exec/testlogs/r2/test.xml"),
            event(3, "FAILED", "/exec/testlogs/r3/test.xml"),
        ]),
    );
    spawn_answers(&fake, 3, "");
    let outcome = run(&["AgentThreadIdentityTest", "--runs", "3"], &fake);
    let command = single_test_command(&fake);
    assert_mentions(
        &command,
        &["--runs_per_test=3", "--cache_test_results=no", "--test_sharding_strategy=disabled"],
    );
    assert_eq!(outcome.exit_code, exit::TEST_FAILED, "{}", outcome.text);
    assert_mentions(
        &outcome.text,
        &[
            "FLAKY  1 of 2 tests  3 runs  ",
            "1) AgentThreadIdentityTest#shaky  failed 2/3",
            "rerun  ",
        ],
    );
    assert_eq!(
        outcome
            .text
            .lines()
            .filter(|line| line.starts_with("1) ") || line.starts_with("2) "))
            .count(),
        1,
        "one entry a test:\n{}",
        outcome.text
    );
}

/// A run with many failures gives a digest within the bound, and the whole digest is in `digest.txt` of the run
/// directory, which the `more` line names. `--verbose` keeps the whole digest on the stderr.
#[test]
fn a_digest_over_the_bound_goes_to_the_run_directory_and_the_stderr_gets_its_head_and_tail() {
    let many_failures = || {
        let cases: Vec<CaseSpec> = (1..=50)
            .map(|position| failing(&format!("case{position}"), "E", "boom", "\tat com.intellij.sample.X.y(X.kt:1)"))
            .collect();
        let fake = fake_sample_tree();
        one_attempt(&fake, "FAILED", &suite_xml(&suite(FAILED_CLASS, cases)));
        spawn_answers(&fake, 3, "");
        fake
    };
    let fake = many_failures();
    let outcome = run(&["AgentThreadIdentityTest", "--max-failures", "50"], &fake);
    assert_eq!(outcome.exit_code, exit::TEST_FAILED);
    assert!(outcome.text.lines().count() <= DIGEST_MAX_LINES, "{}", outcome.text);
    let whole = outcome
        .text
        .lines()
        .find_map(|line| line.strip_prefix("more   ")?.split_once("  ").map(|(path, _)| path.to_owned()))
        .unwrap_or_else(|| panic!("no more line in:\n{}", outcome.text));
    assert!(whole.starts_with("out/bt-runs/") && whole.ends_with("/digest.txt"), "{whole}");
    let kept = fake
        .state()
        .files
        .get(&format!("{REPO_ROOT}/{whole}"))
        .cloned()
        .expect("the whole digest is kept");
    assert!(kept.lines().count() > DIGEST_MAX_LINES, "{kept}");
    assert!(kept.contains("50) AgentThreadIdentityTest#case50"), "{kept}");
    assert!(outcome.text.contains("\nrerun  "), "{}", outcome.text);

    let fake = many_failures();
    let outcome = run(&["AgentThreadIdentityTest", "--max-failures", "50", "--verbose"], &fake);
    assert!(outcome.text.lines().count() > DIGEST_MAX_LINES, "{}", outcome.text);
    assert!(!outcome.text.contains("\nmore   "), "{}", outcome.text);
}
