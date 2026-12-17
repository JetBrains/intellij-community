use std::fs;
use std::path::{Path, PathBuf};

use pretty_assertions::assert_eq;
use tempfile::TempDir;

use super::*;
use crate::lane::context::remote::testing::{LocalHome, Scripted, access, failed, file, has_program, write_archive};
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
    let lane = fresh_context(&inputs, "air-ui-lane", &document, false, false);
    assert_eq!(lane.disabled_plugin_ids, ["com.intellij.ml.llm"]);
    let bare = fresh_context(&inputs, "air-startup", &document, true, false);
    assert_eq!(bare.disabled_plugin_ids, Vec::<String>::new());
    assert_eq!(bare.launch_key, "air-startup");
    assert_eq!(bare.ide_root, lane.ide_root);
    assert_eq!(bare.project.map(|project| project.archive).as_deref(), Some("/p.zip"));
    // The project of a run with a remote container goes into the remote container, so the preparation gets none.
    for bare in [false, true] {
        let remote = fresh_context(&inputs, "air-ui-lane", &document, bare, true);
        assert_eq!(remote.project, None, "bare {bare}");
    }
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
            project_dir: Some(path("project")),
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
    let agent_files = AgentFiles {
        fake_agent: old_agent.clone(),
        genui_fixture_jar: genui.clone(),
    };
    let launch = LaneLaunch {
        document: &document,
        vocabulary_digest: "digest",
        identity: &identity,
        product_stamp: "stamp",
        agent_files: &agent_files,
        plugins: &[],
        live: None,
        remote: None,
    };
    let mut lines: Vec<String> = Vec::new();
    let mut refresh = |agent: &Path, action: IdeAction| {
        let mut noted = Vec::new();
        owner
            .refresh_lane_inputs(
                &launch,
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
            "the fake agent changed: the copy of the IDE of 'air-ui-lane' is replaced, and the next process runs it",
            "the jar of the GenUI fixture app server changed: the copy of the IDE of 'air-ui-lane' is replaced, and the \
             next process runs it",
            "the fake agent changed: the registry of 'air-ui-lane' serves its new package",
            "the fake agent changed: the copy of the IDE of 'air-ui-lane' is replaced, and the next process runs it",
        ]
    );
}

/// What a launch of the fixture borrows: the lane document of the lane `UI`, an identity, and the pushed agent files.
struct LaunchParts {
    document: LaneDocument,
    identity: LaneIdentity,
    agent_files: AgentFiles,
}

impl LaunchParts {
    fn new(root: &Path) -> Self {
        let bytes = fs::read(avl_testkit::crate_path!("testdata/lane-context/ui.json")).unwrap();
        Self {
            document: avl_wire::program::lane::parse_lane_document(&bytes).unwrap(),
            identity: LaneIdentity::new("air-ui-lane", 0),
            agent_files: AgentFiles {
                fake_agent: root.join("acp-fake-agent"),
                genui_fixture_jar: root.join("genui-fixture-app.jar"),
            },
        }
    }

    /// A launch with no context plugin, in a run with the remote container `remote`.
    fn launch<'a>(&'a self, remote: Option<&'a RemoteAccess>) -> LaneLaunch<'a> {
        LaneLaunch {
            document: &self.document,
            vocabulary_digest: "digest",
            identity: &self.identity,
            product_stamp: "stamp",
            agent_files: &self.agent_files,
            plugins: &[],
            live: None,
            remote,
        }
    }
}

/// The text of each output record, in the order of the records.
#[derive(Default)]
struct Lines(Vec<String>);

impl Lines {
    fn sink(&mut self) -> impl FnMut(RunEventKind) + '_ {
        |record| {
            if let RunEventKind::Output(output) = record {
                self.0.push(output.text);
            }
        }
    }
}

/// The project directory of the IDE of the key `air-ui-lane` in the remote container of the fixture, and that
/// directory as the IDE opens it.
const REMOTE_PROJECT: &str = "/home/agent/air-lane-project/air-ui-lane/plain-project";
const ROUTED_PROJECT: &str = "/$ssh.ij-u$agent@172.17.0.3/home/agent/air-lane-project/air-ui-lane/plain-project";

