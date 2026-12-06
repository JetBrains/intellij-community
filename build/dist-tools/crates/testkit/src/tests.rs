use std::path::Path;

use super::*;

#[test]
fn a_joined_path_has_native_separators() {
    let directory = TempDir::new();
    let joined = directory.join("a/b.txt");
    assert_eq!(Path::new(&joined), directory.path().join("a").join("b.txt"));
    assert_eq!(directory.root(), directory.path().to_str().unwrap());
}

#[test]
fn the_working_directory_comes_back_after_the_drop() {
    let before = std::env::current_dir().unwrap();
    let entered = {
        let directory = WorkingDirectory::enter();
        let current = std::env::current_dir().unwrap();
        assert_eq!(fscopy::resolve_links(&current).unwrap(), directory.path());
        assert_eq!(directory.testdata("a.txt"), before.join(testdata("a.txt")));
        directory.path().to_path_buf()
    };
    assert_eq!(std::env::current_dir().unwrap(), before);
    require_absent(entered);
}

#[test]
fn a_written_file_gets_its_parent_directories() {
    let directory = TempDir::new();
    let file = directory.path().join("a/b/c.txt");
    write_file(&file, "text");
    assert_eq!(read_text(&file), "text");
    assert_eq!(read_bytes(&file), b"text");
}

#[test]
fn a_matching_error_passes() {
    require_error::<(), _>(Err("cannot read a.txt"), "read a.txt");
}

#[test]
#[should_panic(expected = "expected a message with")]
fn an_error_with_another_text_fails() {
    require_error::<(), _>(Err("cannot read a.txt"), "write");
}

#[test]
#[should_panic(expected = "expected an error")]
fn a_success_fails() {
    require_error::<_, String>(Ok(1), "anything");
}

#[test]
fn the_reference_bytes_keep_the_low_byte() {
    assert_eq!(reference_bytes(10), [7, 38, 69, 100, 131, 162, 193, 224, 255, 30]);
}

#[cfg(unix)]
#[test]
fn a_mode_and_a_link_are_set() {
    use std::os::unix::fs::PermissionsExt;

    let directory = TempDir::new();
    let file = directory.path().join("file");
    write_file(&file, "");
    set_mode(&file, 0o751);
    assert_eq!(fs::metadata(&file).unwrap().permissions().mode() & 0o7777, 0o751);
    file_symlink("file", directory.path().join("link"));
    assert_eq!(fs::read_link(directory.path().join("link")).unwrap(), Path::new("file"));
}

#[test]
fn a_tool_run_keeps_the_code_and_the_errors() {
    let run = run_tool(
        |args, errors| {
            write!(errors, "ERROR: {args:?}").unwrap();
            2
        },
        &["--a=1", "b"],
    );
    assert_eq!((run.code, run.errors.as_str()), (2, "ERROR: [\"--a=1\", \"b\"]"));
    run.assert_error("--a=1");
}

/// The child run sees the variable that the setup command exports, and the parent sees none.
#[cfg(unix)]
#[test]
fn a_rerun_passes_the_setup_to_the_child() {
    let Some(setup) = rerun_under_shell("tests::a_rerun_passes_the_setup_to_the_child", &["export TESTKIT_PROBE=1"]) else {
        assert!(std::env::var_os("TESTKIT_PROBE").is_none(), "the parent ran under the setup");
        return;
    };
    assert_eq!(setup, "export TESTKIT_PROBE=1");
    assert_eq!(std::env::var("TESTKIT_PROBE").as_deref(), Ok("1"));
}

#[cfg(unix)]
#[test]
fn a_rerun_with_equal_output_compares_the_reports_of_the_children() {
    let Some(setup) = rerun_under_shell_with_equal_output(
        "tests::a_rerun_with_equal_output_compares_the_reports_of_the_children",
        &["umask 022", "umask 077"],
    ) else {
        return;
    };
    assert!(setup.starts_with("umask "), "{setup}");
    // The bytes do not depend on the setup, so both children report the same text.
    report_child_output(b"equal bytes");
}

/// Only a name that a shell drops becomes an argument of `env`.
#[test]
fn only_a_variable_whose_name_is_no_shell_name_is_restored() {
    let variables = [("PATH", "/bin"), ("_X1", "a"), ("CARGO_BIN_EXE_a-b", "bin/a b"), ("1X", "c")];
    let restored = variables_that_a_shell_drops(variables.map(|(name, value)| (name.into(), value.into())));
    assert_eq!(restored, [OsString::from("CARGO_BIN_EXE_a-b=bin/a b"), OsString::from("1X=c")]);
}

/// A report counts also after the text that libtest writes before a test on the same line, as it does with one thread.
#[test]
fn a_report_after_the_test_name_on_its_line_counts() {
    let stdout = format!("running 1 test\ntest tests::a ... {CHILD_OUTPUT}first\nok\n{CHILD_OUTPUT}second\n\ntest result: ok. 1 passed;");
    assert_eq!(reported_output(&stdout), "first\nsecond");
}
