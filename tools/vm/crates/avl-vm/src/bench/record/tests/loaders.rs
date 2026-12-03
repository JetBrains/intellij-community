//! The profile of a record, the class loaders, the cost of the class log and the thread of a plugin class.

use pretty_assertions::assert_eq;

use super::*;

/// The record reads the profile to the gate when the run has one. Else it reads the whole-run profile with a note that
/// names why the run did not stop the profiler at its gate.
#[test]
fn the_record_prefers_the_profile_to_the_gate() {
    use crate::bench::profile::ProfileScope;
    let (_dir, session) = fixture_session();
    let run = session.join("non-modal-run-01");
    let whole = collect(&run, &id(Arm::NON_MODAL), LaunchFacts::default());
    assert_eq!(whole.profile_scope, Some(ProfileScope::WholeRun));
    assert_eq!(whole.notes, [WHOLE_RUN_NOTE]);
    let failed = LaunchFacts {
        profile_stop_failure: Some("the JBR of the generation has no bin/jcmd".to_owned()),
        ..LaunchFacts::default()
    };
    let record = collect(&run, &id(Arm::NON_MODAL), failed);
    assert_eq!(
        record.notes,
        ["cpu.collapsed is the whole-run profile, with the hold and the quit: the JBR of the generation has no bin/jcmd"]
    );

    std::fs::write(
        run.join("cpu-gate.collapsed"),
        "[AWT-EventQueue-0 tid=1035];java/lang/Thread.run;com/example/Gate.paint 7\n[DefaultDispatcher-worker-1 tid=77];com/example/Work.run 3\n",
    )
    .expect("a profile to the gate");
    let record = collect(&run, &id(Arm::NON_MODAL), LaunchFacts::default());
    assert_eq!(record.profile_scope, Some(ProfileScope::Gate));
    assert_eq!(record.notes, Vec::<String>::new(), "the profile to the gate needs no note");
    assert_eq!(
        (record.edt_samples, record.edt_frames[0].frame.as_str()),
        (Some(7), "com/example/Gate.paint"),
        "the profile to the gate, not the {:?} EDT samples of the whole run",
        whole.edt_samples
    );
}

/// The plugin log of the project fixture has the new shape. The record keeps the classes of each loader with their
/// EDT and BG nanos before each anchor, and one activation per loader with its first load on the process clock and its
/// trigger frame.
#[test]
fn a_project_run_keeps_the_loaders_and_their_activations() {
    use super::{DefineTimes, LoaderClasses};
    let (_dir, session) = fixture_session();
    let record = collect(&session.join("project-run-01"), &id(Arm::PROJECT), LaunchFacts::default());
    assert!(record.valid, "{:?}", record.reason);
    let maps = &record.class_maps;
    assert_eq!(maps.classes_by_loader.len(), 9, "the loaders of the class-load log");
    assert_eq!(maps.activations.len(), 19, "every loader of the plugin log");
    let at_highlighting = maps
        .classes_by_loader_at
        .get(EDITOR_HIGHLIGHTED)
        .expect("the loaders at the highlighting");
    assert_eq!(
        at_highlighting
            .iter()
            .find(|loader| loader.plugin == MARKDOWN && loader.module.is_none()),
        Some(&LoaderClasses {
            plugin: MARKDOWN.to_owned(),
            module: None,
            classes: 2,
            times: Some(DefineTimes {
                edt_classes: 2,
                edt_nanos: 201_439,
                bg_nanos: 0
            }),
        })
    );
    let docker = maps
        .activations
        .iter()
        .find(|activation| activation.module.as_deref() == Some("intellij.clouds.docker.gateway.json"))
        .expect("an activation");
    assert_eq!(
        (docker.first_load_ms, docker.stack.len(), docker.trigger.as_deref()),
        (
            None,
            2,
            Some("com.intellij.platform.settings.local.SettingsControllerMediator$$Lambda/0x0000000801234000.invoke(Unknown Source)")
        ),
        "a loader without a class in the class-load log has no first load; a lambda of another loader triggers it"
    );
    let settings = maps
        .activations
        .iter()
        .find(|activation| activation.module.as_deref() == Some("intellij.platform.settings.local"))
        .expect("an activation");
    assert_eq!(
        settings.first_load_ms,
        Some(1122.0),
        "1480 ms on the JVM clock minus jvm.loadingTime"
    );
    let json = serde_json::to_value(&record).expect("JSON");
    assert!(json["classesByLoaderAt"]["quit"].is_array(), "{}", json["classesByLoaderAt"]);
    assert_eq!(json["activations"][0]["plugin"], "com.intellij");
}

