//! The one thing this module does that no fake can stand in for is start a real process, and the suite has to do it
//! without a shell: `/bin/sh` is not there on Windows, where `bt.cmd` runs. So the child is this test binary
//! re-executed to run [`child_process`] alone, and a variable set on that one command tells it what to do. The
//! variable is set on the child's [`Command`] only, never on this process, so parallel tests cannot see each other's.

use std::io::Write;
use std::path::Path;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::Duration;

use pretty_assertions::assert_eq;

use super::*;
use crate::test_repo::{git_in, repository_dir, write_in};

const CHILD_VARIABLE: &str = "AVL_BT_OS_RUNTIME_CHILD";

// The markers the truncation case looks for: the head has to be gone and the tail has to be there.
const FLOOD_HEAD: &str = "the first line, which the tail must have dropped";
const FLOOD_TAIL: &str = "the last line, which the tail must have kept";

/// The child half of this binary. Run on its own it does nothing; re-executed by [`child`] it writes to the
/// descriptors directly and exits, so the harness never reports and none of its own summary reaches what the spawn
/// collected.
#[test]
#[ignore = "the child process of the spawn tests, which run it themselves"]
fn child_process() {
    let Ok(script) = std::env::var(CHILD_VARIABLE) else {
        return;
    };
    let mut stdout = io::stdout();
    let code = match script.as_str() {
        "streams" => {
            let _ = stdout.write_all(b"said on stdout\n");
            let _ = stdout.flush();
            let _ = io::stderr().write_all(b"said on stderr\n");
            3
        }
        "flood" => {
            // More than twice the retained limit, so the trimming runs and the assertions see its result rather than
            // one long buffer cut once at the end.
            let _ = writeln!(stdout, "{FLOOD_HEAD}");
            let line = format!("{}\n", "x".repeat(1023));
            for _ in 0..2 * MAX_RETAINED_OUTPUT / line.len() {
                let _ = stdout.write_all(line.as_bytes());
            }
            // On the same descriptor as the flood: two descriptors arrive in no particular order, and this line has
            // to be the last thing written.
            let _ = writeln!(stdout, "{FLOOD_TAIL}");
            0
        }
        "stream-live" => {
            let _ = writeln!(stdout, "first-live-line");
            let _ = stdout.flush();
            thread::sleep(Duration::from_millis(200));
            let _ = writeln!(stdout, "second-live-line");
            0
        }
        "cwd" => {
            #[expect(
                clippy::disallowed_methods,
                reason = "the parent resolves the expected directory with the same call, so both sides agree on /private on macOS"
            )]
            let _ = write!(
                stdout,
                "cwd={}",
                std::env::current_dir()
                    .and_then(|dir| dir.canonicalize())
                    .map_or_default(|dir| dir.display().to_string())
            );
            0
        }
        script if script.starts_with("git-isolation:") => {
            // The repository of the parent, which the inherited variables of git name a different one.
            let repo = Path::new(&script["git-isolation:".len()..]);
            write_in(repo, "module/Driver.kt", "first\n");
            git_in(repo, &["init", "-q", "-b", "main"]);
            git_in(repo, &["add", "module/Driver.kt"]);
            git_in(repo, &["commit", "-q", "-m", "first"]);
            git_in(repo, &["branch", "published"]);
            let read = OsRuntime::builder(repo).build().revision_text("HEAD", "module/Driver.kt");
            i32::from(read.ok().flatten().as_deref() != Some("first\n"))
        }
        script if script.starts_with("spawn-probe:") => {
            // The child and its own child run the same script. The marker file tells them apart: the first one makes
            // it and spawns, the second one finds it and reports what it inherited.
            let marker = Path::new(&script["spawn-probe:".len()..]);
            if marker.exists() {
                let _ = write!(
                    stdout,
                    "GIT_DIR {}",
                    if std::env::var_os("GIT_DIR").is_some() {
                        "inherited"
                    } else {
                        "removed"
                    }
                );
                0
            } else {
                std::fs::write(marker, "").expect("the marker of the probe");
                let ran = spawn_child(None, &child_argv(), None);
                let _ = write!(stdout, "{}", ran.output);
                ran.exit_code
            }
        }
        script => {
            if let Some(Ok(milliseconds)) = script.strip_prefix("sleep:").map(str::parse::<u64>) {
                thread::sleep(Duration::from_millis(milliseconds));
                0
            } else {
                let _ = writeln!(io::stderr(), "unknown child script {script}");
                98
            }
        }
    };
    let _ = stdout.flush();
    std::process::exit(code);
}

/// The argv that re-executes this binary as [`child_process`].
fn child_argv() -> Vec<OsString> {
    let exe = std::env::current_exe().expect("a test binary knows its own path");
    [
        exe.into_os_string(),
        "--exact".into(),
        "os_runtime::tests::child_process".into(),
        "--ignored".into(),
        "--nocapture".into(),
        "--test-threads=1".into(),
        "-q".into(),
    ]
    .into()
}

/// The child's command in `dir`, armed with the script it runs.
fn child(dir: Option<&Path>, script: &str) -> Command {
    let mut command = command_for(dir, &child_argv()).expect("the argv is not empty");
    command.env(CHILD_VARIABLE, script);
    command
}

