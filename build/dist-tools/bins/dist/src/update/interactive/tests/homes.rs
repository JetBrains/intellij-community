// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of the choice of the home: the list, an entered path, the checks of a home and the saved choice.

use super::*;

#[test]
fn the_list_shows_the_saved_home_as_the_default_and_enter_uses_it_and_the_saved_plugins() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "all");
    let host = FakeHost::default();
    let run = run_dialog(temporary.path(), &host, &["", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    let list = format!(
        "Update which IDE?\n  IntelliJ IDEA\n    [1] IntelliJ IDEA 2027.1 (271.SNAPSHOT): {}\n  [2] Another path\nSelect a home [1]: ",
        base.display()
    );
    assert!(run.output.contains(&list), "{}", run.output);
    assert!(run.output.contains("Start: [1] IntelliJ IDEA, [2] nothing [1]: "), "{}", run.output);
    assert!(
        run.output.contains(
            "Plugins: [1] installed plugins of this home, [2] all plugins of the plugin index, [3] only the bundled plugins [2]: "
        ),
        "{}",
        run.output
    );
    assert_eq!(
        run.installs,
        [InstallOptions {
            home,
            product: Some("idea".to_owned()),
            all_plugins: true,
            installed_plugins: true,
            ..InstallOptions::default()
        }]
    );
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
    require_absent(suffixed(&base, NEW_SUFFIX));
    assert!(host.launches.borrow().is_empty());
}

#[test]
fn the_plugin_choice_maps_to_the_install_options_and_is_saved() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "all");
    let host = FakeHost::default();
    let run = run_dialog(temporary.path(), &host, &["", "4", "3", ""]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(run.output.contains("Enter a number from 1 to 3."), "{}", run.output);
    assert!(!run.installs[0].all_plugins);
    assert!(!run.installs[0].installed_plugins, "only the bundled plugins");
    let saved = SavedChoice {
        version: 2,
        home: home.clone(),
        plugins: Plugins::None,
        homes: BTreeMap::from([("idea".to_owned(), home)]),
    };
    assert_eq!(
        run.saved_at_install,
        std::slice::from_ref(&saved),
        "the dialog saves the choice before the build"
    );
    assert_eq!(read_saved(temporary.path()), saved);
    assert_eq!(*host.launches.borrow(), [base]);
}

