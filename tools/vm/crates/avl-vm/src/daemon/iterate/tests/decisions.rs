//! The decision about the lane daemon and its IDE: the moved axis, the guest agent, the push notes and the iteration id.

use pretty_assertions::assert_eq;

use super::*;

// --- the decisions ---------------------------------------------------------------------------------------------

const BUILD: DaemonDigests<'static> = DaemonDigests {
    launch: "launch-1",
    mount: "mount-1",
    plugins: "plugins-1",
};

// A healthy daemon of this launch serves the iteration, refreshed or relaunched when an axis asks for it; any other
// daemon is started, and the decision names which axis moved. A daemon of another launch restarts for one reason, and
// `--fresh-ide` does not change it.
#[test]
fn the_daemon_decision_names_the_axis_that_moved() {
    let start = |verb, reason| DaemonAction::Start {
        verb,
        reason,
        keep_ide: verb == "restart",
    };
    for (seen, fresh_ide, expected) in [
        (None, false, start("start", "no healthy daemon")),
        (Some(healthy("launch-1", "mount-1", true)), false, DaemonAction::Reuse),
        (
            Some(healthy("launch-1", "mount-1", false)),
            false,
            DaemonAction::Relaunch { stop_ide: false },
        ),
        (Some(healthy("launch-1", "mount-0", true)), true, DaemonAction::Remount),
        (
            Some(healthy("launch-1", "mount-1", true)),
            true,
            DaemonAction::Relaunch { stop_ide: true },
        ),
        (
            Some(healthy("launch-1", "mount-1", false)),
            true,
            DaemonAction::Relaunch { stop_ide: false },
        ),
        // Only the context plugins moved: the lane daemon compares the digest of each plugin directory itself.
        (
            Some(healthy_with_plugins("launch-1", "mount-1", "plugins-0", true)),
            false,
            DaemonAction::Reuse,
        ),
        // A record of an older controller holds no plugin identity, so nothing is decided on it.
        (
            Some(healthy_with_plugins("launch-1", "mount-1", "", true)),
            false,
            DaemonAction::Reuse,
        ),
        // A moved mount wins: the remount gives a fresh context, which installs the plugins anyway.
        (
            Some(healthy_with_plugins("launch-1", "mount-0", "plugins-0", true)),
            false,
            DaemonAction::Remount,
        ),
        // An IDE that is not running is launched again, and the launch installs the plugins.
        (
            Some(healthy_with_plugins("launch-1", "mount-1", "plugins-0", false)),
            false,
            DaemonAction::Relaunch { stop_ide: false },
        ),
        (Some(healthy("launch-0", "mount-1", true)), false, start("restart", LAUNCH_CHANGED)),
        (Some(healthy("launch-0", "mount-0", true)), true, start("restart", LAUNCH_CHANGED)),
    ] {
        assert_eq!(
            decide_daemon_action(seen, BUILD, fresh_ide),
            expected,
            "{seen:?} fresh_ide={fresh_ide}"
        );
    }
}

// A lane daemon is its guest agent. When the guest holds another agent than the one the daemon started from, the run
// restarts the daemon, so the code of the daemon is the code of the install. The new daemon keeps the IDE. An agent that
// the run does not know decides nothing.
#[test]
fn a_lane_daemon_whose_guest_agent_was_reinstalled_restarts() {
    let with_agent = |started: &'static str, installed: &'static str, mount: &'static str| HealthyDaemon {
        agent: Some(AgentDigests {
            started,
            installed: Some(installed),
            built: Some(started),
        }),
        ..healthy("launch-1", mount, true)
    };
    let restart = DaemonAction::Start {
        verb: "restart",
        reason: AGENT_REINSTALLED,
        keep_ide: true,
    };
    let decide = |seen| decide_daemon_action(Some(seen), BUILD, false);
    assert_eq!(decide(with_agent("agent-a", "agent-b", "mount-1")), restart);
    // The start refreshes the shares too, so a moved mount restarts the same way.
    assert_eq!(decide(with_agent("agent-a", "agent-b", "mount-0")), restart);
    assert_eq!(decide(with_agent("agent-a", "agent-a", "mount-1")), DaemonAction::Reuse);
    assert_eq!(decide(healthy("launch-1", "mount-1", true)), DaemonAction::Reuse);
}