#[test]
fn both_of_a_childs_streams_are_collected_and_its_exit_code_is_answered() {
    let result = run_to_end(child(None, "streams"), HEARTBEAT_INTERVAL, None, None);
    assert_eq!(result.exit_code, 3, "{}", result.output);
    // Merged, not one or the other: bazel puts its progress on stderr and its results on stdout, and a failed run
    // is diagnosed from both.
    assert!(result.output.contains("said on stdout"), "{}", result.output);
    assert!(result.output.contains("said on stderr"), "{}", result.output);
}

/// The tail, because a lane run's bazel output is megabytes and only its end says why it failed.
#[test]
fn output_is_truncated_to_its_tail() {
    let result = run_to_end(child(None, "flood"), HEARTBEAT_INTERVAL, None, None);
    assert_eq!(result.exit_code, 0, "{}", &result.output[..200.min(result.output.len())]);
    assert!(result.output.len() <= MAX_RETAINED_OUTPUT, "{}", result.output.len());
    // And close to the limit: the child wrote twice it, so a tail far short of the limit would mean the trimming
    // threw away more than the head.
    assert!(result.output.len() >= MAX_RETAINED_OUTPUT - 1024, "{}", result.output.len());
    assert!(!result.output.contains(FLOOD_HEAD), "nothing was truncated");
    assert!(
        result.output.contains(FLOOD_TAIL),
        "the tail was dropped, which is the half that says what happened"
    );
}

/// Live streaming forwards every line without truncating at [`MAX_RETAINED_OUTPUT`], while the returned tail stays
/// bounded.
#[test]
fn streaming_forwards_every_line_without_truncating_and_delivers_in_real_time() {
    let lines = Mutex::new(Vec::<String>::new());
    let sink = |line: &str| lines.lock().unwrap().push(line.to_owned());
    let result = run_to_end(child(None, "flood"), HEARTBEAT_INTERVAL, None, Some(&sink));
    assert_eq!(result.exit_code, 0);
    assert!(result.output.len() <= MAX_RETAINED_OUTPUT, "{}", result.output.len());
    let streamed = lines.into_inner().unwrap();
    assert!(streamed.iter().any(|line| line == FLOOD_HEAD), "head was truncated");
    assert_eq!(streamed.last().map(String::as_str), Some(FLOOD_TAIL));
    assert!(!result.output.contains(FLOOD_HEAD), "returned tail must stay bounded");
    assert!(streamed.len() > 200, "got only {} streamed lines", streamed.len());

    // Live delivery: the first line arrives while the child is still sleeping before the second line.
    let first_seen = Mutex::new(None::<Instant>);
    let second_seen = Mutex::new(None::<Instant>);
    let live_sink = |line: &str| {
        if line == "first-live-line" {
            *first_seen.lock().unwrap() = Some(Instant::now());
        } else if line == "second-live-line" {
            *second_seen.lock().unwrap() = Some(Instant::now());
        }
    };
    let live = run_to_end(child(None, "stream-live"), HEARTBEAT_INTERVAL, None, Some(&live_sink));
    assert_eq!(live.exit_code, 0);
    let first = first_seen.into_inner().unwrap().expect("first line streamed");
    let second = second_seen.into_inner().unwrap().expect("second line streamed");
    assert!(
        second.saturating_duration_since(first) >= Duration::from_millis(80),
        "first line did not arrive before the child slept"
    );
}

/// A cut may not leave the tail starting mid-character: the output travels inside a JSON envelope an agent reads,
/// and a split character would arrive there as a replacement character.
#[test]
fn the_tail_starts_between_characters_rather_than_inside_one() {
    // Two bytes per character against an odd limit, so the cut lands mid-character however the text is aligned.
    let mut tail = Tail::new(5);
    tail.push("é".repeat(8).as_bytes());
    assert_eq!(tail.text(), "éé");
}

/// 127 rather than an error, because that is a run outcome the classifier reads as infrastructure rather than one
/// every caller would have to re-classify.
#[test]
fn a_command_that_cannot_start_is_an_infra_exit() {
    let dir = tempfile::tempdir().expect("a temporary directory");
    let absent = dir.path().join("not-a-program");
    let result = spawn_child(None, &[absent.into_os_string()], None);
    assert_eq!(result.exit_code, 127, "{result:?}");
    assert!(result.output.contains("not-a-program"), "{result:?}");
    let empty = spawn_child(None, &[], None);
    assert_eq!(empty.exit_code, 127);
    assert_ne!(empty.output, "");
}

/// The controller's spawn, which is a refusal: a selector is resolved from inside a held lease.
#[test]
fn refusing_to_spawn_starts_nothing_and_says_what_it_was_asked() {
    let argv: Vec<OsString> = ["/bin/sh", "bazel.cmd", "test", "//plugins/sample/..."].map(OsString::from).into();
    let result = refuse_spawn(&argv);
    assert_eq!(result.exit_code, 127);
    assert!(result.output.contains("must not spawn"), "{}", result.output);
    assert!(result.output.contains("//plugins/sample/..."), "{}", result.output);
    // And a runtime that was never told what spawning means for it refuses too, rather than inheriting one.
    let dir = tempfile::tempdir().expect("a temporary directory");
    let silent = OsRuntime::builder(dir.path()).build().spawn(&[OsString::from("bazel")], None);
    assert_eq!(silent.exit_code, 127);
    assert!(silent.output.contains("must not spawn"), "{}", silent.output);
}

