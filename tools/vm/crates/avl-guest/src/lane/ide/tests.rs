use std::fs;
use std::path::{Path, PathBuf};

use pretty_assertions::assert_eq;
use tempfile::TempDir;

use super::*;
use crate::lane::testing::{context_plugin, guest_launch_inputs, launch_inputs};

const BRIDGE: &str = "air-integrationTests-bridge";
const RESIDENT: &str = "air-integrationTests-bridge-resident";

fn sha256(content: &str) -> String {
    package::sha256_hex(content.as_bytes())
}

/// The relative path of every file under `root`, sorted.
fn tree(root: &Path) -> Vec<String> {
    let mut files: Vec<String> = walkdir::WalkDir::new(root)
        .into_iter()
        .filter_map(Result::ok)
        .filter(|entry| entry.file_type().is_file())
        .map(|entry| entry.path().strip_prefix(root).unwrap().display().to_string())
        .collect();
    files.sort();
    files
}

// The manifest is one `<sha256> <destination>` line per file in destination order, the shape that the resident plugin
// reads for the digest of the bridge.
#[test]
fn the_manifest_lists_each_file_in_destination_order() {
    let sources = TempDir::new().unwrap();
    let files = [
        context_plugin(sources.path(), &format!("{BRIDGE}/lib/b.jar"), "b"),
        context_plugin(sources.path(), &format!("{RESIDENT}/lib/r.jar"), "r"),
    ];
    assert_eq!(
        manifest(&files),
        format!("{} {RESIDENT}/lib/r.jar\n{} {BRIDGE}/lib/b.jar\n", sha256("r"), sha256("b"))
    );
    assert_eq!(manifest(&[]), "");
}

// An install writes each plugin directory and the manifest last. A second install of other files replaces the changed
// directory and removes the one the new files do not name, and an install of the same files touches nothing.
#[test]
fn an_install_replaces_the_plugin_directories_and_writes_the_manifest_last() {
    let sources = TempDir::new().unwrap();
    let plugins = TempDir::new().unwrap();
    let first = [
        context_plugin(sources.path(), &format!("{BRIDGE}/lib/b.jar"), "b1"),
        context_plugin(sources.path(), &format!("{RESIDENT}/lib/r.jar"), "r"),
        context_plugin(sources.path(), "air-extra-plugin/lib/x.jar", "x"),
    ];
    install_plugins(plugins.path(), &first, &[]).unwrap();
    assert_eq!(
        tree(plugins.path()),
        [
            MANIFEST_FILE.to_owned(),
            "air-extra-plugin/lib/x.jar".to_owned(),
            format!("{RESIDENT}/lib/r.jar"),
            format!("{BRIDGE}/lib/b.jar"),
        ]
    );
    assert_eq!(installed_manifest(plugins.path()), manifest(&first));
    let second = [
        context_plugin(sources.path(), &format!("{BRIDGE}/lib/b.jar"), "b2"),
        context_plugin(sources.path(), &format!("{RESIDENT}/lib/r.jar"), "r"),
    ];
    install_plugins(plugins.path(), &second, &[]).unwrap();
    assert_eq!(
        tree(plugins.path()),
        [
            MANIFEST_FILE.to_owned(),
            format!("{RESIDENT}/lib/r.jar"),
            format!("{BRIDGE}/lib/b.jar")
        ]
    );
    assert_eq!(fs::read_to_string(plugins.path().join(BRIDGE).join("lib/b.jar")).unwrap(), "b2");
    // A file that no install wrote stays, because the owner removes only what a manifest named.
    fs::write(plugins.path().join("foreign.txt"), "kept").unwrap();
    install_plugins(plugins.path(), &second, &[]).unwrap();
    assert!(plugins.path().join("foreign.txt").is_file());
}

