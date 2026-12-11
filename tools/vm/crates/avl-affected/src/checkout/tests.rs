//! The disk checkout reads a real repository, so each case makes one with git. A case is skipped where no git is
//! installed: nothing here can stand in for git.

use std::path::Path;

use pretty_assertions::assert_eq;

use super::*;

fn git_available() -> bool {
    git_command().arg("--version").output().is_ok_and(|output| output.status.success())
}

/// The directory of a test repository, or `None` where no git is installed.
fn repository_dir() -> Option<tempfile::TempDir> {
    if !git_available() {
        eprintln!("skipped: no git on this host");
        return None;
    }
    Some(tempfile::tempdir().expect("a temporary directory"))
}

/// Writes a file of the repository, with its directories.
fn write_in(repo: &Path, path: &str, text: &str) {
    let full = repo.join(path);
    std::fs::create_dir_all(full.parent().expect("a nested path")).expect("mkdir");
    std::fs::write(full, text).expect("write");
}

/// Runs git in `repo`, and answers its stdout without the line end. It is isolated from the configuration of the
/// host, which may sign, hook or template a repository.
fn git_in(repo: &Path, args: &[&str]) -> String {
    let output = git_command()
        .arg("-C")
        .arg(repo)
        .args([
            "-c",
            "user.name=avl",
            "-c",
            "user.email=avl@example.com",
            "-c",
            "commit.gpgsign=false",
        ])
        .args(args)
        .env("GIT_CONFIG_GLOBAL", if cfg!(windows) { "NUL" } else { "/dev/null" })
        .env("GIT_CONFIG_NOSYSTEM", "1")
        .output()
        .expect("git runs");
    assert!(output.status.success(), "git {args:?}: {output:?}");
    String::from_utf8(output.stdout).expect("UTF-8").trim_end().to_owned()
}

/// The listing is that of `git ls-files`, so the case needs a repository that git makes: a tracked file, an untracked
/// one, an ignored one, and a tracked file that is gone from the disk.
#[test]
fn the_listing_holds_tracked_and_untracked_files_and_nothing_ignored() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path();
    let write = |path: &str, text: &str| write_in(repo, path, text);
    write(".gitignore", "out/\n");
    write("module/src/Tracked.kt", "tracked");
    write("module/src/Gone.kt", "gone");
    write("module/src/with space.kt", "untracked");
    write("module/out/Built.class", "ignored");
    write("other/Outside.kt", "outside the directory");
    git_in(repo, &["init", "-q"]);
    git_in(
        repo,
        &[
            "add",
            ".gitignore",
            "module/src/Tracked.kt",
            "module/src/Gone.kt",
            "other/Outside.kt",
        ],
    );
    std::fs::remove_file(repo.join("module/src/Gone.kt")).expect("remove");

    let module = repo.join("module");
    let files = DiskCheckout::new(repo).list_files(&module).expect("git lists the module");

    assert_eq!(
        files,
        [module.join("src").join("Tracked.kt"), module.join("src").join("with space.kt")]
    );
}

/// A link to the directory and a `..` in it give the files of its real path, with the paths spelled as the caller spelled
/// the directory. A link from outside the checkout reads the checkout too.
#[cfg(unix)]
#[test]
fn the_listing_follows_the_real_path_of_the_directory() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path().join("repo");
    write_in(&repo, "module/src/Tracked.kt", "tracked");
    write_in(&repo, "module/src/Untracked.kt", "untracked");
    git_in(&repo, &["init", "-q"]);
    git_in(&repo, &["add", "module/src/Tracked.kt"]);
    std::os::unix::fs::symlink("module", repo.join("link")).expect("a link");
    let outside = dir.path().join("outside");
    std::os::unix::fs::symlink(repo.join("module"), &outside).expect("a link");

    let checkout = DiskCheckout::new(&repo);
    for listed in [repo.join("link/src"), repo.join("module/src/../src"), outside.join("src")] {
        assert_eq!(
            checkout.list_files(&listed).expect("the directory is listed"),
            [listed.join("Tracked.kt"), listed.join("Untracked.kt")],
            "{}",
            listed.display()
        );
    }
}

/// A directory that cannot be listed is an error that names it, never an empty listing: an empty one reads as "this
/// directory holds no file", which is a different answer. The listing needs no git.
#[test]
fn a_directory_that_cannot_be_listed_is_an_error() {
    let dir = tempfile::tempdir().expect("a temporary directory");
    let absent = dir.path().join("gone");
    let error = DiskCheckout::new(&absent)
        .list_files(&absent)
        .expect_err("an absent directory is not listable");
    assert!(error.to_string().contains(&absent.display().to_string()), "{error}");
}

/// The upstream base is where `HEAD` meets the upstream of its branch, and a detached `HEAD` without `origin` has none.
#[test]
fn the_upstream_base_is_the_merge_base_with_the_upstream() {
    let Some(dir) = repository_dir() else {
        return;
    };
    let repo = dir.path();
    write_in(repo, "module/Driver.kt", "first\n");
    git_in(repo, &["init", "-q", "-b", "main"]);
    git_in(repo, &["add", "module/Driver.kt"]);
    git_in(repo, &["commit", "-q", "-m", "first"]);
    let base = git_in(repo, &["rev-parse", "HEAD"]);
    git_in(repo, &["branch", "published"]);
    git_in(repo, &["branch", "-q", "--set-upstream-to=published"]);
    write_in(repo, "module/Driver.kt", "second\n");
    git_in(repo, &["commit", "-q", "-am", "second"]);

    let checkout = DiskCheckout::new(repo);
    assert_eq!(checkout.upstream_base().expect("the branch has an upstream"), base);
    git_in(repo, &["checkout", "-q", "--detach"]);
    checkout
        .upstream_base()
        .expect_err("a detached HEAD without origin has no upstream");
}