/// A long bazel run must not look hung, so the heartbeat beats while the child is alive, and never after it,
/// because a progress line arriving late would interleave with the digest.
#[test]
fn the_heartbeat_beats_while_the_child_runs_and_stops_with_it() {
    let beats = AtomicU64::new(0);
    let last = AtomicU64::new(0);
    let beat = |elapsed: u64| {
        beats.fetch_add(1, Ordering::SeqCst);
        last.store(elapsed, Ordering::SeqCst);
    };
    let result = run_to_end(child(None, "sleep:200"), Duration::from_millis(5), Some(&beat), None);
    assert_eq!(result.exit_code, 0, "{}", result.output);
    let seen = beats.load(Ordering::SeqCst);
    assert!(seen > 0, "nothing reported that the child was still running");
    assert!(last.load(Ordering::SeqCst) > 0);
    thread::sleep(Duration::from_millis(50));
    assert_eq!(
        beats.load(Ordering::SeqCst),
        seen,
        "the heartbeat kept beating after the child was gone"
    );
}

/// `bazel.cmd` is spawned with the checkout as its working directory, which is what makes a repo-relative target
/// pattern resolve.
#[test]
fn a_child_runs_in_the_directory_it_was_given() {
    let dir = tempfile::tempdir().expect("a temporary directory");
    let entered = run_to_end(child(Some(dir.path()), "cwd"), HEARTBEAT_INTERVAL, None, None);
    #[expect(
        clippy::disallowed_methods,
        reason = "the child reports its directory through the same call, so both sides agree on /private on macOS"
    )]
    let want = dir.path().canonicalize().expect("the directory exists");
    assert_eq!(entered.exit_code, 0, "{}", entered.output);
    assert!(entered.output.ends_with(&format!("cwd={}", want.display())), "{}", entered.output);
    // A directory it could not enter refuses rather than running somewhere else.
    let absent = spawn_child(Some(&dir.path().join("gone")), &child_argv(), None);
    assert_eq!(absent.exit_code, 127, "{absent:?}");
}

#[test]
fn the_runtime_answers_for_the_host_and_routes_its_two_sinks() {
    let said = Arc::new(Mutex::new(Vec::<String>::new()));
    let failed = Arc::new(Mutex::new(Vec::<String>::new()));
    let host = OsRuntime::builder("/repo")
        .write({
            let said = Arc::clone(&said);
            move |text| said.lock().unwrap().push(text.to_owned())
        })
        .write_error({
            let failed = Arc::clone(&failed);
            move |text| failed.lock().unwrap().push(text.to_owned())
        })
        .build();
    assert_eq!(host.repo_root(), Path::new("/repo"));
    assert_eq!(host.platform(), Platform::current());
    assert!(host.now_ms() > 0);
    host.write("digest");
    host.write_error("progress");
    assert_eq!(*said.lock().unwrap(), ["digest"]);
    assert_eq!(*failed.lock().unwrap(), ["progress"]);
}

/// The sink a consumer that passes nothing gets: one line per call, which is where the runtime's contract puts the
/// newline, in the sink rather than in its callers.
#[test]
fn the_default_sink_appends_the_newline_its_callers_do_not() {
    let mut buffer = Vec::new();
    write_line(&mut buffer, "first");
    write_line(&mut buffer, "second");
    assert_eq!(String::from_utf8_lossy(&buffer), "first\nsecond\n");
}

/// What splitting on `\n` yields, streamed: the empty last line of a file ending in a newline, a truncated one kept
/// whole, a `\r` stripped only before a newline, and nothing at all for a file that is not there.
#[test]
fn lines_are_split_the_way_the_bep_reader_expects() {
    let dir = tempfile::tempdir().expect("a temporary directory");
    let host = OsRuntime::builder(dir.path()).build();
    let file = dir.path().join("bep.json");
    std::fs::write(&file, "one\r\ntwo\n{\"trunc\r").expect("the file is writable");
    assert_eq!(host.read_lines(&file).collect::<Vec<_>>(), ["one", "two", "{\"trunc\r"]);
    std::fs::write(&file, "one\n").expect("the file is writable");
    assert_eq!(host.read_lines(&file).collect::<Vec<_>>(), ["one", ""]);
    assert_eq!(host.read_lines(&dir.path().join("gone")).count(), 0);
    // The temporary file is a fresh one, and removing it twice is fine.
    let temporary = host.temp_file("avl-bt-test");
    assert!(temporary.exists());
    host.remove(&temporary).expect("the file is removable");
    host.remove(&temporary).expect("an absent file is removed already");
}

/// Makes `main` a repository with one commit of every file in it.
fn commit_everything(main: &Path) {
    git_in(main, &["init", "-q"]);
    git_in(main, &["add", "-A"]);
    git_in(main, &["commit", "-q", "-m", "first"]);
}