/// The v2 log of the project fixture ends with the `#cost` trailer, so the run has the cost of the log as two metrics,
/// and the digest shows them in a group of their own. The v1 log of the non-modal fixture has no trailer, so its run
/// has neither metric, and its digest has no such group and no `not measured` row for it.
#[test]
fn the_trailer_of_a_v2_log_gives_the_cost_of_the_log() {
    use super::{PLUGIN_LOG_STACK_MS, PLUGIN_LOG_WRITE_MS};
    use crate::bench::digest;
    use crate::bench::testing::summarize;
    let (_dir, session) = fixture_session();
    let record = collect(&session.join("project-run-01"), &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(
        (record.metrics.get(PLUGIN_LOG_WRITE_MS), record.metrics.get(PLUGIN_LOG_STACK_MS)),
        (Some(&1.8), Some(&0.9))
    );
    let summary = summarize(&session, vec![Arm::PROJECT], &["project-run-01"]);
    let text = digest::render(&summary);
    assert!(
        text.contains("\nplugin class log cost (measured by the IDE):\n  pluginLog.writeMs "),
        "{text}"
    );
    let old = collect(&session.join("non-modal-run-01"), &id(Arm::NON_MODAL), LaunchFacts::default());
    assert!(
        !old.metrics.keys().any(|metric| metric.starts_with("pluginLog.")),
        "{:?}",
        old.metrics
    );
    let summary = summarize(&session, vec![Arm::NON_MODAL], &["non-modal-run-01"]);
    assert!(!digest::render(&summary).contains("pluginLog."), "a v1 log has no cost");
}

/// The thread of a class of a v2 plugin log comes from the JVM log: its tid, and the name of that tid in the thread
/// dump. A run without the dump gives no thread, so its loaders have no EDT and BG times, and a failed dump is a note.
#[test]
fn the_thread_of_a_plugin_class_comes_from_the_jvm_log_and_the_dump() {
    let (_dir, session) = fixture_session();
    let run = session.join("project-run-01");
    let markdown_at = |record: &RunRecord| {
        record.class_maps.classes_by_loader_at[EDITOR_HIGHLIGHTED]
            .iter()
            .find(|loader| loader.plugin == MARKDOWN && loader.module.is_none())
            .map(|loader| (loader.classes, loader.times.map(|times| (times.edt_classes, times.edt_nanos))))
    };
    let record = collect(&run, &id(Arm::PROJECT), LaunchFacts::default());
    assert_eq!(markdown_at(&record), Some((2, Some((2, 201_439)))));
    std::fs::remove_file(run.join("threads.txt")).expect("a removal");
    let facts = LaunchFacts {
        thread_dump_failure: Some("log/idea.log names no PID".to_owned()),
        ..LaunchFacts::default()
    };
    let record = collect(&run, &id(Arm::PROJECT), facts);
    assert_eq!(markdown_at(&record), Some((2, None)), "no thread, so no time");
    assert!(
        !record.metrics.keys().any(|metric| metric.starts_with("classes.edt@")),
        "{:?}",
        record.metrics
    );
    assert!(
        record
            .notes
            .contains(&"no threads.txt, so a Java thread has no name: log/idea.log names no PID".to_owned()),
        "{:?}",
        record.notes
    );
}
