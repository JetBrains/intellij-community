//! The git repositories that the tests make: the tests of this crate, and the tests of a crate that reads a checkout
//! through this one. Nothing can stand in for git, so a case is skipped where no git is installed.

use std::path::Path;

use crate::os_runtime::git_command;

/// The directory of a test repository, or `None` where no git is installed.
pub fn repository_dir() -> Option<tempfile::TempDir> {
    if !git_command().arg("--version").output().is_ok_and(|output| output.status.success()) {
        eprintln!("skipped: no git on this host");
        return None;
    }
    Some(tempfile::tempdir().expect("a temporary directory"))
}

/// Writes a file of the repository, with its directories.
pub fn write_in(repo: &Path, path: &str, text: &str) {
    let full = repo.join(path);
    std::fs::create_dir_all(full.parent().expect("a nested path")).expect("mkdir");
    std::fs::write(full, text).expect("write");
}

/// Runs git in `repo`, and answers its stdout without the line end. It is isolated from the configuration of the
/// host, which may sign, hook or template a repository.
pub fn git_in(repo: &Path, args: &[&str]) -> String {
    let output = git_command()
        .arg("-C")
        .arg(repo)
        .args([
            "-c",
            "user.name=test",
            "-c",
            "user.email=test@example.com",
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