/// Adds the linked work tree `lease` next to `main`, at the detached HEAD of `main`, and returns its path.
fn add_lease(main: &Path) -> PathBuf {
    git_in(main, &["worktree", "add", "-q", "--detach", "../lease"]);
    main.parent().expect("a parent of the main checkout").join("lease")
}

/// A revision reads a file as the commit holds it, answers no text for a file that the commit does not hold, and is an
/// error when the checkout holds no such commit.
#[test]
fn a_revision_reads_its_files() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path();
    let git = |args: &[&str]| git_in(repo, args);
    std::fs::create_dir_all(repo.join("module")).expect("mkdir");
    std::fs::write(repo.join("module/Driver.kt"), "first\n").expect("write");
    git(&["init", "-q", "-b", "main"]);
    git(&["add", "module/Driver.kt"]);
    git(&["commit", "-q", "-m", "first"]);
    let base = git(&["rev-parse", "HEAD"]);
    std::fs::write(repo.join("module/Driver.kt"), "second\n").expect("write");
    git(&["commit", "-q", "-am", "second"]);

    let host = OsRuntime::builder(repo).build();
    assert_eq!(
        host.revision_text(&base, "module/Driver.kt").expect("git reads"),
        Some("first\n".to_owned())
    );
    assert_eq!(
        host.revision_text("HEAD", "module/Driver.kt").expect("git reads"),
        Some("second\n".to_owned())
    );
    assert_eq!(host.revision_text(&base, "module/Gone.kt").expect("git reads"), None);
    host.revision_text("no-such-revision", "module/Driver.kt")
        .expect_err("the checkout holds no such revision");
}

/// The changed paths since the merge base hold the commits after it, the index, the work tree, a deleted file and an
/// untracked file under an untracked directory, and no ignored file.
#[test]
fn the_changed_paths_hold_the_commits_and_the_local_changes() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path().join("main");
    for path in ["a/Committed.kt", "a/Edited.kt", "a/Deleted.kt", "a/Same.kt"] {
        write_in(&repo, path, "first\n");
    }
    write_in(&repo, ".gitignore", "out/\n");
    commit_everything(&repo);
    git_in(&repo, &["branch", "-q", "published"]);
    write_in(&repo, "a/Committed.kt", "second\n");
    git_in(&repo, &["commit", "-q", "-am", "second"]);
    write_in(&repo, "a/Edited.kt", "local\n");
    write_in(&repo, "a/Staged.kt", "new\n");
    git_in(&repo, &["add", "a/Staged.kt"]);
    std::fs::remove_file(repo.join("a/Deleted.kt")).expect("delete");
    write_in(&repo, "b/c/Untracked.kt", "new\n");
    write_in(&repo, "out/Ignored.kt", "new\n");

    let host = OsRuntime::builder(&repo).build();
    let merge_base = host.merge_base("published").expect("the branch meets HEAD");
    assert_eq!(merge_base, git_in(&repo, &["rev-parse", "published"]));
    assert_eq!(
        host.changed_paths(&merge_base).expect("git lists the paths"),
        ["a/Committed.kt", "a/Deleted.kt", "a/Edited.kt", "a/Staged.kt", "b/c/Untracked.kt"]
    );
    host.merge_base("no-such-branch").expect_err("the checkout holds no such branch");
}

/// A snapshot holds the whole work tree and changes nothing of the checkout. Two snapshots differ only in what changed
/// between them, also for a file that git does not track.
#[test]
fn a_snapshot_holds_the_work_tree_and_leaves_the_checkout_as_it_is() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path().join("main");
    for path in ["a/Edited.kt", "a/Deleted.kt", "a/Same.kt", "a/Kind"] {
        write_in(&repo, path, "first\n");
    }
    write_in(&repo, ".gitignore", "out/\n");
    commit_everything(&repo);
    write_in(&repo, "a/Edited.kt", "local\n");
    write_in(&repo, "a/Staged.kt", "new\n");
    git_in(&repo, &["add", "a/Staged.kt"]);
    std::fs::remove_file(repo.join("a/Deleted.kt")).expect("delete");
    std::fs::remove_file(repo.join("a/Kind")).expect("delete");
    write_in(&repo, "a/Kind/Nested.kt", "a directory now\n");
    write_in(&repo, "b/c/Untracked.kt", "new\n");
    write_in(&repo, "out/Ignored.kt", "new\n");
    let status = || git_in(&repo, &["status", "--porcelain", "--untracked-files=all"]);
    let before = (
        status(),
        git_in(&repo, &["rev-parse", "HEAD"]),
        git_in(&repo, &["ls-files", "--stage"]),
    );

    let host = OsRuntime::builder(&repo).build();
    let head = before.1.clone();
    let first = host.snapshot(&head).expect("git writes the work tree");
    assert_eq!(
        (
            status(),
            git_in(&repo, &["rev-parse", "HEAD"]),
            git_in(&repo, &["ls-files", "--stage"])
        ),
        before
    );
    assert_eq!(git_in(&repo, &["rev-parse", &format!("{first}^")]), head);
    assert_eq!(
        host.paths_between(&head, &first).expect("git compares the trees"),
        host.changed_paths(&head).expect("git lists the paths")
    );
    assert_eq!(git_in(&repo, &["show", &format!("{first}:b/c/Untracked.kt")]), "new");

    write_in(&repo, "b/c/Untracked.kt", "edited\n");
    write_in(&repo, "b/c/Second.kt", "new\n");
    let second = host.snapshot(&head).expect("git writes the work tree");
    assert_eq!(
        host.paths_between(&first, &second).expect("git compares the trees"),
        ["b/c/Second.kt", "b/c/Untracked.kt"]
    );
    let leftovers: Vec<String> = std::fs::read_dir(repo.join(".git"))
        .expect("the git directory")
        .filter_map(|entry| entry.ok()?.file_name().into_string().ok())
        .filter(|name| name.starts_with("bt-snapshot-"))
        .collect();
    assert_eq!(leftovers, Vec::<String>::new());
}