// The context of an IDE names the remote container of a run after a login, and says so once. Each run logs in again,
// so a remote container that stopped is a refusal before a scenario runs.
#[test]
fn the_context_of_an_ide_names_the_remote_container_of_the_run_after_a_login_and_says_so_once() {
    let root = TempDir::new().unwrap();
    let held = held_ide(&root.path().join("ide/air-ui-lane"), "start-mve37si6");
    let access = access("172.17.0.3");
    let mut ssh = Scripted::new(|_| Ok(()));
    let mut lines = Lines::default();
    for _ in 0..2 {
        name_remote_container(&access, &held.paths, &held.key, &mut ssh, &mut Records(&mut lines.sink())).unwrap();
        assert!(remote::names(&held.paths, &access));
    }
    assert_eq!(ssh.attempts.len(), 2, "one login for each run");
    assert_eq!(
        lines.0,
        [
            "the context of 'air-ui-lane' names the remote container air-docker-1-remote at agent@172.17.0.3, and its launcher \
          logged into it"
        ]
    );

    let mut down = Scripted::new(|_| Err(failed(Some(255), "exit status: 255: Connection refused")));
    let refusal = name_remote_container(&access, &held.paths, &held.key, &mut down, &mut Records(&mut lines.sink())).unwrap_err();
    assert_eq!(refusal.code, remote::UNREACHABLE_CODE);
    assert!(
        !remote::names(&held.paths, &access),
        "the context names a remote container that the run did not reach"
    );
    assert_eq!(lines.0.len(), 1);
}

// A lane IDE has its project in one place from a fresh context to the next. A run that has the project elsewhere than
// the context says makes the context again: a run with a remote container on a context with the project, a run without
// one on a context that names a remote container, and a run with a remote container at another address. A run that has
// the project where the context says keeps the context.
#[test]
fn a_run_that_has_its_project_elsewhere_than_the_context_of_the_ide_makes_the_context_again() {
    let root = TempDir::new().unwrap();
    let parts = LaunchParts::new(root.path());
    let mut owner = IdeOwner::new(launch_inputs(root.path()));
    // The IDE of the fixture has no run, so a context that fits the run is a relaunch on it.
    let held = held_ide(&root.path().join("ide/air-ui-lane"), "start-mve37si6");
    owner.held = Some(held.clone());
    let decide = |remote: Option<&RemoteAccess>| {
        let decision = owner.decide(&parts.launch(remote), "air-ui-lane");
        (decision.action, decision.reason)
    };
    let kept = (IdeAction::Relaunch, "the IDE of 'air-ui-lane' exited".to_owned());
    let (first, moved) = (access("172.17.0.3"), access("172.17.0.4"));
    let elsewhere = |address: &str| {
        (
            IdeAction::Fresh,
            format!(
                "the run has its project in the remote container air-docker-1-remote at {address}, and the context of \
                 'air-ui-lane' does not name it"
            ),
        )
    };

    assert_eq!(decide(None), kept);
    assert_eq!(decide(Some(&first)), elsewhere("agent@172.17.0.3"));

    remote::apply(&held.paths, &first, &mut Scripted::new(|_| Ok(()))).unwrap();
    assert_eq!(decide(Some(&first)), kept);
    assert_eq!(decide(Some(&moved)), elsewhere("agent@172.17.0.4"));
    assert_eq!(
        decide(None),
        (
            IdeAction::Fresh,
            "the run has its project on the machine of the IDE, and the context of 'air-ui-lane' names a remote container".to_owned()
        )
    );
}

