//! The environment and the argv of the child of a run.

use std::collections::BTreeMap;
use std::ffi::OsString;

use avl_wire::supervisor::EnvironmentPolicy;
use pretty_assertions::assert_eq;

use super::*;
use crate::supervisor::launch::{CHANNEL_VARIABLES, LaunchHost};

#[test]
fn the_child_environment_drops_the_channel_and_fixes_the_path() {
    let inherited = [
        ("TART_VM_TOKEN", "secret"),
        ("TART_VM_WORKER", "air-linux-3"),
        ("PARALLELS_VM_TOKEN", "secret"),
        ("DISPLAY", ":88"),
        ("PATH", "/somewhere"),
        ("USER", "worker"),
    ]
    .map(|(name, value)| (OsString::from(name), OsString::from(value)));
    let environment = child_environment(LaunchHost::Macos, inherited, &EnvironmentPolicy::Inherit);
    let get = |name: &str| {
        environment
            .get(&OsString::from(name))
            .map(|value| value.to_string_lossy().into_owned())
    };
    assert_eq!(get("TART_VM_TOKEN"), None);
    assert_eq!(get("TART_VM_WORKER"), None);
    assert_eq!(get("PARALLELS_VM_TOKEN"), None);
    assert_eq!(get("DISPLAY").as_deref(), Some(":88"));
    assert_eq!(get("HOME").as_deref(), Some("/Users/worker"));
    assert_eq!(get("IJ_PRIVATE_PACKAGES_AUTHORIZER_SKIP").as_deref(), Some("true"));
}

/// The PATH and the `HOME` fallback follow the guest OS. The PATH names no Node: the controller sets the PATH of
/// the pinned Node through `/usr/bin/env` in the start argv, and a Node directory here drifted from that pin once.
#[test]
fn the_child_path_and_home_follow_the_guest_os() {
    let cases = [
        (
            LaunchHost::Macos,
            "/opt/homebrew/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin",
            "/Users/",
        ),
        (LaunchHost::Linux, "/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin", "/home/"),
    ];
    for (host, path, home_parent) in cases {
        let environment = child_environment(
            host,
            [(OsString::from("USER"), OsString::from("worker"))],
            &EnvironmentPolicy::Inherit,
        );
        assert_eq!(environment[&OsString::from("PATH")], OsString::from(path), "{host:?}");
        assert_eq!(
            environment[&OsString::from("HOME")],
            OsString::from(format!("{home_parent}worker")),
            "{host:?}"
        );

        let without_user = child_environment(host, [(OsString::from("HOME"), OsString::new())], &EnvironmentPolicy::Inherit);
        assert_eq!(
            without_user[&OsString::from("HOME")],
            OsString::from(format!("{home_parent}admin")),
            "{host:?}"
        );
        let with_home = child_environment(
            host,
            [(OsString::from("HOME"), OsString::from("/srv/worker"))],
            &EnvironmentPolicy::Inherit,
        );
        assert_eq!(with_home[&OsString::from("HOME")], OsString::from("/srv/worker"), "{host:?}");
    }
}