/// The narrow base has the Kotlin and Java files of the base and every other file of the snapshot, and it changes nothing
/// of the checkout. The index of the checkout can be away from both commits, also by a merge conflict.
#[test]
fn a_narrow_base_differs_from_the_snapshot_only_in_the_files_with_its_endings() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path().join("main");
    for path in [
        "Edited.kt",
        "Deleted.kt",
        "Old.java",
        "edited.rs",
        "deleted.rs",
        "undone.rs",
        "same.rs",
        "conflict.rs",
        "Conflict.kt",
    ] {
        write_in(&repo, &format!("a/{path}"), "first\n");
    }
    commit_everything(&repo);
    let base = git_in(&repo, &["rev-parse", "HEAD"]);
    git_in(&repo, &["checkout", "-q", "-b", "theirs"]);
    for path in ["conflict.rs", "Conflict.kt"] {
        write_in(&repo, &format!("a/{path}"), "theirs\n");
    }
    git_in(&repo, &["commit", "-q", "-am", "theirs"]);
    git_in(&repo, &["checkout", "-q", "-b", "ours", &base]);
    for path in ["Edited.kt", "edited.rs", "undone.rs", "conflict.rs", "Conflict.kt"] {
        write_in(&repo, &format!("a/{path}"), "second\n");
    }
    git_in(&repo, &["commit", "-q", "-am", "ours"]);
    write_in(&repo, "a/undone.rs", "first\n");
    write_in(&repo, "a/Staged.java", "new\n");
    write_in(&repo, "a/staged.rs", "new\n");
    git_in(&repo, &["add", "a/Staged.java", "a/staged.rs"]);
    for path in ["Deleted.kt", "deleted.rs"] {
        std::fs::remove_file(repo.join("a").join(path)).expect("delete");
    }
    write_in(&repo, "b/Untracked.kt", "new\n");
    write_in(&repo, "b/untracked.rs", "new\n");

    let host = OsRuntime::builder(&repo).build();
    let state = || {
        (
            git_in(&repo, &["status", "--porcelain", "--untracked-files=all"]),
            git_in(&repo, &["rev-parse", "HEAD"]),
            git_in(&repo, &["ls-files", "--stage"]),
        )
    };
    let check = |conflict: bool| {
        let before = state();
        let snapshot = host.snapshot(&base).expect("git writes the work tree");
        let narrow = host.narrow_base(&base, &snapshot, &[".kt", ".java"]).expect("git writes the base");
        assert_eq!(state(), before, "conflict {conflict}");
        assert_eq!(git_in(&repo, &["rev-parse", &format!("{narrow}^")]), base);
        let jvm = ["a/Conflict.kt", "a/Deleted.kt", "a/Edited.kt", "a/Staged.java", "b/Untracked.kt"];
        let other = ["a/conflict.rs", "a/deleted.rs", "a/edited.rs", "a/staged.rs", "b/untracked.rs"];
        assert_eq!(
            host.paths_between(&narrow, &snapshot).expect("git compares"),
            jvm,
            "conflict {conflict}"
        );
        assert_eq!(
            host.paths_between(&base, &narrow).expect("git compares"),
            other,
            "conflict {conflict}"
        );
    };
    check(false);

    git_in(&repo, &["commit", "-q", "-m", "staged"]);
    for path in ["a/Deleted.kt", "a/deleted.rs"] {
        git_in(&repo, &["rm", "-q", "--cached", path]);
    }
    git_in(&repo, &["commit", "-q", "-m", "deleted"]);
    git_in(&repo, &["add", "a/undone.rs"]);
    git_in(&repo, &["commit", "-q", "-m", "undone"]);
    let merged = git_command()
        .arg("-C")
        .arg(&repo)
        .args(["merge", "-q", "theirs"])
        .output()
        .expect("git runs");
    assert!(!merged.status.success(), "both sides changed the same line");
    assert!(git_in(&repo, &["status", "--porcelain"]).contains("UU a/conflict.rs"));
    check(true);
}

