//! The project run: the highlighted gate and the class counts before each anchor.

use pretty_assertions::assert_eq;

use super::*;

fn counts(pairs: &[(&str, u64)]) -> BTreeMap<String, u64> {
    pairs.iter().map(|(name, count)| ((*name).to_owned(), *count)).collect()
}

#[test]
fn a_project_run_passes_the_highlighted_gate_without_a_fus_log() {
    let (_dir, session) = fixture_session();
    assert_eq!(
        RunId::parse("project-run-01"),
        Some(RunId {
            arm: Arm::PROJECT,
            kind: RunKind::Measured,
            index: 1
        })
    );
    let record = collect(&session.join("project-run-01"), &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(record.reason, None);
    assert_eq!(record.notes, vec!["no fus.jsonl".to_owned()]);
    let metric = |name: &str| record.metrics.get(name).copied();
    assert_eq!(
        metric(EDITOR_HIGHLIGHTED),
        Some(2950.0),
        "the span of the trace wins over the report"
    );
    assert_eq!(metric("editor restoring till paint"), Some(620.0));
    assert_eq!(metric("editor restoring"), Some(180.5));
    assert_eq!(metric("project frame creating"), Some(218.1));
    assert_eq!(metric(WELCOME_BECAME_VISIBLE), None);
}

/// The class-load log gives the counts by source. With the plugin log it gives the owners, and with the report the
/// counts before each anchor: the anchor plus `jvm.loadingTime`, 358 ms, on the JVM clock.
#[test]
fn a_project_run_counts_the_classes_of_the_jvm_log_before_each_anchor() {
    let (_dir, session) = fixture_session();
    let record = collect(&session.join("project-run-01"), &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(record.reason, None);
    let classes: BTreeMap<&str, f64> = record
        .metrics
        .iter()
        .filter(|(metric, _)| metric.starts_with("classes."))
        .map(|(metric, value)| (metric.as_str(), *value))
        .collect();
    assert_eq!(
        classes,
        BTreeMap::from([
            (CLASSES_NAMED, 26.0),
            (CLASSES_HIDDEN, 3.0),
            (CLASSES_JDK, 5.0),
            (CLASSES_JAR, 2.0),
            (CLASSES_PLATFORM, 8.0),
            (CLASSES_PLUGINS, 11.0),
            ("classes.named@editor highlighting completed", 20.0),
            ("classes.named@quit", 25.0),
            ("classes.edt@editor highlighting completed", 6.0),
            ("classes.edt@quit", 7.0),
        ])
    );
    assert_eq!(record.metrics.get("pluginClasses"), Some(&43.0));
    assert_eq!(record.class_maps.classes_by_plugin.get(MARKDOWN), Some(&3));
    assert_eq!(record.class_maps.classes_by_plugin.values().sum::<u64>(), 11);
    assert_eq!(
        record
            .class_maps
            .classes_by_loader
            .iter()
            .find(|loader| loader.module.as_deref() == Some("intellij.markdown.core"))
            .map(|loader| loader.classes),
        Some(1)
    );
    assert_eq!(
        record.class_maps.classes_by_plugin_at.keys().collect::<Vec<_>>(),
        ["editor highlighting completed", "quit"]
    );
    assert_eq!(
        record.class_maps.classes_by_plugin_at.get(EDITOR_HIGHLIGHTED),
        Some(&counts(&[
            ("com.intellij", 2),
            ("com.jetbrains.performancePlugin", 1),
            (MARKDOWN, 3)
        ]))
    );
}

/// The log of `run` without the line of the main class.
fn remove_main_class(run: &Path) {
    let log = std::fs::read_to_string(run.join("class-load.log")).expect("a log");
    let kept: String = log
        .lines()
        .filter(|line| !line.contains("com.intellij.idea.Main "))
        .map(|line| format!("{line}\n"))
        .collect();
    std::fs::write(run.join("class-load.log"), kept).expect("a log");
}

/// A bound moves with the load of the main class, the start of the process clock on the JVM clock. `jvm.loadingTime`
/// does not move it while the log has the main class.
#[test]
fn the_anchor_counts_move_with_the_main_class() {
    let (_dir, session) = fixture_session();
    let run = session.join("project-run-01");
    let log = std::fs::read_to_string(run.join("class-load.log")).expect("a log");
    let report = std::fs::read_to_string(run.join("startup-stats.json")).expect("a report");
    let at_highlighting = |main_uptime: &str, loading_time: &str| {
        let main = "[class,load] com.intellij.idea.Main ";
        let shifted = log.replace(&format!("[0.358s][4355 ]{main}"), &format!("[{main_uptime}][4355 ]{main}"));
        std::fs::write(run.join("class-load.log"), shifted).expect("a log");
        let report = report.replace(r#""loadingTime":358"#, &format!(r#""loadingTime":{loading_time}"#));
        std::fs::write(run.join("startup-stats.json"), report).expect("a report");
        let record = collect(&run, &id(Arm::PROJECT), LaunchFacts::default());
        let markdown = record
            .class_maps
            .classes_by_plugin_at
            .get(EDITOR_HIGHLIGHTED)
            .and_then(|counts| counts.get(MARKDOWN).copied());
        (
            record.metrics.get("classes.named@editor highlighting completed").copied(),
            markdown,
            record.metrics.get(JVM_PROCESS_START).copied(),
        )
    };
    assert_eq!(at_highlighting("0.358s", "358"), (Some(20.0), Some(3), Some(358.0)));
    assert_eq!(
        at_highlighting("0.358s", "0"),
        (Some(20.0), Some(3), Some(358.0)),
        "jvm.loadingTime is no anchor while the log has the main class"
    );
    assert_eq!(
        at_highlighting("0.000s", "358"),
        (Some(18.0), Some(2), Some(0.0)),
        "the bound is 2950 ms on the JVM clock"
    );
    assert_eq!(
        at_highlighting("1.000s", "358"),
        (Some(22.0), Some(3), Some(1000.0)),
        "the bound is 3950 ms on the JVM clock"
    );
}

/// A log without the main class takes `jvm.loadingTime` of the report as the start of the process clock, with a note.
#[test]
fn a_log_without_the_main_class_takes_the_loading_time_with_a_note() {
    let (_dir, session) = fixture_session();
    let run = session.join("project-run-01");
    remove_main_class(&run);
    let record = collect(&run, &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(
        record.notes,
        [
            "no fus.jsonl",
            "class-load.log has no com.intellij.idea.Main, so the class anchors start the process clock at jvm.loadingTime, about 100 ms too early"
        ]
    );
    assert_eq!(record.metrics.get("classes.named@editor highlighting completed"), Some(&19.0));
    assert_eq!(record.metrics.get(JVM_PROCESS_START), None);
}

/// Collects the project run `run`, asserts that it is valid with the notes `notes`, and answers its record.
fn valid_project_record(run: &Path, notes: &[&str]) -> RunRecord {
    let record = collect(run, &id(Arm::PROJECT), LaunchFacts::default());
    assert!(record.valid, "{:?}", record.reason);
    assert_eq!(record.notes, notes);
    record
}

/// A missing class-load log is a note, and so is a log of another shape. Neither fails the run. A log without the main
/// class and a report without `jvm.loadingTime` leave the counts without anchors.
#[test]
fn a_missing_or_bad_class_log_is_a_note_and_a_run_without_a_clock_start_has_no_anchors() {
    let (_dir, session) = fixture_session();
    let run = session.join("project-run-01");
    let report = std::fs::read_to_string(run.join("startup-stats.json")).expect("a report");
    std::fs::write(run.join("startup-stats.json"), report.replace(r#""jvm":{"loadingTime":358},"#, "")).expect("a report");
    remove_main_class(&run);
    let record = valid_project_record(
        &run,
        &[
            "no fus.jsonl",
            "class-load.log has no com.intellij.idea.Main and startup-stats.json has no jvm.loadingTime, so the class counts have no anchors",
        ],
    );
    assert_eq!(record.metrics.get(CLASSES_NAMED), Some(&25.0));
    assert!(!record.metrics.keys().any(|metric| metric.contains('@')), "{:?}", record.metrics);
    assert!(record.class_maps.classes_by_plugin_at.is_empty());
    assert_eq!(record.metrics.get(JVM_LOADING_TIME), None, "the report has no JVM part");

    std::fs::write(run.join("class-load.log"), "[0.1s][class,load] a.A\n").expect("a log");
    let record = valid_project_record(
        &run,
        &[
            "no fus.jsonl",
            "class-load.log: line 1: [0.1s][class,load] a.A: no ` source: ` after the class name",
        ],
    );
    assert_eq!(record.metrics.get(CLASSES_NAMED), None);
    assert_eq!(
        record.class_maps.classes_by_plugin.get(MARKDOWN),
        Some(&3),
        "the plugin log alone gives the map"
    );

    std::fs::remove_file(run.join("class-load.log")).expect("a removal");
    let record = collect(&run, &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(record.notes, ["no fus.jsonl", "no class-load.log"]);
}

#[test]
fn the_highlighted_gate_reads_the_report_without_a_trace_and_names_what_is_missing() {
    let (_dir, session) = fixture_session();
    let run = session.join("project-run-01");
    std::fs::remove_file(run.join("opentelemetry.json")).expect("a removal");
    let record = collect(&run, &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(record.reason, None);
    assert_eq!(
        record.metrics.get(EDITOR_HIGHLIGHTED).copied(),
        Some(2950.4),
        "the instant event of the report"
    );

    let report = std::fs::read_to_string(run.join("startup-stats.json")).expect("a report");
    std::fs::write(run.join("startup-stats.json"), report.replace(EDITOR_HIGHLIGHTED, "editor opened")).expect("a report");
    let record = collect(&run, &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(
        record.reason.as_deref(),
        Some("no \"editor highlighting completed\" in the trace or the report")
    );
    assert!(record.metrics.is_empty(), "a failed run reports no number");

    std::fs::remove_file(run.join("startup-stats.json")).expect("a removal");
    let record = collect(&run, &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(record.reason.as_deref(), Some("no opentelemetry.json and no startup-stats.json"));
}