#[test]
fn the_list_groups_the_homes_by_product_and_a_number_selects_another_home() {
    let temporary = TempDir::new();
    let applications = temporary.path().join("Applications");
    let (saved_base, saved_home) = make_home(temporary.path(), "Saved", "271.SNAPSHOT");
    write_file(
        join_slash(&locate(&applications, "Aqua").0, PRODUCT_INFO_IN_BASE),
        r#"{"name":"Aqua","version":"2027.1","productCode":"QA","buildNumber":"271.1"}"#,
    );
    let (alt_base, _) = make_product_home(&applications, "Alt", "alt", "271.SNAPSHOT");
    let (idea_base, idea_home) = make_home(&applications, "Zed IDEA", "271.SNAPSHOT");
    std::fs::create_dir_all(locate(&applications, "Empty").1).unwrap();
    write_saved(temporary.path(), &saved_home, "none");
    let host = FakeHost {
        roots: vec![applications, temporary.path().join("absent")],
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &["9", "1", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    let list = format!(
        "Update which IDE?\n  IntelliJ IDEA\n    [1] IntelliJ IDEA 2027.1 (271.SNAPSHOT): {}\n    [2] IntelliJ IDEA 2027.1 \
         (271.SNAPSHOT): {}\n  Alt IDE\n    [3] Alt 2027.1 (271.SNAPSHOT): {}\n  [4] Another path\n\
         Select a home [2]: ",
        idea_base.display(),
        saved_base.display(),
        alt_base.display()
    );
    assert!(run.output.contains(&list), "{}", run.output);
    assert!(!run.output.contains("Aqua"), "another IDE is not a row: {}", run.output);
    assert!(run.output.contains("Enter a number from 1 to 4."), "{}", run.output);
    assert_eq!(run.installs[0].home, idea_home);
    assert_eq!(run.installs[0].product.as_deref(), Some("idea"));
    assert!(installed_build(&saved_base).contains("271.SNAPSHOT"));
    assert_eq!(read_saved(temporary.path()).home, idea_home);
    assert!(
        run.output.contains("Start: [1] IntelliJ IDEA, [2] Alt IDE, [3] nothing [1]: "),
        "{}",
        run.output
    );
    assert_eq!(*host.launches.borrow(), [alt_base], "the other product starts");
}

#[test]
fn a_product_without_a_home_gets_the_row_of_a_new_home_without_the_absent_question() {
    let temporary = TempDir::new();
    let applications = temporary.path().join("Applications");
    let new_parent = temporary.path().join("user/Applications");
    std::fs::create_dir_all(&new_parent).unwrap();
    let (idea_base, _) = make_home(&applications, "Idea", "271.SNAPSHOT");
    let host = FakeHost {
        roots: vec![applications],
        new_parent: Some(new_parent.clone()),
        ..FakeHost::default()
    };
    let (alt_base, alt_home) = locate(&new_parent, "Alt IDE");
    let run = run_dialog(temporary.path(), &host, &["2", "", "3"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(
        run.output.contains(&format!(
            "  Alt IDE\n    [2] New Alt IDE: {}\n  [3] Another path\nSelect a home [1]: ",
            alt_base.display()
        )),
        "{}",
        run.output
    );
    assert!(!run.output.contains("Install a new IDE there?"), "{}", run.output);
    assert_eq!(run.installs[0].home, alt_home);
    assert_eq!(run.installs[0].product.as_deref(), Some("alt"));
    assert!(installed_build(&alt_base).contains("272.SNAPSHOT"));
    assert!(host.launches.borrow().is_empty());

    let run = run_dialog(temporary.path(), &host, &["", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(
        run.output.contains(&format!(
            "  Alt IDE\n    [2] Alt unknown (272.SNAPSHOT): {}\n  [3] Another path\nSelect a home [2]: ",
            alt_base.display()
        )),
        "the installed Alt IDE is the saved default: {}",
        run.output
    );
    assert_eq!(run.installs[0].product.as_deref(), Some("alt"));
    assert_eq!(*host.launches.borrow(), [idea_base]);
}

#[test]
fn another_path_of_the_list_asks_for_a_path() {
    let temporary = TempDir::new();
    let applications = temporary.path().join("Applications");
    make_home(&applications, "Idea", "271.SNAPSHOT");
    let host = FakeHost {
        roots: vec![applications],
        ..FakeHost::default()
    };
    let (target, target_home) = locate(temporary.path(), "New");
    let run = run_dialog(
        temporary.path(),
        &host,
        &["2", "relative.app", &typed(&target, &target_home), "y", "3", "2", "", "3"],
    )
    .unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    let prompt = if MACOS {
        "Path of the .app or of its Contents directory: "
    } else {
        "Path of the IDE home: "
    };
    assert!(run.output.contains(prompt), "{}", run.output);
    assert!(
        run.output
            .contains("Product: [1] IntelliJ IDEA, [2] Alt IDE [1]: Enter a number from 1 to 2.\n"),
        "{}",
        run.output
    );
    assert_eq!(run.installs[0].home, target_home);
    assert_eq!(run.installs[0].product.as_deref(), Some("alt"));
    assert!(
        run.output.contains("Start: [1] Alt IDE, [2] IntelliJ IDEA, [3] nothing [1]: "),
        "{}",
        run.output
    );
}

#[test]
fn a_relative_path_or_a_dot_dot_asks_again() {
    let temporary = TempDir::new();
    let (target, home) = locate(temporary.path(), "New");
    let typed = if MACOS {
        target.display().to_string()
    } else {
        home.display().to_string()
    };
    let dotted = format!("{}/../New", temporary.path().display());
    let host = FakeHost::default();
    let run = run_dialog(temporary.path(), &host, &["relative", &dotted, &typed, "y", "", "1", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(
        run.output.contains("Enter an absolute path, or a path that starts with ~/."),
        "{}",
        run.output
    );
    assert!(
        run.output.contains("The path must not hold . or .. and must end with a name."),
        "{}",
        run.output
    );
    assert_eq!(run.installs[0].home, home);
    assert_eq!(
        run.installs[0].product.as_deref(),
        Some("idea"),
        "the default product of a new home"
    );
}

#[test]
fn an_entered_path_becomes_a_home() {
    let user = Path::new("/home/me");
    assert_eq!(home_of_input("~/IDE", Some(user), false).unwrap(), user.join("IDE"));
    assert_eq!(home_of_input("/opt/idea", None, false).unwrap(), Path::new("/opt/idea"));
    assert_eq!(home_of_input("/a/Idea.app", None, true).unwrap(), Path::new("/a/Idea.app/Contents"));
    assert_eq!(
        home_of_input("/a/Idea.app/Contents", None, true).unwrap(),
        Path::new("/a/Idea.app/Contents")
    );
    require_error(
        home_of_input("/a/Idea", None, true),
        "On macOS, enter a .app or its Contents directory.",
    );
    assert_eq!(
        home_of_input("'/a/My IDE.app'", None, true).unwrap(),
        Path::new("/a/My IDE.app/Contents")
    );
    assert_eq!(home_of_input("\"/opt/my ide\"", None, false).unwrap(), Path::new("/opt/my ide"));
    if !cfg!(windows) {
        assert_eq!(
            home_of_input("/a/My\\ IDE.app", None, true).unwrap(),
            Path::new("/a/My IDE.app/Contents")
        );
    }
    require_error(home_of_input("~/IDE", None, false), "The home directory of the user is unknown");
    require_error(home_of_input("", None, false), "Enter an absolute path");
    require_error(home_of_input("/a/../b", None, false), "must not hold . or ..");
}

#[test]
fn a_home_that_fails_the_checks_asks_again() {
    let temporary = TempDir::new();
    let (not_home, _) = locate(temporary.path(), "Plain");
    std::fs::create_dir_all(&not_home).unwrap();
    let (target, home) = locate(temporary.path(), "New");
    let typed = |base: &Path, home: &Path| {
        if MACOS {
            base.display().to_string()
        } else {
            home.display().to_string()
        }
    };
    let host = FakeHost::default();
    let run = run_dialog(
        temporary.path(),
        &host,
        &[&typed(&not_home, &not_home), &typed(&target, &home), "y", "", "", "2"],
    )
    .unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(run.output.contains("so it is not an IDE home"), "{}", run.output);
    assert_eq!(run.installs[0].home, home);
}

#[test]
fn a_release_home_asks_and_enter_stops_without_a_write() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.1234");
    write_saved(temporary.path(), &home, "none");
    let before = read_text(saved_file(temporary.path()));
    let host = FakeHost::default();
    let run = run_dialog(temporary.path(), &host, &["", ""]).unwrap();
    assert_eq!(run.code, STOPPED, "{}", run.output);
    assert!(
        run.output.contains(&format!(
            "{} holds the release build 271.1234. The update makes it a build from sources",
            base.display()
        )),
        "{}",
        run.output
    );
    assert!(run.output.contains("Continue? [y/N] "), "{}", run.output);
    assert_eq!(run.installs.len(), 0);
    assert_eq!(read_text(saved_file(temporary.path())), before);

    let run = run_dialog(temporary.path(), &host, &["", "y", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert_eq!(run.installs.len(), 1);
}

#[test]
fn a_broken_or_old_saved_file_counts_as_absent() {
    let temporary = TempDir::new();
    let file = saved_file(temporary.path());
    assert_eq!(read_saved_choice(&file, &Progress::silent()), None);
    write_file(&file, "{");
    assert_eq!(read_saved_choice(&file, &Progress::silent()), None);
    write_file(&file, r#"{"version":3,"home":"/a","plugins":"all"}"#);
    assert_eq!(read_saved_choice(&file, &Progress::silent()), None);
    write_file(&file, r#"{"version":1,"home":"/a","plugins":"some"}"#);
    assert_eq!(read_saved_choice(&file, &Progress::silent()), None);
    write_file(&file, r#"{"version":1,"home":"/a","plugins":"all"}"#);
    assert_eq!(
        read_saved_choice(&file, &Progress::silent()),
        Some(SavedChoice {
            version: 1,
            home: PathBuf::from("/a"),
            plugins: Plugins::All,
            homes: BTreeMap::new(),
        }),
        "version 1 has no homes per product"
    );
    write_file(
        &file,
        r#"{"version":2,"home":"/b","plugins":"none","homes":{"idea":"/a","alt":"/b"}}"#,
    );
    assert_eq!(
        read_saved_choice(&file, &Progress::silent()),
        Some(SavedChoice {
            version: 2,
            home: PathBuf::from("/b"),
            plugins: Plugins::None,
            homes: BTreeMap::from([("idea".to_owned(), PathBuf::from("/a")), ("alt".to_owned(), PathBuf::from("/b")),]),
        })
    );

    let (_, home) = locate(temporary.path(), "New");
    let typed = if MACOS {
        home.parent().unwrap().display().to_string()
    } else {
        home.display().to_string()
    };
    write_file(&file, r#"{"version":3,"home":"/a","plugins":"all"}"#);
    let run = run_dialog(temporary.path(), &FakeHost::default(), &[&typed, "y", "", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(
        run.output.contains(
            "Plugins: [1] installed plugins of this home, [2] all plugins of the plugin index, [3] only the bundled plugins [1]: "
        ),
        "the default is the installed plugins: {}",
        run.output
    );
    assert!(!run.installs[0].all_plugins);
    assert!(run.installs[0].installed_plugins);
}

#[test]
fn an_absent_home_asks_before_a_new_ide_goes_there() {
    let temporary = TempDir::new();
    let (target, home) = locate(temporary.path(), "Ideaa");
    let (other, other_home) = locate(temporary.path(), "Other");
    let typed = |base: &Path, home: &Path| {
        if MACOS {
            base.display().to_string()
        } else {
            home.display().to_string()
        }
    };
    let host = FakeHost::default();
    let run = run_dialog(
        temporary.path(),
        &host,
        &[&typed(&target, &home), "", &typed(&other, &other_home), "y", "", "", "2"],
    )
    .unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(
        run.output
            .contains(&format!("{} does not exist. Install a new IDE there? [y/N] ", target.display())),
        "{}",
        run.output
    );
    assert_eq!(run.installs[0].home, other_home);
    require_absent(&target);
}

/// The OS gives each executable with its links resolved, and the user can name the home through a link.
#[cfg(unix)]
#[test]
fn a_home_named_through_a_link_matches_the_resolved_paths_of_the_os() {
    let temporary = TempDir::new();
    let real = temporary.path().join("real");
    std::fs::create_dir_all(&real).unwrap();
    testkit::directory_symlink(&real, temporary.path().join("link"));
    let (real_base, _) = make_home(&real, "Idea", "271.SNAPSHOT");
    std::fs::create_dir_all(launcher(&real_base).parent().unwrap()).unwrap();
    let (link_base, link_home) = locate(&temporary.path().join("link"), "Idea");
    write_saved(temporary.path(), &link_home, "none");

    let watch = Watch::new(&link_base);
    let ide = process(9, &launcher(&real_base));
    assert_eq!(watch.blocking(std::slice::from_ref(&ide)).len(), 1);

    let host = FakeHost {
        ancestors: vec![ide],
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &["", ""]).unwrap();
    assert_eq!(run.code, STOPPED, "{}", run.output);
    assert!(run.output.contains("This terminal belongs to"), "{}", run.output);
}

#[test]
fn the_list_reads_only_bundles_with_a_product_info() {
    let temporary = TempDir::new();
    let info = |name: &str| join_slash(&locate(temporary.path(), name).0, PRODUCT_INFO_IN_BASE);
    write_file(info("B"), r#"{"name":"B","productCode":"PC","buildNumber":"1"}"#);
    write_file(info("A"), r#"{"name":"A","productCode":"GO","buildNumber":"1"}"#);
    write_file(info("C"), r#"{"name":"C","productCode":"IC","buildNumber":"1"}"#);
    write_file(info("D"), "{");
    write_file(temporary.path().join("E/Contents/Resources/product-info.json"), "{}");
    let (staged, _) = locate(temporary.path(), "F");
    for suffix in [NEW_SUFFIX, OLD_SUFFIX] {
        write_file(
            join_slash(&suffixed(&staged, suffix), PRODUCT_INFO_IN_BASE),
            r#"{"name":"F","productCode":"IU","buildNumber":"1"}"#,
        );
    }
    let names: Vec<String> = list_bundles(&[temporary.path().to_path_buf()])
        .into_iter()
        .map(|bundle| bundle.summary.name)
        .collect();
    assert_eq!(names, ["A", "B", "C"]);
}

#[test]
fn without_a_terminal_the_command_needs_a_home() {
    check_terminal(true).unwrap();
    require_error(check_terminal(false), "--home is required; run in a terminal for the dialog");
}

#[test]
fn a_previous_home_without_a_home_is_refused_in_place_of_the_absent_home_question() {
    let temporary = TempDir::new();
    let (base, home) = locate(temporary.path(), "Idea");
    let old = suffixed(&base, OLD_SUFFIX);
    write_file(join_slash(&old, PRODUCT_INFO_IN_BASE), r#"{"buildNumber":"271.SNAPSHOT"}"#);
    let (other, other_home) = locate(temporary.path(), "Other");
    let typed = |base: &Path, home: &Path| {
        if MACOS {
            base.display().to_string()
        } else {
            home.display().to_string()
        }
    };
    let run = run_dialog(
        temporary.path(),
        &FakeHost::default(),
        &[&typed(&base, &home), &typed(&other, &other_home), "y", "", "", "2"],
    )
    .unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(
        run.output.contains(&format!(
            "{} holds the previous IDE home, and {} does not exist",
            old.display(),
            base.display()
        )),
        "{}",
        run.output
    );
    assert_eq!(
        run.output.matches("Install a new IDE there?").count(),
        1,
        "only for the other home: {}",
        run.output
    );
    assert_eq!(run.installs[0].home, other_home, "the dialog asked for the home again");
    assert!(old.is_dir());
}

#[test]
fn the_saved_homes_of_both_products_are_rows_and_the_home_of_the_other_product_can_start() {
    let temporary = TempDir::new();
    let (idea_base, idea_home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    let (alt_base, alt_home) = make_product_home(temporary.path(), "Alt", "alt", "271.SNAPSHOT");
    write_file(
        saved_file(temporary.path()),
        format!(
            r#"{{"version":2,"home":{alt},"plugins":"none","homes":{{"idea":{idea},"alt":{alt}}}}}"#,
            alt = serde_json::to_string(&alt_home).unwrap(),
            idea = serde_json::to_string(&idea_home).unwrap(),
        ),
    );
    let host = FakeHost::default();
    let run = run_dialog(temporary.path(), &host, &["", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    let list = format!(
        "  IntelliJ IDEA\n    [1] IntelliJ IDEA 2027.1 (271.SNAPSHOT): {}\n  Alt IDE\n    [2] Alt 2027.1 \
         (271.SNAPSHOT): {}\n  [3] Another path\nSelect a home [2]: ",
        idea_base.display(),
        alt_base.display()
    );
    assert!(run.output.contains(&list), "{}", run.output);
    assert_eq!(run.installs[0].home, alt_home);
    assert_eq!(run.installs[0].product.as_deref(), Some("alt"));
    assert!(
        run.output.contains("Start: [1] Alt IDE, [2] IntelliJ IDEA, [3] nothing [1]: "),
        "{}",
        run.output
    );
    assert_eq!(*host.launches.borrow(), [idea_base], "the other product starts");
    assert_eq!(
        read_saved(temporary.path()).homes,
        BTreeMap::from([("idea".to_owned(), idea_home), ("alt".to_owned(), alt_home)])
    );
}

#[test]
fn a_home_of_another_ide_is_refused_and_the_dialog_asks_again() {
    let temporary = TempDir::new();
    let (pycharm_base, pycharm_home) = locate(temporary.path(), "PyCharm");
    write_file(
        join_slash(&pycharm_base, PRODUCT_INFO_IN_BASE),
        r#"{"name":"PyCharm","productCode":"PC","buildNumber":"271.SNAPSHOT"}"#,
    );
    let (base, home) = make_product_home(temporary.path(), "Alt", "alt", "271.SNAPSHOT");
    let run = run_dialog(
        temporary.path(),
        &FakeHost::default(),
        &[&typed(&pycharm_base, &pycharm_home), &typed(&base, &home), "", "2"],
    )
    .unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(
        run.output.contains(&format!(
            "{} holds PyCharm (product code PC), and update-ide installs only IntelliJ IDEA or Alt IDE",
            pycharm_base.display()
        )),
        "{}",
        run.output
    );
    assert_eq!(run.installs.len(), 1);
    assert_eq!(run.installs[0].home, home);
    assert_eq!(run.installs[0].product.as_deref(), Some("alt"), "the home decides the product");
}