/// Each work tree keeps its own last green snapshot. A garbage collection that removed the commit leaves no snapshot
/// and no broken checkout.
#[test]
fn a_green_snapshot_belongs_to_its_work_tree_and_can_go_with_a_garbage_collection() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path().join("main");
    write_in(&repo, "a.txt", "first\n");
    commit_everything(&repo);
    let lease = OsRuntime::builder(add_lease(&repo)).build();
    let main = OsRuntime::builder(&repo).build();
    let head = git_in(&repo, &["rev-parse", "HEAD"]);
    assert_eq!(lease.green_snapshot().expect("git reads the file"), None);

    write_in(&dir.path().join("lease"), "b.txt", "new\n");
    let commit = lease.snapshot(&head).expect("git writes the work tree");
    lease.set_green_snapshot(&commit).expect("git writes the file");
    git_in(&repo, &["gc", "-q"]);
    assert_eq!(
        lease.green_snapshot().expect("git reads the file"),
        Some(Snapshot { commit, parent: head })
    );
    assert_eq!(main.green_snapshot().expect("git reads the file"), None);
    git_in(&repo, &["gc", "-q", "--prune=now"]);
    assert_eq!(lease.green_snapshot().expect("git reads the file"), None);
    git_in(&dir.path().join("lease"), &["fsck", "--full"]);
}

/// A rebase of the base branch rewrites the commits that `HEAD` started from. They stay outside the change of `HEAD`.
#[test]
fn a_rebase_of_the_base_branch_keeps_its_commits_outside_the_change() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path().join("main");
    write_in(&repo, "a/Base.kt", "first\n");
    commit_everything(&repo);
    let root = git_in(&repo, &["rev-parse", "HEAD"]);
    git_in(&repo, &["checkout", "-q", "-b", "shared"]);
    write_in(&repo, "a/Neighbor.kt", "neighbor\n");
    commit_everything(&repo);
    let start = git_in(&repo, &["rev-parse", "HEAD"]);
    git_in(&repo, &["checkout", "-q", "-b", "lease"]);
    write_in(&repo, "a/Own.kt", "own\n");
    commit_everything(&repo);

    git_in(&repo, &["checkout", "-q", "shared"]);
    git_in(&repo, &["reset", "-q", "--hard", &root]);
    write_in(&repo, "a/Upstream.kt", "upstream\n");
    write_in(&repo, "a/Neighbor.kt", "neighbor\n");
    commit_everything(&repo);
    git_in(&repo, &["checkout", "-q", "lease"]);
    assert_eq!(git_in(&repo, &["merge-base", "HEAD", "shared"]), root);

    let host = OsRuntime::builder(&repo).build();
    let merge_base = host.merge_base("shared").expect("the branch meets HEAD");
    assert_eq!(merge_base, start);
    assert_eq!(host.changed_paths(&merge_base).expect("git lists the paths"), ["a/Own.kt"]);
    assert_eq!(host.merge_base(&root).expect("a commit has no reflog"), root);
}

/// The local changes are the paths that `git add -A` would stage: a changed file, a new file, the files of a new
/// directory, a deleted file, and no ignored file. A nested checkout is left out, both under a tracked directory and
/// under a new directory. The answer is the same in each mode of `status.showUntrackedFiles`. The index of the work
/// tree stays as it was.
#[test]
fn the_local_changes_leave_out_nested_checkouts_and_ignored_files() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let main = dir.path().join("main");
    for (path, text) in [
        (".gitignore", "out/\n"),
        ("src/Changed.kt", "before"),
        ("src/Deleted.kt", "deleted"),
    ] {
        write_in(&main, path, text);
    }
    commit_everything(&main);
    let repo = &add_lease(&main);
    let runtime = OsRuntime::builder(repo).build();
    assert_eq!(
        runtime.changed_paths("HEAD").expect("git reads a clean checkout"),
        Vec::<String>::new()
    );

    for (path, text) in [
        ("src/Changed.kt", "after"),
        ("src/with space.kt", "new"),
        ("out/Built.class", "ignored"),
        ("added/Top.kt", "new"),
        ("added/deep/File.kt", "new"),
        ("glob[1]/File.kt", "new"),
        ("added/out/Built.class", "ignored"),
        ("added/nested/Inner.kt", "nested"),
        ("only-nested/nested/Inner.kt", "nested"),
        ("only-ignored/out/Built.class", "ignored"),
        ("src/nested/Inner.kt", "nested"),
    ] {
        write_in(repo, path, text);
    }
    git_in(&repo.join("src/nested"), &["init", "-q"]);
    git_in(&repo.join("added/nested"), &["init", "-q"]);
    git_in(&repo.join("only-nested/nested"), &["init", "-q"]);
    std::fs::remove_file(repo.join("src/Deleted.kt")).expect("remove");
    let status = git_in(repo, &["status", "--porcelain"]);

    let changed = runtime.changed_paths("HEAD").expect("git reads a changed checkout");
    assert_eq!(
        changed,
        [
            "added/Top.kt",
            "added/deep/File.kt",
            "glob[1]/File.kt",
            "src/Changed.kt",
            "src/Deleted.kt",
            "src/with space.kt",
        ]
    );
    assert_eq!(
        git_in(repo, &["status", "--porcelain"]),
        status,
        "the index of the checkout changed"
    );

    git_in(repo, &["config", "status.showUntrackedFiles", "all"]);
    assert_eq!(
        runtime.changed_paths("HEAD").expect("git reads a changed checkout"),
        changed,
        "the mode `all` gives other paths"
    );
}