// The lane drives the IDE through the bridge and its resident part, so a set without either is refused, and so is a
// plugin that the distribution also carries.
#[test]
fn an_install_refuses_a_missing_bridge_and_a_doubled_plugin() {
    let sources = TempDir::new().unwrap();
    let plugins = TempDir::new().unwrap();
    let bridge_only = [context_plugin(sources.path(), &format!("{BRIDGE}/lib/b.jar"), "b")];
    let refusal = install_plugins(plugins.path(), &bridge_only, &[]).unwrap_err();
    assert!(refusal.message.contains(RESIDENT), "{}", refusal.message);
    let both = [
        context_plugin(sources.path(), &format!("{BRIDGE}/lib/b.jar"), "b"),
        context_plugin(sources.path(), &format!("{RESIDENT}/lib/r.jar"), "r"),
    ];
    let refusal = install_plugins(plugins.path(), &both, &[BRIDGE.to_owned()]).unwrap_err();
    assert!(refusal.message.contains("load them twice"), "{}", refusal.message);
    assert_eq!(tree(plugins.path()), Vec::<String>::new(), "a refused install writes nothing");
}

// A launch name is a supervisor run name: the base, then the milliseconds in base 36.
#[test]
fn a_launch_name_is_the_base_and_the_time_in_base_36() {
    assert_eq!(base36(0), "0");
    assert_eq!(base36(35), "z");
    assert_eq!(base36(36), "10");
    assert_eq!(base36(1_790_000_000_000), "mubbs7i8");
    let name = launch_name("recycle-2");
    assert!(name.starts_with("recycle-2-"), "{name}");
    assert!(wire_ide::is_launch_name(&name), "{name}");
}

// A bare IDE is the IDE of a user, so it keeps the plugin set of the product. The IDE of the lane disables the plugins
// of the lane document, and the one of the test document is AI Assistant.
#[test]
fn a_bare_context_disables_no_plugin_and_a_lane_context_disables_those_of_the_document() {
    let bytes = fs::read(avl_testkit::crate_path!("testdata/lane-context/ui.json")).unwrap();
    let document = avl_wire::program::lane::parse_lane_document(&bytes).unwrap();
    let inputs = guest_launch_inputs();
    let lane = fresh_context(&inputs, "air-ui-lane", &document, false);
    assert_eq!(lane.disabled_plugin_ids, ["com.intellij.ml.llm"]);
    let bare = fresh_context(&inputs, "air-startup", &document, true);
    assert_eq!(bare.disabled_plugin_ids, Vec::<String>::new());
    assert_eq!(bare.launch_key, "air-startup");
    assert_eq!(bare.ide_root, lane.ide_root);
    assert_eq!(bare.project.archive, "/p.zip");
}

// A bare IDE starts as the IDE of a user: the stated defaults of the lane without the internal mode, and without the
// properties of the requirements, such as the workflows and the debug server of the lane. The IDE of the lane gets
// both.
#[test]
fn a_bare_ide_gets_the_stated_defaults_without_the_internal_mode_or_the_requirements() {
    let bytes = fs::read(avl_testkit::crate_path!("testdata/lane-context/ui.json")).unwrap();
    let document = avl_wire::program::lane::parse_lane_document(&bytes).unwrap();
    let host = LaunchHost {
        linux: true,
        windows: false,
        team_city: false,
    };
    let lane = document_properties(&document, host, &IdeRole::Lane);
    let bare = document_properties(&document, host, &IdeRole::Bare);
    assert!(lane.contains(&("idea.is.internal", "true")), "{lane:?}");
    assert!(lane.contains(&("air.workflows", "true")), "{lane:?}");
    let expected: Vec<(&str, &str)> = document
        .stated_launch_properties_on(host)
        .into_iter()
        .filter(|(key, _)| *key != "idea.is.internal")
        .collect();
    assert_eq!(bare, expected);
    assert!(
        bare.iter()
            .all(|(key, _)| !matches!(*key, "idea.is.internal" | "air.workflows" | "air.acp.debug.server.enabled")),
        "{bare:?}"
    );
    assert_ne!(bare, []);
}

