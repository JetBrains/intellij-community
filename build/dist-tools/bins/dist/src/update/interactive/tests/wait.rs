// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! Tests of the wait for a running IDE of the home and of the process facts that the wait reads.

use super::*;

#[test]
fn a_running_launcher_makes_the_dialog_wait_until_it_exits() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let ide = process(42, &launcher(&base));
    let jbr = process(43, &base.join("jbr/bin/java"));
    let host = FakeHost {
        snapshots: RefCell::new(VecDeque::from([
            vec![ide.clone(), jbr.clone()],
            vec![ide.clone(), jbr.clone()],
            vec![ide, jbr.clone()],
            vec![jbr],
        ])),
        staged: Some(suffixed(&base, NEW_SUFFIX)),
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &["", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    let name = base.file_name().unwrap().to_string_lossy();
    assert!(
        run.output.contains(&format!(
            "{name} runs. The build goes on, and you quit the IDE when the new home is staged."
        )),
        "{}",
        run.output
    );
    assert_eq!(
        run.output
            .matches(&format!("Quit {name} to replace it. Waiting for the process(es) 42..."))
            .count(),
        1
    );
    assert_eq!(run.output.matches("They do not stop the replacement").count(), 1, "{}", run.output);
    assert!(
        run.output.find("Quit ").unwrap() < run.output.find("They do not stop").unwrap(),
        "the other processes come after the IDE stops: {}",
        run.output
    );
    assert!(
        run.output.contains(&format!("  43 {}", base.join("jbr/bin/java").display())),
        "{}",
        run.output
    );
    assert_eq!(
        *host.sleeps.borrow(),
        3,
        "two waits for the launcher, one pause before the second check"
    );
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
}

#[test]
fn a_launcher_that_starts_during_the_build_makes_the_dialog_wait() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let host = FakeHost {
        snapshots: RefCell::new(VecDeque::from([Vec::new(), vec![process(7, &launcher(&base))], Vec::new()])),
        staged: Some(suffixed(&base, NEW_SUFFIX)),
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &["", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(!run.output.contains("The build goes on"), "{}", run.output);
    assert!(run.output.contains("Waiting for the process(es) 7..."), "{}", run.output);
    assert_eq!(
        *host.sleeps.borrow(),
        2,
        "one wait for the launcher, one pause before the second check"
    );
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
}

#[test]
fn without_detection_the_dialog_asks_to_quit_the_ide() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let host = FakeHost {
        no_detection: true,
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &["", ""]).unwrap();
    assert_eq!(run.code, STOPPED, "{}", run.output);
    assert!(run.output.contains("Quit the IDE if it runs, then press Enter."), "{}", run.output);
    assert!(run.output.contains("The next run removes it."), "{}", run.output);
    assert!(installed_build(&base).contains("271.SNAPSHOT"));
    assert!(suffixed(&base, NEW_SUFFIX).is_dir(), "the staged home stays");

    let run = run_dialog(temporary.path(), &host, &["", "", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
}

#[test]
fn a_java_process_of_the_ide_blocks_and_a_gradle_daemon_does_not() {
    let temporary = TempDir::new();
    let base = temporary.path().join("idea");
    std::fs::create_dir_all(base.join("bin")).unwrap();
    let watch = Watch::with_launchers(&base, &[base.join("bin")]);
    let java = base.join("jbr/bin/java");
    let with = |pid, executable: &Path, arguments: &[&str]| ProcessInfo {
        pid,
        executable: executable.to_path_buf(),
        arguments: arguments.iter().map(|argument| (*argument).to_owned()).collect(),
    };
    let class_path = format!("{}/lib/util.jar", base.display());
    let processes = [
        with(1, &java, &["java", "-cp", "x.jar", "com.intellij.idea.Main"]),
        with(2, &java, &["java", "org.gradle.launcher.daemon.bootstrap.GradleDaemon"]),
        with(
            3,
            Path::new("/usr/bin/java"),
            &["java", "-cp", &class_path, "com.intellij.idea.Main"],
        ),
        with(
            4,
            Path::new("/usr/bin/java"),
            &["java", "-cp", "/other/lib.jar", "com.intellij.idea.Main"],
        ),
        with(5, &base.join("bin/fsnotifier"), &[]),
        with(6, Path::new("/usr/bin/zsh"), &[]),
    ];
    let pids = |list: Vec<&ProcessInfo>| list.iter().map(|process| process.pid).collect::<Vec<_>>();
    assert_eq!(pids(watch.blocking(&processes)), [1, 3, 5]);
    assert_eq!(pids(watch.others(&processes)), [2]);
}

#[test]
fn the_launchers_come_from_the_existing_home_and_fall_back_to_bin() {
    let temporary = TempDir::new();
    let home = temporary.path().join("idea");
    let product_info = home.join("product-info.json");
    write_file(
        &product_info,
        r#"{"buildNumber":"271.SNAPSHOT","launch":[{"launcherPath":"bin/idea"},{"launcherPath":"bin/idea"},{"launcherPath":"other/idea"}]}"#,
    );
    assert_eq!(launcher_directories(&home, &product_info), [home.join("bin"), home.join("other")]);
    write_file(&product_info, r#"{"buildNumber":"271.SNAPSHOT","launch":[{}]}"#);
    assert_eq!(launcher_directories(&home, &product_info), [home.join("bin")]);
    assert_eq!(launcher_directories(&home, &home.join("absent.json")), [home.join("bin")]);
}

#[test]
fn an_ancestor_below_the_home_stops_the_dialog_before_the_build() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    let host = FakeHost {
        ancestors: vec![process(2, Path::new("/bin/zsh")), process(1, &launcher(&base))],
        ..FakeHost::default()
    };
    let typed = if MACOS {
        base.display().to_string()
    } else {
        home.display().to_string()
    };
    let run = run_dialog(temporary.path(), &host, &[&typed, "2"]).unwrap();
    assert_eq!(run.code, STOPPED, "{}", run.output);
    assert!(run.output.contains("This terminal belongs to"), "{}", run.output);
    assert!(run.output.contains("Run the dialog in another terminal"), "{}", run.output);
    assert_eq!(run.installs.len(), 0);
    assert_eq!(
        read_saved(temporary.path()),
        SavedChoice {
            version: 2,
            home: home.clone(),
            plugins: Plugins::All,
            homes: BTreeMap::from([("idea".to_owned(), home)]),
        }
    );
}

/// The real process list holds this test process with its resolved executable, and this process has a parent.
#[cfg(any(target_os = "macos", target_os = "linux"))]
#[test]
fn the_process_list_of_the_os_holds_this_process() {
    let executable = fscopy::real_path(&std::env::current_exe().unwrap()).unwrap();
    let own = std::process::id();
    let processes = crate::update::interactive::os::processes().expect("a process list");
    let found = processes.iter().find(|process| process.pid == own).expect("this process");
    assert_eq!(found.executable, executable);
    // A PID namespace of a Linux sandbox can leave no parent above pid 1, so only macOS checks the parents.
    if cfg!(target_os = "macos") {
        assert_ne!(crate::update::interactive::os::ancestors().len(), 0);
    }
}

#[test]
fn the_proc_files_of_linux_give_the_parent_and_the_arguments() {
    assert_eq!(parent_of_stat(b"123 (a (b) c) S 45 123 123 0"), Some(45));
    assert_eq!(parent_of_stat(b"garbage"), None);
    assert_eq!(
        arguments_of_cmdline(b"java\0-cp\0a:b\0com.intellij.idea.Main\0"),
        ["java", "-cp", "a:b", "com.intellij.idea.Main"]
    );
}

#[test]
fn a_launcher_that_runs_again_between_the_two_checks_keeps_the_dialog_waiting() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let ide = process(5, &launcher(&base));
    let host = FakeHost {
        snapshots: RefCell::new(VecDeque::from([
            vec![ide.clone()],
            vec![ide.clone()],
            Vec::new(),
            vec![ide],
            Vec::new(),
        ])),
        staged: Some(suffixed(&base, NEW_SUFFIX)),
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &["", "", "2"]).unwrap();
    assert_eq!(run.code, 0, "{}", run.output);
    assert_eq!(run.output.matches("Quit ").count(), 1, "{}", run.output);
    assert_eq!(*host.sleeps.borrow(), 4, "the apply step came after the last two empty checks");
    assert!(installed_build(&base).contains("272.SNAPSHOT"));
}

#[test]
fn an_ancestor_that_is_an_ide_only_by_its_class_path_stops_the_dialog() {
    let temporary = TempDir::new();
    let (base, home) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    write_saved(temporary.path(), &home, "none");
    let class_path = format!("{}/lib/util.jar", base.display());
    let java = ProcessInfo {
        pid: 3,
        executable: PathBuf::from("/usr/lib/jvm/bin/java"),
        arguments: ["java", "-cp", class_path.as_str(), "com.intellij.idea.Main"]
            .iter()
            .map(|argument| (*argument).to_owned())
            .collect(),
    };
    let host = FakeHost {
        ancestors: vec![process(2, Path::new("/bin/bash")), java],
        ..FakeHost::default()
    };
    let run = run_dialog(temporary.path(), &host, &["", ""]).unwrap();
    assert_eq!(run.code, STOPPED, "{}", run.output);
    assert!(run.output.contains("This terminal belongs to"), "{}", run.output);
    assert_eq!(run.installs.len(), 0);
}

/// Windows compares names without case, and a process can name its executable in another case than the saved home.
#[cfg(windows)]
#[test]
fn a_launcher_in_another_case_is_a_launcher_of_the_home_on_windows() {
    let temporary = TempDir::new();
    let (base, _) = make_home(temporary.path(), "Idea", "271.SNAPSHOT");
    std::fs::create_dir_all(launcher(&base).parent().unwrap()).unwrap();
    let watch = Watch::new(&base);
    let upper = PathBuf::from(launcher(&base).to_string_lossy().to_uppercase());
    let ide = process(9, &upper);
    let jbr = process(10, &PathBuf::from(base.join("jbr/bin/java.exe").to_string_lossy().to_uppercase()));
    let processes = [ide, jbr];
    assert_eq!(watch.blocking(&processes), [&processes[0]]);
    assert_eq!(watch.others(&processes), [&processes[1]]);
}

/// The process list of Windows holds this test process with its executable.
#[cfg(windows)]
#[test]
fn the_process_list_of_windows_holds_this_process() {
    let processes = crate::update::interactive::os::processes().unwrap();
    let this = processes.iter().find(|process| process.pid == std::process::id()).unwrap();
    assert_eq!(
        this.executable.file_name(),
        std::env::current_exe().unwrap().file_name(),
        "{processes:?}"
    );
}