/// The pathspecs of the untracked directories go in parts of at most the limit, one separator byte for each name, in
/// their order. A name over the limit is a part of its own.
#[test]
fn the_pathspecs_go_in_parts_of_at_most_the_limit() {
    assert_eq!(pathspec_parts(&[], 8), Vec::<&[&str]>::new());
    let dirs = ["a/", "bb/", "ccc/", "dddddddddd/", "e/"];
    assert_eq!(pathspec_parts(&dirs, 8), [&["a/", "bb/"][..], &["ccc/"], &["dddddddddd/"], &["e/"]]);
    assert_eq!(pathspec_parts(&dirs, 1024), [&dirs[..]]);
}

/// A new directory with a name that is not UTF-8 gives its files: they come from one status in the mode `all`. Only
/// Linux makes such a name, because macOS and Windows refuse it.
#[cfg(target_os = "linux")]
#[test]
fn a_new_directory_with_a_name_that_is_not_utf8_is_in_the_local_changes() {
    use std::ffi::OsStr;
    use std::os::unix::ffi::OsStrExt;

    let Some(dir) = repository_dir() else {
        return;
    };
    let main = dir.path().join("main");
    write_in(&main, "src/Kept.kt", "kept");
    commit_everything(&main);
    let repo = &main;
    let odd = repo.join(OsStr::from_bytes(b"odd-\xff"));
    std::fs::create_dir_all(odd.join("deep")).expect("mkdir");
    std::fs::write(odd.join("deep/File.kt"), "new").expect("write");
    write_in(repo, "added/Top.kt", "new");

    let changed = OsRuntime::builder(repo)
        .build()
        .changed_paths("HEAD")
        .expect("git reads a changed checkout");

    assert_eq!(changed, ["added/Top.kt", "odd-\u{fffd}/deep/File.kt"]);
}

/// The kept evidence of a run: a copy creates its directories, a copy of a read-only bazel output is a file the
/// retention can delete on every platform, and removing a directory that is gone is no error.
#[test]
fn a_kept_copy_is_writable_and_its_run_directory_is_removable() {
    let dir = tempfile::tempdir().expect("a temporary directory");
    let source = dir.path().join("test.log");
    std::fs::write(&source, "the log").expect("the source is written");
    let mut permissions = std::fs::metadata(&source).expect("the source exists").permissions();
    permissions.set_readonly(true);
    std::fs::set_permissions(&source, permissions).expect("the source is read-only");
    let runtime = OsRuntime::builder(dir.path()).build();
    let run = dir.path().join("out/bt-runs/0000000001000");
    let copy = run.join("pkg/target_test/test.log");

    runtime.copy_file(&source, &copy).expect("the copy is made");

    assert_eq!(std::fs::read_to_string(&copy).expect("the copy is readable"), "the log");
    assert!(!std::fs::metadata(&copy).expect("the copy exists").permissions().readonly());
    runtime.remove_dir_all(&run).expect("the run directory is removed");
    assert!(!run.exists());
    runtime.remove_dir_all(&run).expect("a missing directory is no error");
}