/// A healthy lane daemon of `launch` that started from the agent `started`, whose build made the agent `built`. The guest
/// holds the agent of the start.
fn with_built(launch: &'static str, started: &'static str, built: Option<&'static str>) -> HealthyDaemon<'static> {
    HealthyDaemon {
        agent: Some(AgentDigests {
            started,
            installed: Some(started),
            built,
        }),
        ..healthy(launch, "mount-1", true)
    }
}

// The context writer is part of the guest agent. So a lane daemon whose build made another guest agent restarts, and the
// restart keeps no IDE: the new daemon makes a fresh context and writes its files. A restart for a moved launch keeps
// its reason and also keeps no IDE then.
#[test]
fn a_lane_daemon_whose_build_made_another_guest_agent_restarts_with_a_fresh_ide() {
    let fresh = DaemonAction::Start {
        verb: "restart",
        reason: AGENT_BUILT,
        keep_ide: false,
    };
    let decide = |seen| decide_daemon_action(Some(seen), BUILD, false);
    assert_eq!(decide(with_built("launch-1", "agent-a", Some("agent-b"))), fresh);
    let mut reinstalled = with_built("launch-1", "agent-a", Some("agent-b"));
    reinstalled.agent = reinstalled.agent.map(|agent| AgentDigests {
        installed: Some("agent-c"),
        ..agent
    });
    assert_eq!(decide(reinstalled), fresh, "the built agent wins over a reinstalled one");
    assert_eq!(
        decide(with_built("launch-0", "agent-a", Some("agent-b"))),
        DaemonAction::Start {
            verb: "restart",
            reason: LAUNCH_CHANGED,
            keep_ide: false,
        }
    );
}

// A lane daemon whose build made the agent of its start serves the run as it is, and so does one whose built agent the
// run does not know. A restart for a moved launch then keeps the IDE of the product.
#[test]
fn a_lane_daemon_whose_build_made_the_agent_of_its_start_is_reused() {
    let decide = |seen| decide_daemon_action(Some(seen), BUILD, false);
    assert_eq!(decide(with_built("launch-1", "agent-a", Some("agent-a"))), DaemonAction::Reuse);
    assert_eq!(decide(with_built("launch-1", "agent-a", None)), DaemonAction::Reuse);
    assert_eq!(
        decide(with_built("launch-0", "agent-a", Some("agent-a"))),
        DaemonAction::Start {
            verb: "restart",
            reason: LAUNCH_CHANGED,
            keep_ide: true,
        }
    );
}

// The run reads the agent of the build only for a lane daemon whose record names the agent of its start. The digest is
// the digest of the bytes that a start installs. A digest that moved is a note with both digests.
#[tokio::test]
async fn the_run_reads_the_agent_of_the_build_only_for_a_lane_daemon_with_a_recorded_agent() {
    let fixture = Fixture::new().await;
    let ctx = Ctx::background();
    let scope = Scope::worker(&fixture.worker);
    let source = fixture.settings.vm_agent_source.as_ref().expect("the pool names the agent source");
    let built = avl_host_sys::guest::agent_digest(&std::fs::read(source).unwrap());
    let mut state = fixture.daemon.host_state("run-ui-daemon-1", "launch-1");
    assert_eq!(fixture.host.built_agent(&ctx, &state, &scope).await, None);
    state.agent_digest = built.clone();
    assert_eq!(
        fixture.host.built_agent(&ctx, &state, &scope).await.as_deref(),
        Some(built.as_str())
    );
    let started = avl_host_sys::guest::agent_digest(b"agent of an earlier build");
    state.agent_digest = started.clone();
    assert_eq!(
        fixture.host.built_agent(&ctx, &state, &scope).await.as_deref(),
        Some(built.as_str())
    );
    let said = fixture.stdout.text() + &fixture.stderr.text();
    let moved = format!(
        "the lane daemon runs the guest agent {} of its start, and the build made {}",
        &started[..12],
        &built[..12]
    );
    assert_eq!(said.matches(&moved).count(), 1, "{said}");
}

// The run asks the guest which agent it holds only for a lane daemon whose record names the agent of its start. A digest
// that moved is a note of the run stream with both digests. A guest that does not say keeps the daemon, and the note
// says why.
#[tokio::test]
async fn the_run_asks_the_guest_for_its_agent_only_for_a_lane_daemon_with_a_recorded_agent() {
    let fixture = Fixture::new().await;
    let ctx = Ctx::background();
    let scope = Scope::worker(&fixture.worker);
    let started = avl_host_sys::guest::agent_digest(b"agent of the start");
    let reinstalled = avl_host_sys::guest::agent_digest(b"agent of another checkout");
    let contract = |digest: &str| answer_text(json!({ "selfDigest": digest }).to_string());
    let mut state = fixture.daemon.host_state("run-ui-daemon-1", "launch-1");
    fixture.on("contract", contract(&reinstalled));
    assert_eq!(fixture.host.installed_agent(&ctx, &state, &scope).await, None);
    state.agent_digest = started.clone();
    assert_eq!(fixture.channel().calls_containing("vm-guest-agent contract"), Vec::<String>::new());

    assert_eq!(
        fixture.host.installed_agent(&ctx, &state, &scope).await.as_deref(),
        Some(reinstalled.as_str())
    );
    let said = fixture.stdout.text() + &fixture.stderr.text();
    let moved = format!(
        "the lane daemon runs the guest agent {} of its start, and the guest holds {} now",
        &started[..12],
        &reinstalled[..12]
    );
    assert!(said.contains(&moved), "{said}");

    fixture.on("contract", contract(&started));
    assert_eq!(
        fixture.host.installed_agent(&ctx, &state, &scope).await.as_deref(),
        Some(started.as_str())
    );
    fixture.on("contract", answer_exit(70));
    assert_eq!(fixture.host.installed_agent(&ctx, &state, &scope).await, None);
    let said = fixture.stdout.text() + &fixture.stderr.text();
    assert_eq!(said.matches(&moved).count(), 1, "{said}");
    assert!(
        said.contains("the lane daemon stays, because the guest agent did not say which build it is"),
        "{said}"
    );
}

// The IDE action of a lane daemon iteration is the word of its last decision about the IDE, and a fallback after a
// reload is a relaunch. A decision about another subject or of an unknown word names none.
#[test]
fn the_ide_action_of_the_lane_daemon_is_its_last_decision_about_the_ide() {
    let decision = |subject: Subject, action: &str| {
        RunEvent::synthesized(RunEventKind::Decision(Decision {
            subject,
            action: action.to_owned(),
            reason: Some("why".to_owned()),
        }))
    };
    assert_eq!(IdeAction::of_lane_daemon(&[]), None);
    assert_eq!(
        IdeAction::of_lane_daemon(&[decision(Subject::Ide, "reload")]),
        Some(IdeAction::Reload)
    );
    assert_eq!(
        IdeAction::of_lane_daemon(&[decision(Subject::Ide, "reload"), decision(Subject::Ide, "relaunch")]),
        Some(IdeAction::Relaunch)
    );
    assert_eq!(
        IdeAction::of_lane_daemon(&[decision(Subject::Ide, "fresh"), decision(Subject::Jars, "push")]),
        Some(IdeAction::Fresh)
    );
    assert_eq!(IdeAction::of_lane_daemon(&[decision(Subject::Ide, "explode")]), None);
    assert_eq!(IdeAction::Reload.as_str(), "reload");
}

#[test]
fn the_push_notes_count_the_changed_jars() {
    assert_eq!(jar_push_reason(0), None);
    assert_eq!(jar_push_reason(1).as_deref(), Some("1 changed test jar"));
    assert_eq!(jar_push_reason(3).as_deref(), Some("3 changed test jars"));
}

// A stream that never named its iteration answers its own protocol failure, or `daemon_run_failed`, with the timing;
// the report's diagnostic joins the protocol failure and the daemon's error.
#[test]
fn a_stream_without_its_iteration_id_is_refused_with_the_timing() {
    let silent = RunExecution::default();
    let refusal = unaddressed_iteration(&silent, "build 1s");
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("daemon_run_failed", Exit::SOFTWARE));
    assert_eq!(
        refusal.message,
        "the daemon stream ended before identifying its iteration\nbuild 1s"
    );
    assert_eq!(protocol_diagnostic(&silent), None);

    let broken = RunExecution {
        protocol_failure: Some(Refusal::new("daemon_protocol", Exit::DATA_ERR, "a bad record")),
        ..RunExecution::default()
    };
    let refusal = unaddressed_iteration(&broken, "build 1s");
    assert_eq!((refusal.code.as_ref(), refusal.exit), ("daemon_protocol", Exit::DATA_ERR));
    assert_eq!(protocol_diagnostic(&broken).as_deref(), Some("a bad record"));
}