/// The context policy copies only the allowlist, and `HOME` and `PATH` come from the layout of the context. A
/// credential of the supervisor's environment and the variables of the exec channel never reach the IDE.
#[test]
fn the_context_environment_is_the_layout_and_the_allowlist() {
    let inherited = [
        ("TART_VM_TOKEN", "secret"),
        ("PARALLELS_VM_TOKEN", "secret"),
        ("ANTHROPIC_API_KEY", "secret"),
        ("CODEX_HOME", "/Users/worker/.codex"),
        ("HOME", "/Users/worker"),
        ("PATH", "/somewhere"),
        ("DISPLAY", ":88"),
        ("XAUTHORITY", "/tmp/xauth"),
        ("_JAVA_AWT_WM_NONREPARENTING", "1"),
        ("LANG", "en_US.UTF-8"),
        ("TMPDIR", "/var/folders/x/T/"),
        ("USER", "worker"),
        ("LOGNAME", "worker"),
    ]
    .map(|(name, value)| (OsString::from(name), OsString::from(value)));
    let policy = EnvironmentPolicy::Context {
        context_dir: "/data/ide/key-1".to_owned(),
    };
    let expected: BTreeMap<OsString, OsString> = [
        ("DISPLAY", ":88"),
        ("XAUTHORITY", "/tmp/xauth"),
        ("_JAVA_AWT_WM_NONREPARENTING", "1"),
        ("LANG", "en_US.UTF-8"),
        ("TMPDIR", "/var/folders/x/T/"),
        ("USER", "worker"),
        ("LOGNAME", "worker"),
        ("HOME", "/data/ide/key-1/home"),
        ("PATH", "/data/ide/key-1/bin:/usr/local/bin:/usr/bin:/bin:/usr/sbin:/sbin"),
        ("IJ_PRIVATE_PACKAGES_AUTHORIZER_SKIP", "true"),
    ]
    .into_iter()
    .map(|(name, value)| (OsString::from(name), OsString::from(value)))
    .collect();
    assert_eq!(child_environment(LaunchHost::Linux, inherited, &policy), expected);
    for name in CHANNEL_VARIABLES {
        assert!(!ENVIRONMENT_ALLOWLIST.contains(&name), "{name}");
    }
}

/// The IDE of a context always runs under a UTF-8 locale, so it can read a non-ASCII file name. An inherited UTF-8
/// locale stays as it is. A missing, an empty or a non-UTF-8 one gets `LC_ALL` set to the UTF-8 locale, because
/// `LC_ALL` wins over `LANG`.
#[test]
fn the_context_environment_has_a_utf8_locale() {
    let policy = EnvironmentPolicy::Context {
        context_dir: "/data/ide/key-1".to_owned(),
    };
    let utf8 = Some(CONTEXT_UTF8_LOCALE);
    /// The inherited locale variables, and the `LANG` and `LC_ALL` that the IDE gets.
    type LocaleCase = (&'static [(&'static str, &'static str)], Option<&'static str>, Option<&'static str>);
    let cases: [LocaleCase; 8] = [
        (&[], None, utf8),
        (&[("LANG", "")], Some(""), utf8),
        (&[("LANG", "C")], Some("C"), utf8),
        (&[("LANG", "en_US.ISO-8859-1")], Some("en_US.ISO-8859-1"), utf8),
        (&[("LANG", "en_US.UTF-8")], Some("en_US.UTF-8"), None),
        (&[("LC_ALL", "de_DE.utf8")], None, Some("de_DE.utf8")),
        (&[("LC_ALL", ""), ("LANG", "en_US.UTF-8")], Some("en_US.UTF-8"), Some("")),
        (&[("LC_ALL", "POSIX"), ("LANG", "en_US.UTF-8")], Some("en_US.UTF-8"), utf8),
    ];
    for (inherited, lang, lc_all) in cases {
        let inherited = inherited.iter().map(|(name, value)| (OsString::from(name), OsString::from(value)));
        for host in [LaunchHost::Linux, LaunchHost::Macos] {
            let environment = child_environment(host, inherited.clone(), &policy);
            let value = |name: &str| environment.get(&OsString::from(name)).and_then(|value| value.to_str());
            assert_eq!(
                (value("LANG"), value("LC_ALL")),
                (lang, lc_all),
                "{host:?} {:?}",
                inherited.clone().collect::<Vec<_>>()
            );
        }
    }
    let inherit = child_environment(
        LaunchHost::Linux,
        [(OsString::from("LANG"), OsString::from("C"))],
        &EnvironmentPolicy::Inherit,
    );
    assert_eq!(
        inherit.get(&OsString::from("LC_ALL")),
        None,
        "the inherit policy keeps the locale of the supervisor"
    );
}

#[test]
fn a_cmd_launcher_runs_through_the_shell() {
    let argv = |words: &[&str]| words.iter().map(ToString::to_string).collect::<Vec<_>>();
    assert_eq!(child_spawn_argv(&argv(&["./tests.cmd", "-x"])), ["/bin/sh", "./tests.cmd", "-x"]);
    assert_eq!(child_spawn_argv(&argv(&["/bin/sleep", "1"])), ["/bin/sleep", "1"]);
}