// A recycle removes the editor tabs that the start would reopen, and the run log names the file. A `restart-ide` keeps
// them, because its scenario tests what a restart restores.
#[test]
fn a_recycle_removes_the_restored_tabs_and_a_restart_keeps_them() {
    let config = TempDir::new().unwrap();
    let workspace = config.path().join(super::super::context::editors::PRODUCT_WORKSPACE_DIR);
    fs::create_dir_all(&workspace).unwrap();
    let file = workspace.join("project.xml");
    let tabs = "<project version=\"4\">\n  <component name=\"FileEditorManager\">\n    <leaf />\n  </component>\n</project>\n";
    fs::write(&file, tabs).unwrap();
    let relaunch = |cause: Relaunch| {
        let mut lines = Vec::new();
        before_relaunch(
            cause,
            config.path(),
            &mut Records(&mut |record| {
                if let RunEventKind::Output(output) = record {
                    lines.push(output.text);
                }
            }),
        )
        .unwrap();
        lines
    };

    assert!(Relaunch::Restart.restores_editors());
    assert_eq!(relaunch(Relaunch::Restart), Vec::<String>::new());
    assert_eq!(fs::read_to_string(&file).unwrap(), tabs);

    assert!(!Relaunch::Recycle.restores_editors());
    assert_eq!(
        relaunch(Relaunch::Recycle),
        [format!(
            "removed the restored editor tabs (DockManager, FileEditorManager, WorkspaceDockManager, WorkspaceFileEditorManager) from {}",
            file.display()
        )]
    );
    assert_eq!(fs::read_to_string(&file).unwrap(), "<project version=\"4\">\n</project>\n");
}

/// A held IDE of the context `context`, whose launch `launch_name` has no run on disk, so a quit finds it ended.
fn held_ide(context: &Path, launch_name: &str) -> HeldIde {
    held_ide_of("air-ui-lane", IdeRole::Lane, context, launch_name)
}

/// [`held_ide`] of the launch key `key` in the role `role`.
fn held_ide_of(key: &str, role: IdeRole, context: &Path, launch_name: &str) -> HeldIde {
    let path = |name: &str| context.join(name).display().to_string();
    HeldIde {
        key: key.to_owned(),
        token: "token".to_owned(),
        paths: IdePrepared {
            context_dir: context.display().to_string(),
            config_dir: path("config"),
            system_dir: path("system"),
            plugins_dir: path("plugins"),
            project_dir: path("project"),
            home_dir: path("home"),
            bin_dir: path("bin"),
        },
        launch_name: launch_name.to_owned(),
        pid: None,
        relaunches: 0,
        exit_reported: true,
        role,
    }
}

/// A [`RelaunchParts`] that keeps each begin and end, an end with the code of the refusal that ended its part.
#[derive(Default)]
struct RecordedParts(Vec<String>);

impl RelaunchParts for RecordedParts {
    fn begin(&mut self, part: RelaunchPart) {
        self.0.push(format!("begin {}", part.as_str()));
    }

    fn end(&mut self, part: RelaunchPart, failure: Option<&AgentRefusal>) {
        self.0.push(match failure {
            None => format!("end {}", part.as_str()),
            Some(refusal) => format!("end {} failed {}", part.as_str(), refusal.code),
        });
    }
}

// A restart reports each part that it ran. The quit of a run that ended already has no part inside it. A failed
// `whileDown` fails the down part, and the launch still runs. A refused launch ends the restart before ready and ping.
#[test]
fn a_restart_reports_each_part_that_it_ran_and_the_refusal_that_ended_one() {
    let root = TempDir::new().unwrap();
    let mut owner = IdeOwner::new(launch_inputs(root.path()));
    owner.held = Some(held_ide(&root.path().join("ide/air-ui-lane"), "start-mve37si6"));
    let bytes = fs::read(avl_testkit::crate_path!("testdata/lane-context/ui.json")).unwrap();
    let document = avl_wire::program::lane::parse_lane_document(&bytes).unwrap();
    let identity = LaneIdentity::new("air-ui-lane", 0);
    let agent_files = AgentFiles {
        fake_agent: root.path().join("acp-fake-agent"),
        genui_fixture_jar: root.path().join("genui-fixture-app.jar"),
    };
    let launch = LaneLaunch {
        document: &document,
        vocabulary_digest: "digest",
        identity: &identity,
        product_stamp: "stamp",
        agent_files: &agent_files,
        // No context plugin, so the install refuses the launch.
        plugins: &[],
        live: None,
        remote: None,
    };
    let mut parts = RecordedParts::default();
    let refusal = owner
        .restart(
            &launch,
            Relaunch::Restart,
            &mut |_| Err("disk full".to_owned()),
            &mut Records(&mut |_| {}),
            &mut parts,
        )
        .unwrap_err();
    assert_eq!(refusal.code, CODE);
    assert!(refusal.message.contains("hold no plugin directory"), "{}", refusal.message);
    assert_eq!(
        parts.0,
        [
            "begin quit",
            "end quit",
            "begin down",
            "end down failed lane_ide",
            "begin launch",
            "end launch failed lane_ide"
        ]
    );
}