/// The accio command line has the shape of the bazel one: the wrapper of the checkout through the shell of the
/// platform, with the separator of the platform, then the project and the format.
#[test]
fn the_accio_command_runs_the_wrapper_of_the_checkout() {
    let text = |command: Vec<OsString>| command.iter().map(|part| part.to_string_lossy().into_owned()).collect::<Vec<_>>();
    assert_eq!(
        text(accio_command(
            Path::new("/repo"),
            Platform::Darwin,
            ACCIO_WRAPPERS[0],
            &["symbol", "FooTest", "--kind", "class"]
        )),
        [
            "/bin/sh",
            "/repo/community/tools/accio.cmd",
            "symbol",
            "FooTest",
            "--kind",
            "class",
            "--project",
            "/repo",
            "--format",
            "json"
        ]
    );
    assert_eq!(
        text(accio_command(
            Path::new(r"C:\repo\"),
            Platform::Windows,
            ACCIO_WRAPPERS[1],
            &["modules"]
        )),
        [
            "cmd.exe",
            "/c",
            r"C:\repo\tools\accio.cmd",
            "modules",
            "--project",
            r"C:\repo\",
            "--format",
            "json"
        ]
    );
}

/// A checkout without the wrapper is refused, and no accio of the PATH stands in for it.
#[test]
fn a_checkout_without_an_accio_wrapper_is_refused() {
    let dir = tempfile::tempdir().expect("a temporary directory");
    let runtime = OsRuntime::resolver(dir.path(), |_| {});
    let refused = runtime.accio(&["symbol", "FooTest"]).expect_err("a refusal");
    assert_eq!(
        (refused.code.as_ref(), refused.exit),
        (crate::accio::ACCIO_FAILED, crate::exit::INFRA)
    );
    assert!(
        refused
            .message
            .ends_with("has no accio wrapper: community/tools/accio.cmd or tools/accio.cmd"),
        "{}",
        refused.message
    );
}

/// The resolver runtime refuses every spawn, and it still runs accio: in the checkout root, with its stdout as the
/// answer. The refusal of a failed call names the tail of its stderr and the tail of its stdout, where accio writes its
/// error, and a call without output says so. Each call may wait [`ACCIO_WAIT_SECS`] for the index.
#[cfg(unix)]
#[test]
fn the_resolver_runtime_runs_the_accio_wrapper_in_the_checkout_root() {
    let dir = tempfile::tempdir().expect("a temporary directory");
    let wrapper = dir.path().join("tools/accio.cmd");
    std::fs::create_dir_all(wrapper.parent().expect("a parent")).expect("the tools directory");
    std::fs::write(
        &wrapper,
        concat!(
            "if [ \"$1\" = fail ]; then echo 'no index' >&2; exit 3; fi\n",
            "if [ \"$1\" = stdout ]; then echo 'Error: --project: No such file'; exit 1; fi\n",
            "if [ \"$1\" = silent ]; then exit 1; fi\n",
            "if [ \"$1\" = wait ]; then echo \"$ACCIO_WAIT\"; exit 0; fi\n",
            "pwd -P\nprintf '%s\\n' \"$@\"\n",
        ),
    )
    .expect("the wrapper");
    let runtime = OsRuntime::resolver(dir.path(), |_| {});
    let answered = runtime.accio(&["symbol", "FooTest"]).expect("an answer");
    #[expect(
        clippy::disallowed_methods,
        reason = "the wrapper prints the real path of its working directory, which is under /private on macOS"
    )]
    let real_root = std::fs::canonicalize(dir.path()).expect("the real path");
    let project = dir.path().to_string_lossy().into_owned();
    assert_eq!(
        answered.lines().collect::<Vec<_>>(),
        [
            &*real_root.to_string_lossy(),
            "symbol",
            "FooTest",
            "--project",
            &project,
            "--format",
            "json"
        ]
    );
    let refused = runtime.accio(&["fail"]).expect_err("a refusal");
    assert!(refused.message.ends_with("exited with 3\nstderr:\nno index"), "{}", refused.message);
    let refused = runtime.accio(&["stdout"]).expect_err("a refusal");
    assert!(
        refused.message.ends_with("exited with 1\nstdout:\nError: --project: No such file"),
        "{}",
        refused.message
    );
    assert_eq!(runtime.accio(&["wait"]).expect("an answer").trim(), ACCIO_WAIT_SECS.to_string());
    let refused = runtime.accio(&["silent"]).expect_err("a refusal");
    assert!(
        refused.message.ends_with("exited with 1, and printed nothing on stdout or stderr"),
        "{}",
        refused.message
    );
}

/// A parent git, such as `git rebase --exec`, exports the variables that name its repository. A test that runs git
/// under them, and the runtime itself, still write only their own repository, so the repository of the parent keeps
/// its config, its refs and its index.
#[test]
fn an_inherited_git_dir_reaches_no_git_of_the_runtime_or_its_tests() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let decoy = dir.path().join("decoy");
    let own = dir.path().join("own");
    std::fs::create_dir_all(&decoy).expect("mkdir");
    git_in(&decoy, &["init", "-q", "-b", "main"]);
    let config = || std::fs::read_to_string(decoy.join(".git/config")).expect("the config of the decoy");
    let before = config();

    let mut command = child(None, &format!("git-isolation:{}", own.display()));
    command
        .env("GIT_DIR", decoy.join(".git"))
        .env("GIT_WORK_TREE", &decoy)
        .env("GIT_INDEX_FILE", decoy.join(".git/index"))
        .env("GIT_COMMON_DIR", decoy.join(".git"));
    let ran = command.output().expect("the child runs");
    assert!(ran.status.success(), "{ran:?}");

    assert_eq!(config(), before, "the child changed the config of the decoy");
    assert_eq!(git_in(&decoy, &["for-each-ref"]), "", "the child wrote a ref of the decoy");
    assert!(!decoy.join(".git/index").exists(), "the child wrote the index of the decoy");
    assert_eq!(git_in(&own, &["log", "--format=%s"]), "first");
    assert_eq!(
        git_in(&own, &["branch", "--list", "published", "--format=%(refname)"]),
        "refs/heads/published"
    );
}

/// bt runs under a parent git too, such as a `git rebase --exec` step. A child of the spawn, such as bazel, a test JVM
/// or a `cargo test`, gets none of the variables of that git, so its own git calls stay in their own repository.
#[test]
fn a_spawned_child_inherits_no_git_dir_of_the_parent() {
    let dir = tempfile::tempdir().expect("a temporary directory");
    let mut command = child(None, &format!("spawn-probe:{}", dir.path().join("marker").display()));
    command.env("GIT_DIR", dir.path().join("decoy.git"));
    let ran = command.output().expect("the child runs");
    assert!(ran.status.success(), "{ran:?}");
    // The harness of each test binary prints its own header first, so only the end is the answer of the probe.
    let stdout = String::from_utf8_lossy(&ran.stdout);
    assert!(stdout.ends_with("GIT_DIR removed"), "{stdout}");
}
