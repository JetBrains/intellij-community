// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of the ways that the dialog stops: the end of the input, a decline, a failed build or start.

use super::*;

#[test]
fn the_end_of_the_input_stops_before_the_build_and_ends_well_at_the_start_question() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    let typed = if MACOS {
        base.display().to_string()
    } else {
        home.display().to_string()
    };
    for answers in [&[][..], &[typed.as_str()]] {
        let run = run_dialog(temporary.path(), &FakeHost::default(), answers).unwrap();
        assert_eq!(run.code, STOPPED, "{}", run.output);
        assert!(
            run.output.contains("The input ended. The dialog changed nothing."),
            "{}",
            run.output
        );
        assert_eq!(run.installs.len(), 0);
        require_absent(saved_file(temporary.path()));
    }
    let host = FakeHost::default();
    let run = run_dialog(temporary.path(), &host, &[&typed, ""]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
    assert!(host.launches.borrow().is_empty());

    // The list with the saved home, and the question about a release home.
    let run = run_dialog(temporary.path(), &host, &[]).unwrap();
    assert_eq!(run.code, STOPPED, "{}", run.output);
    assert!(run.output.contains("Select a home [1]: \nThe input ended."), "{}", run.output);
    let (_, release) = make_home(temporary.path(), "Release", "271.1234");
    let typed = if MACOS {
        release.parent().unwrap().display().to_string()
    } else {
        release.display().to_string()
    };
    let before = read_text(saved_file(temporary.path()));
    let run = run_dialog(temporary.path(), &host, &["2", &typed]).unwrap();
    assert_eq!(run.code, STOPPED, "{}", run.output);
    assert!(run.output.contains("Continue? [y/N] \nThe input ended."), "{}", run.output);
    assert_eq!(read_text(saved_file(temporary.path())), before);
    assert_eq!(run.installs.len(), 0);
}

#[test]
fn a_failed_start_after_the_replacement_is_a_line_and_exits_with_0() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let host = FakeHost {
        launch_fails: true,
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &["", "", ""]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(run.output.contains("The home is replaced, but"), "{}", run.output);
    assert!(run.output.contains("did not start: no launcher"), "{}", run.output);
    assert_eq!(*host.launches.borrow(), [base]);
}

/// A console of scripted lines that answers Esc to the menu with the title `decline`.
struct DecliningConsole {
    lines: ScriptedConsole,
    decline: &'static str,
}

impl Console for DecliningConsole {
    fn read_line(&mut self) -> Result<Option<String>> {
        self.lines.read_line()
    }

    fn write(&mut self, text: &str) {
        self.lines.write(text);
    }

    fn select(&mut self, menu: &Menu) -> Result<Choice> {
        if menu.title == self.decline {
            return Ok(Choice::Declined);
        }
        line_select(self, menu)
    }
}

fn run_declining(root: &Path, host: &FakeHost, decline: &'static str, answers: &[&str]) -> (u8, String, usize) {
    let mut console = DecliningConsole {
        lines: ScriptedConsole::new(answers),
        decline,
    };
    let catalog = test_catalog();
    let mut installs = 0;
    let code = dialog(
        &catalog,
        &mut console,
        host,
        root,
        &Progress::silent(),
        &mut |options: &InstallOptions, _: &Progress| {
            installs += 1;
            let base = staging_base(&options.home).unwrap();
            write_file(
                join_slash(&suffixed(&base, NEW_SUFFIX), PRODUCT_INFO_IN_BASE),
                r#"{"name":"IntelliJ IDEA","productCode":"IU","buildNumber":"272.SNAPSHOT"}"#,
            );
            Ok(Staged {
                base,
                repository: None,
                skipped: Vec::new(),
                fingerprint: String::new(),
                plugins: None,
            })
        },
    )
    .unwrap();
    (code, console.lines.output, installs)
}

#[test]
fn esc_stops_the_dialog_before_the_build_and_starts_nothing_at_the_start_menu() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let before = read_text(saved_file(temporary.path()));
    let host = FakeHost::default();
    for title in ["Update which IDE?", "Plugins"] {
        let (code, output, installs) = run_declining(temporary.path(), &host, title, &[""]);
        assert_eq!(code, STOPPED, "{output}");
        assert!(output.contains("The update stops. The dialog changed nothing."), "{output}");
        assert_eq!(installs, 0);
        assert_eq!(read_text(saved_file(temporary.path())), before);
    }
    let (code, output, installs) = run_declining(temporary.path(), &host, "Start", &["", ""]);
    assert_eq!(code, 0, "{output}");
    assert_eq!(installs, 1);
    assert!(!output.contains("The update stops"), "{output}");
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
    assert!(host.launches.borrow().is_empty(), "Esc at the start menu starts nothing");
}

#[test]
fn a_failed_build_stops_with_its_error_lines_and_keeps_the_saved_choice() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let mut console = ScriptedConsole::new(&["", ""]);
    let catalog = test_catalog();
    let errors: Vec<String> = (1..=7).map(|number| format!("a.bzl:{number}: broken")).collect();
    let code = dialog(
        &catalog,
        &mut console,
        &FakeHost::default(),
        temporary.path(),
        &Progress::silent(),
        &mut |_: &InstallOptions, _: &Progress| {
            Err(BuildFailed {
                command: "bazel build //build:x".to_owned(),
                exit_code: 1,
                errors: errors.clone(),
            }
            .into())
        },
    )
    .unwrap();
    assert_eq!(code, STOPPED, "{}", console.output);
    assert!(
        console.output.contains(
            "The build failed (bazel exit 1).\na.bzl:1: broken\na.bzl:2: broken\na.bzl:3: broken\na.bzl:4: broken\n\
             a.bzl:5: broken\n… and 2 more error lines.\nThe full Bazel output is above. The IDE home did not change.\n"
        ),
        "{}",
        console.output
    );
    assert_eq!(read_saved(temporary.path()).home, home, "the saved choice stays");
    assert!(installed_build(&base).contains("271.SNAPSHOT"));
}

#[test]
fn another_install_error_goes_to_the_caller() {
    let temporary = TempDir::new();
    let (_, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let catalog = test_catalog();
    let mut console = ScriptedConsole::new(&["", ""]);
    let result = dialog(
        &catalog,
        &mut console,
        &FakeHost::default(),
        temporary.path(),
        &Progress::silent(),
        &mut |_: &InstallOptions, _: &Progress| Err(anyhow::anyhow!("cannot copy")),
    );
    require_error(result, "cannot copy");
}