// The watchdog kills the run that the owner published last, through a handle that it reads without the lock of the
// owner. A launch publishes its run, and a quit clears it. So a kill during a relaunch reaches the run that the
// relaunch launched, and a kill between the quit and the launch kills no run.
#[test]
fn the_kill_target_is_the_run_of_the_last_launch_and_a_quit_clears_it() {
    let root = TempDir::new().unwrap();
    let context = root.path().join("ide/air-ui-lane");
    let mut owner = IdeOwner::new(launch_inputs(root.path()));
    let target = owner.kill_target();
    assert_eq!(target.current(), None, "an owner with no IDE publishes no target");

    // What start_run does after the launch of the first run returns.
    owner.held = Some(held_ide(&context, "start-mve37si6"));
    owner.publish_target();
    let run_of = |target: &KillTarget| target.current().map(|(directory, run_id, _)| (directory, run_id));
    assert_eq!(run_of(&target), Some((context.clone(), "run-ide-start-mve37si6".to_owned())));

    // The relaunch quits the first run, and nothing is held until the next launch returns.
    owner.quit(&mut Records(&mut |_| {})).unwrap();
    assert_eq!(target.current(), None, "a quit leaves the run it ended as the target");

    owner.held = Some(held_ide(&context, "restart-1-mve37si7"));
    owner.publish_target();
    assert_eq!(run_of(&target), Some((context, "run-ide-restart-1-mve37si7".to_owned())));
}

// The `ideReady` record names the launch of the held IDE, the pid that its bridge answers with, and the wait for
// `READY`, and an owner that holds no IDE writes none.
#[test]
fn the_ready_record_names_the_launch_the_pid_and_the_wait() {
    let root = TempDir::new().unwrap();
    let mut owner = IdeOwner::new(launch_inputs(root.path()));
    let ready = Ready {
        pid: 4242,
        after: Duration::from_millis(6949),
    };
    let mut records = Vec::new();
    owner.emit_ready(ready, &mut Records(&mut |record| records.push(record)));
    assert_eq!(records, Vec::new(), "an owner with no IDE");

    owner.held = Some(held_ide(&root.path().join("ide/air-ui-lane"), "restart-1-mvic2833"));
    owner.emit_ready(ready, &mut Records(&mut |record| records.push(record)));
    let [RunEventKind::IdeReady(record)] = records.as_slice() else {
        panic!("{records:?}");
    };
    assert_eq!(
        (
            record.pid,
            record.launch_name.as_str(),
            record.launch_key.as_str(),
            record.ready_after_ms
        ),
        (4242, "restart-1-mvic2833", "air-ui-lane", 6949)
    );
    assert!(crate::clock::parse_stamp(&record.timestamp).is_some(), "{}", record.timestamp);
}

/// Only the FUSE mounts under the context are released, and an escaped space of the mount table is a space.
#[test]
fn the_fuse_mounts_under_the_context_are_the_ones_to_release() {
    let mounts = "\
portal /ctx/home/.cache/doc fuse.portal rw,nosuid,nodev,relatime 0 0
portal /other/home/.cache/doc fuse.portal rw 0 0
/dev/root /ctx ext4 rw 0 0
sshfs /ctx/home/with\\040space fuse rw 0 0
";
    assert_eq!(
        fuse_mounts_under(mounts, Path::new("/ctx")),
        vec![PathBuf::from("/ctx/home/.cache/doc"), PathBuf::from("/ctx/home/with space")],
    );
}