// The project of a fresh context is where the run has it. A run with a remote container names the remote container in
// the context, logs in, and unpacks the project archive of the launch inputs there, below a directory of the launch
// key. The machine of the IDE gets no file of the project. A later run on that context logs in again and unpacks
// nothing. Every other run has the project that the preparation unpacked into the context.
#[test]
fn the_project_of_a_fresh_context_is_in_the_remote_container_of_the_run_or_in_the_context() {
    if !has_program("tar") {
        eprintln!("skipped: this machine has no tar");
        return;
    }
    let root = TempDir::new().unwrap();
    let owner = IdeOwner::new(launch_inputs(root.path()));
    write_archive(&owner.inputs.project_archive, &[file("plain-project/README.md", "plain\n")]);
    let access = access("172.17.0.3");
    let mut ssh = LocalHome::new(&access, &root.path().join("remote-home"));
    let context = root.path().join("ide/air-ui-lane");
    let paths = owner.layout(&context, true);
    assert_eq!(
        paths.project_dir, None,
        "the context of a run with a remote container has no project directory"
    );
    let mut lines = Lines::default();

    let project = fresh_project(
        Some(&access),
        &paths,
        "air-ui-lane",
        &owner.inputs,
        &mut ssh,
        &mut Records(&mut lines.sink()),
    )
    .unwrap_or_else(|refusal| panic!("{refusal}"));
    assert!(matches!(&project, Project::Remote { dir, .. } if dir == REMOTE_PROJECT));
    assert_eq!(project.ide_dir(), ROUTED_PROJECT);
    drop(project);
    assert!(remote::names(&paths, &access));
    assert_eq!(fs::read_to_string(ssh.local(REMOTE_PROJECT).join("README.md")).unwrap(), "plain\n");
    assert!(
        !context.join(wire_ide::PROJECT_DIR).exists(),
        "the machine of the IDE holds a project"
    );
    assert_eq!(
        lines.0,
        [
            "the context of 'air-ui-lane' names the remote container air-docker-1-remote at agent@172.17.0.3, and its launcher \
             logged into it",
            "the remote container air-docker-1-remote holds the project of 'air-ui-lane' in \
             /home/agent/air-lane-project/air-ui-lane/plain-project",
        ]
    );

    let sent = ssh.commands.len();
    let project = held_project(
        Some(&access),
        &paths,
        "air-ui-lane",
        &owner.inputs,
        &mut ssh,
        &mut Records(&mut lines.sink()),
    )
    .unwrap_or_else(|refusal| panic!("{refusal}"));
    assert_eq!(project.ide_dir(), ROUTED_PROJECT);
    drop(project);
    assert_eq!(ssh.commands[sent..], ["/bin/true"], "a later run logs in and unpacks nothing");
    assert_eq!(lines.0.len(), 2, "a context that names the remote container already gets no line");

    let local = owner.layout(&root.path().join("ide/air-startup"), false);
    let directory = root.path().join("ide/air-startup/project/plain-project");
    assert_eq!(local.project_dir, Some(directory.display().to_string()));
    let mut unused = Scripted::new(|_| Ok(()));
    let inputs = &owner.inputs;
    let project = fresh_project(None, &local, "air-startup", inputs, &mut unused, &mut Records(&mut lines.sink()));
    assert!(matches!(project, Ok(Project::Local(dir)) if dir == directory));
    let project = held_project(None, &local, "air-startup", inputs, &mut unused, &mut Records(&mut lines.sink()));
    assert!(matches!(project, Ok(Project::Local(dir)) if dir == directory));
    // A context without a project directory is the context of a run with a remote container alone.
    let project = held_project(None, &paths, "air-ui-lane", inputs, &mut unused, &mut Records(&mut lines.sink()));
    assert!(
        matches!(&project, Err(refusal) if refusal.message.contains("the context of 'air-ui-lane' has no project directory")),
        "{:?}",
        project.err()
    );
    assert_eq!(
        unused.attempts,
        Vec::<String>::new(),
        "a run without a remote container logs in nowhere"
    );
    assert_eq!(lines.0.len(), 2);
}

// The IDE of a run with a remote container opens its project by the path that the platform routes to the remote
// container, also after a relaunch. It drives that path, and it gets the SSH client of the platform that runs the
// launcher of its context. Every other IDE opens the project directory of its context and drives its real path.
#[test]
fn the_ide_of_a_run_with_a_remote_container_opens_the_routed_path_with_the_ssh_of_its_context() {
    let root = TempDir::new().unwrap();
    let parts = LaunchParts::new(root.path());
    let owner = IdeOwner::new(launch_inputs(root.path()));
    let context = root.path().join("ide/air-ui-lane");
    // A bare IDE needs no lane service, so the owner of the fixture launches it.
    let held = |remote: bool| HeldIde {
        paths: owner.layout(&context, remote),
        ..held_ide_of("air-ui-lane", IdeRole::Bare, &context, "start-mve37si6")
    };
    let access = access("172.17.0.3");

    let launch = parts.launch(Some(&access));
    assert_eq!(
        owner.opened_project(&launch, &held(true)).unwrap(),
        (ROUTED_PROJECT.to_owned(), true)
    );
    let properties = owner.launch_properties(&launch, &held(true)).unwrap();
    assert_eq!(properties[DRIVEN_PROJECT_PROPERTY], ROUTED_PROJECT);
    assert_eq!(properties[SSH_BACKEND_PROPERTY], "openssh");

    let directory = context.join("project/plain-project");
    fs::create_dir_all(&directory).unwrap();
    let launch = parts.launch(None);
    assert_eq!(
        owner.opened_project(&launch, &held(false)).unwrap(),
        (directory.display().to_string(), false)
    );
    let properties = owner.launch_properties(&launch, &held(false)).unwrap();
    assert_eq!(
        properties[DRIVEN_PROJECT_PROPERTY],
        real_path(&directory).unwrap().display().to_string()
    );
    assert!(!properties.contains_key(SSH_BACKEND_PROPERTY), "{properties:?}");
}
