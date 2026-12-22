// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

#[cfg(test)]
mod tests {
    use std::env;
    use std::path::PathBuf;

    fn restarter_path() -> PathBuf {
        let test_file = env::current_exe().unwrap();
        let bin_dir = test_file.parent().unwrap().parent().unwrap();
        let restarter_file = bin_dir.join(if cfg!(target_os = "windows") { "restarter.exe" } else { "restarter" });
        if !restarter_file.exists() {
            panic!("Does not exist: {restarter_file:?}");
        }
        restarter_file
    }

    #[test]
    fn smoke_test() {
        let restarter_file = restarter_path();
        let bin_dir = restarter_file.parent().unwrap();

        let file_path = restarter_file.to_str().unwrap();
        let output = std::process::Command::new(&restarter_file)
            .args(if cfg!(target_os = "windows") {
                vec!["777777777", "4", "cmd", "/c", "dir", file_path]
            } else {
                vec!["777777777", "2", "ls", file_path]
            })
            .output().unwrap();

        let stdout = String::from_utf8_lossy(&output.stdout);
        let stderr = String::from_utf8_lossy(&output.stderr);
        let marker = if cfg!(target_os = "windows") { bin_dir.to_str().unwrap() } else { file_path };
        assert!(output.status.success(), "Failed: {}\n== stdout:\n{}\n== stderr:\n{}", output.status, stdout, stderr);
        assert!(stdout.contains(marker), "Line '{}' not found in the output:\n{}", marker, stdout);
    }

    #[cfg(target_os = "macos")]
    #[test]
    fn disclaims_responsibility() {
        use std::io::{BufRead, BufReader};
        use std::process::{Command, Stdio};

        extern "C" {
            fn responsibility_get_pid_responsible_for_pid(pid: libc::pid_t) -> libc::pid_t;
        }

        let restarter_file = restarter_path();
        let script = "/bin/sleep 30 </dev/null >/dev/null 2>&1 & \
                      sleep_pid=$!; \
                      trap 'kill \"$sleep_pid\" 2>/dev/null || true; wait \"$sleep_pid\" 2>/dev/null || true' EXIT; \
                      printf 'PIDS %s %s\\n' \"$$\" \"$sleep_pid\"; \
                      read _unused || true";

        let mut child = Command::new(&restarter_file)
            .args(["777777777", "3", "/bin/sh", "-c", script])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();

        let restarter_pid = child.id() as libc::pid_t;
        let stdin = child.stdin.take().unwrap();
        let stdout = child.stdout.take().unwrap();

        let mut captured_stdout = String::new();
        let mut pids = None;
        for line in BufReader::new(stdout).lines() {
            let line = line.unwrap();
            if let Some(rest) = line.strip_prefix("PIDS ") {
                let mut parts = rest.split_whitespace();
                let shell_pid: libc::pid_t = parts.next().unwrap().parse().unwrap();
                let grandchild_pid: libc::pid_t = parts.next().unwrap().parse().unwrap();
                pids = Some((shell_pid, grandchild_pid));
                break;
            }
            captured_stdout.push_str(&line);
            captured_stdout.push('\n');
        }

        let (shell_pid, grandchild_pid) = match pids {
            Some(pair) => pair,
            None => {
                drop(stdin);
                let output = child.wait_with_output().unwrap();
                let stderr = String::from_utf8_lossy(&output.stderr);
                panic!(
                    "Did not receive PIDs from the launched shell (status: {})\n== stdout:\n{}\n== stderr:\n{}",
                    output.status, captured_stdout, stderr
                );
            }
        };

        let shell_responsible = unsafe { responsibility_get_pid_responsible_for_pid(shell_pid) };
        let grandchild_responsible = unsafe { responsibility_get_pid_responsible_for_pid(grandchild_pid) };

        // Close stdin so the shell exits and terminates the sleep grandchild.
        drop(stdin);
        let status = child.wait().unwrap();

        assert!(status.success(), "Shell exited with failure: {}", status);
        assert_eq!(
            shell_pid, restarter_pid,
            "Expected restarter to replace itself in-place via POSIX_SPAWN_SETEXEC"
        );
        assert_ne!(grandchild_pid, shell_pid);
        assert_eq!(
            shell_responsible, shell_pid,
            "Expected the launched process to be its own responsible process"
        );
        assert_eq!(
            grandchild_responsible, shell_pid,
            "Expected a child of the launched process to inherit the launched process as responsible"
        );
    }
}