// The IDE of a variant is the IDE of the lane with the properties of the variant on top: it keeps the internal mode
// and the requirements, and a property of the variant wins over the same property of the lane document.
#[test]
fn a_variant_ide_gets_the_lane_properties_and_then_those_of_its_variant() {
    let bytes = fs::read(avl_testkit::crate_path!("testdata/lane-context/ui.json")).unwrap();
    let mut document = avl_wire::program::lane::parse_lane_document(&bytes).unwrap();
    document.variants.push(avl_wire::program::lane::LaneVariant {
        name: "UPGRADED".to_owned(),
        properties: BTreeMap::from([
            ("idea.is.internal".to_owned(), "false".to_owned()),
            ("intellij.platform.product.mode".to_owned(), "monolith".to_owned()),
        ]),
    });
    let host = LaunchHost {
        linux: true,
        windows: false,
        team_city: false,
    };
    let lane = document_properties(&document, host, &IdeRole::Lane);
    let variant = document_properties(&document, host, &IdeRole::Variant("UPGRADED".to_owned()));
    assert_eq!(variant[..lane.len()], lane[..]);
    assert_eq!(
        variant[lane.len()..],
        [("idea.is.internal", "false"), ("intellij.platform.product.mode", "monolith")]
    );
    // The launch puts the properties in order into one map, so the property of the variant wins.
    let launched: BTreeMap<&str, &str> = variant.into_iter().collect();
    assert_eq!(launched["idea.is.internal"], "false");
    assert!(launched.contains_key("air.workflows"), "{launched:?}");
    assert_eq!(
        variant_key("air-ui-0123456789abcdef", "UPGRADED"),
        "air-ui-0123456789abcdef-upgraded"
    );
}

// A switch to the IDE of a variant quits the IDE of the lane and keeps its record, and the end of the variant keeps the
// record of the variant IDE and holds the lane record again. So each switch relaunches an IDE on its own context. A
// bare IDE leaves no record.
#[test]
fn a_switch_keeps_the_record_of_the_ide_that_it_quits_and_holds_the_kept_record_of_the_other() {
    let root = TempDir::new().unwrap();
    let lane_context = root.path().join("ide/air-ui-lane");
    let variant_context = root.path().join("ide/air-ui-lane-upgraded");
    let mut owner = IdeOwner::new(launch_inputs(root.path()));
    let mut lines = Vec::new();
    let mut records = Records(&mut |record| {
        if let RunEventKind::Output(output) = record {
            lines.push(output.text);
        }
    });
    owner.held = Some(held_ide(&lane_context, "start-mve37si6"));

    owner.hold("air-ui-lane-upgraded", &mut records).unwrap();
    assert!(
        owner.held.is_none(),
        "no record of the variant exists yet, so the decision makes a fresh context"
    );
    assert_eq!(owner.parked.keys().collect::<Vec<_>>(), ["air-ui-lane"]);

    // What a fresh launch of the variant holds.
    owner.held = Some(held_ide_of(
        "air-ui-lane-upgraded",
        IdeRole::Variant("UPGRADED".to_owned()),
        &variant_context,
        "start-mve37si7",
    ));
    owner.end_variant("air-ui-lane", &mut records).unwrap();
    let held = owner.held.clone().unwrap();
    assert_eq!(
        (held.key.as_str(), &held.role, held.context()),
        ("air-ui-lane", &IdeRole::Lane, lane_context.as_path())
    );
    assert_eq!(owner.parked.keys().collect::<Vec<_>>(), ["air-ui-lane-upgraded"]);

    owner.hold("air-ui-lane-upgraded", &mut records).unwrap();
    let held = owner.held.clone().unwrap();
    assert_eq!(
        (held.key.as_str(), held.launch_name.as_str(), held.context()),
        ("air-ui-lane-upgraded", "start-mve37si7", variant_context.as_path())
    );
    assert_eq!(owner.parked.keys().collect::<Vec<_>>(), ["air-ui-lane"]);

    // A bare IDE quits for good, and the end of a bare suite holds the lane record again.
    owner.held = Some(held_ide_of(
        "air-startup",
        IdeRole::Bare,
        &root.path().join("ide/air-startup"),
        "start-mve37si8",
    ));
    owner.end_bare("air-ui-lane", &mut records).unwrap();
    assert_eq!(owner.held.as_ref().map(|held| held.key.as_str()), Some("air-ui-lane"));
    assert_eq!(owner.parked.keys().collect::<Vec<_>>(), Vec::<&String>::new());
    assert_eq!(
        lines,
        [
            "the run asks for the IDE of 'air-ui-lane-upgraded', and the IDE of 'air-ui-lane' runs; quitting it and keeping \
             its record",
            "the suites of a variant end: the IDE of 'air-ui-lane-upgraded' quits and keeps its record, and the next run \
             launches the IDE of 'air-ui-lane' again on its context",
            "the run asks for the IDE of 'air-ui-lane', and the IDE of 'air-ui-lane-upgraded' runs; quitting it and \
             keeping its record",
            "the run asks for the IDE of 'air-ui-lane-upgraded', and the IDE of 'air-ui-lane' runs; quitting it and keeping \
             its record",
        ]
    );
}

/// The owner gives a changed fake agent to a held IDE before each decision. The copy in the context of the IDE becomes
/// the new binary by a rename, so a running agent process keeps its file, and the registry serves the new package. A
/// `fresh` decision leaves the copies to the launch, and the same inputs again change nothing.
#[test]
fn a_held_ide_gets_a_changed_fake_agent_before_each_decision_but_fresh() {
    use crate::lane::context::{FAKE_AGENT, LaneContext};
    use crate::lane::services::testing::{FIXTURE_JAVA, fixture_genui_jar, get};
    use crate::lane::testing::lane_context_testdata;
    use avl_wire::program::lane::parse_lane_document;

    let root = TempDir::new().unwrap();
    let context_dir = root.path().join("ide/air-ui-lane");
    let (old_agent, new_agent) = (root.path().join("old-agent"), root.path().join("new-agent"));
    fs::write(&old_agent, "the old fake agent").unwrap();
    fs::write(&new_agent, "the new fake agent").unwrap();
    let document = parse_lane_document(&fs::read(lane_context_testdata("ui.json")).unwrap()).unwrap();
    let identity = LaneIdentity::new("air-ui-lane", 27_100);
    let genui = fixture_genui_jar();
    let mut owner = IdeOwner::new(launch_inputs(root.path()));
    owner.services = Some(LaneServices {
        key: "air-ui-lane".to_owned(),
        registry: Some(
            registry::start(
                0,
                "token",
                Packages::assemble(&old_agent, package::guest_platform()).unwrap(),
                Vec::new(),
            )
            .unwrap(),
        ),
        cloud: cloud::start(0, "token", Organization::None).unwrap(),
        feedback: None,
        _codex: None,
    });
    owner.held = Some(held_ide(&context_dir, "start-mve37si6"));
    let copy = context_dir.join("home").join(FAKE_AGENT);
    let mut lines: Vec<String> = Vec::new();
    let mut refresh = |agent: &Path, action: IdeAction| {
        let mut noted = Vec::new();
        owner
            .refresh_lane_inputs(
                &LaneContext {
                    document: &document,
                    identity: &identity,
                    java: Path::new(FIXTURE_JAVA),
                    fake_agent: agent,
                    genui_fixture_jar: &genui,
                    runtimes: &[],
                    live: None,
                },
                action,
                &mut Records(&mut |record| {
                    if let RunEventKind::Output(output) = record {
                        noted.push(output.text);
                    }
                }),
            )
            .unwrap();
        lines.extend(noted);
    };

    refresh(&old_agent, IdeAction::Fresh);
    assert!(!copy.exists(), "a fresh launch writes the copies with the other context files");
    refresh(&old_agent, IdeAction::Reuse);
    let mut running = fs::File::open(&copy).unwrap();
    refresh(&new_agent, IdeAction::Relaunch);
    refresh(&new_agent, IdeAction::Reuse);

    let mut seen = String::new();
    io::Read::read_to_string(&mut running, &mut seen).unwrap();
    assert_eq!(seen, "the old fake agent", "the running agent process keeps the file it opened");
    assert_eq!(fs::read_to_string(&copy).unwrap(), "the new fake agent");
    let registry = owner.services.as_ref().unwrap().registry.as_ref().unwrap();
    let package = get(
        registry.address(),
        &format!("/packages/acp-fake-agent-{}.zip", package::guest_platform()),
    );
    assert_eq!(
        package.body(),
        Packages::assemble(&new_agent, package::guest_platform())
            .unwrap()
            .archive(package::guest_platform())
            .unwrap()
    );
    assert_eq!(
        lines,
        [
            "the fake agent changed: the copy in the context of 'air-ui-lane' is replaced, and the next process runs it",
            "the jar of the GenUI fixture app server changed: the copy in the context of 'air-ui-lane' is replaced, and \
             the next process runs it",
            "the fake agent changed: the registry of 'air-ui-lane' serves its new package",
            "the fake agent changed: the copy in the context of 'air-ui-lane' is replaced, and the next process runs it",
        ]
    );
}

// A restart reopens the previous projects only when both the remote container file and the remote driven project
// marker exist in the config directory of the context. A recycle removes the marker so the replacement IDE boots on the
// local project and lets Reset switch cleanly.
#[test]
fn remote_restart_reopens_last_projects_and_recycle_clears_the_marker() {
    let root = TempDir::new().unwrap();
    let config = root.path().join("config");
    let remote_file = config.join(remote_container::FILE);
    let marker = config.join(remote_container::DRIVEN_PROJECT_MARKER_FILE);

    assert!(!should_reopen_last_projects(Relaunch::Restart, &config));

    fs::create_dir_all(remote_file.parent().unwrap()).unwrap();
    fs::write(&remote_file, "{}\n").unwrap();
    assert!(!should_reopen_last_projects(Relaunch::Restart, &config));

    fs::write(&marker, "{}\n").unwrap();
    assert!(should_reopen_last_projects(Relaunch::Restart, &config));
    assert!(!should_reopen_last_projects(Relaunch::Recycle, &config));

    fs::remove_file(&remote_file).unwrap();
    assert!(
        !should_reopen_last_projects(Relaunch::Restart, &config),
        "a marker alone reopens nothing"
    );
    fs::write(&remote_file, "{}\n").unwrap();

    before_relaunch(Relaunch::Restart, &config, &mut Records(&mut |_| {})).unwrap();
    assert!(marker.is_file(), "a restart keeps the remote driven project marker");

    let mut lines = Vec::new();
    before_relaunch(
        Relaunch::Recycle,
        &config,
        &mut Records(&mut |record| {
            if let RunEventKind::Output(output) = record {
                lines.push(output.text);
            }
        }),
    )
    .unwrap();
    assert!(!marker.exists(), "a recycle removes the remote driven project marker");
    assert_eq!(lines, [format!("removed the remote driven project marker {}", marker.display())]);
}

/// A login that succeeds at once, and counts its attempts.
struct Reached(usize);

impl Login for Reached {
    fn attempt(&mut self, _argv: &[String]) -> Result<(), remote::FailedLogin> {
        self.0 += 1;
        Ok(())
    }
}

// The context of a held IDE names the remote container of a run after a login, and says so once. A run without a
// remote container takes the name out again, logs in nowhere, and says so once.
#[test]
fn the_context_of_a_held_ide_follows_the_remote_container_of_each_run() {
    let root = TempDir::new().unwrap();
    let held = held_ide(&root.path().join("ide/air-ui-lane"), "start-mve37si6");
    let remote_file = Path::new(&held.paths.config_dir).join(remote_container::FILE);
    let launcher = Path::new(&held.paths.bin_dir).join("ssh");
    let access = RemoteAccess {
        user: "agent".to_owned(),
        host: "172.17.0.3".to_owned(),
        host_name: "air-docker-1-remote".to_owned(),
        host_key: "ssh-ed25519 AAAAhost".to_owned(),
        client_key: "key\n".to_owned(),
    };
    let mut login = Reached(0);
    let mut lines = Vec::new();
    for access in [Some(&access), Some(&access), None, None] {
        name_remote_container(
            access,
            &held.paths,
            &held.key,
            &mut login,
            &mut Records(&mut |record| {
                if let RunEventKind::Output(output) = record {
                    lines.push(output.text);
                }
            }),
        )
        .unwrap();
        assert_eq!((remote_file.is_file(), launcher.is_file()), (access.is_some(), access.is_some()));
    }
    assert_eq!(login.0, 2, "one login for each run with a remote container");
    assert_eq!(
        lines,
        [
            "the context of 'air-ui-lane' names the remote container air-docker-1-remote at agent@172.17.0.3, and its launcher \
             logged into it",
            "the run has no remote container: removed files of an earlier one from the context of 'air-ui-lane'"
        ]
    );
}
