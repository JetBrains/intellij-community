//! The tests that run the binary as a process on jars that they write. The path of the binary comes from
//! `CARGO_BIN_EXE_test-plan` at run time. Where the variable is absent, each test skips with a message.

#![expect(clippy::tests_outside_test_module, reason = "a Cargo integration test has no #[cfg(test)] module")]

use std::fs::{self, File};
use std::io::Write as _;
use std::path::{Path, PathBuf};
use std::process::{Command, Output};

fn binary() -> Option<PathBuf> {
    if let Some(path) = std::env::var_os("CARGO_BIN_EXE_test-plan") {
        // Bazel names the binary relative to the start directory.
        Some(std::path::absolute(path).unwrap())
    } else {
        eprintln!("CARGO_BIN_EXE_test-plan is not set; run `cargo test` to include the binary");
        None
    }
}

fn run(binary: &Path, arguments: &[String]) -> Output {
    Command::new(binary).args(arguments).output().unwrap()
}

/// A public class with the superclass `java.lang.Object` and one method `testIt`, in binary names with `/`.
fn class_file(name: &str) -> Vec<u8> {
    let mut bytes = vec![0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, 65, 0, 7];
    for text in [name, "java/lang/Object", "testIt", "()V"] {
        bytes.push(1);
        bytes.extend(u16::try_from(text.len()).unwrap().to_be_bytes());
        bytes.extend(text.as_bytes());
        if text == name || text == "java/lang/Object" {
            // the entry before this one is the name of the class
            let name_index = if text == name { 1_u16 } else { 3 };
            bytes.push(7);
            bytes.extend(name_index.to_be_bytes());
        }
    }
    // public, this class 2, super class 4, no interface, no field, one method 5 ()V, no attribute
    bytes.extend([0, 1, 0, 2, 0, 4, 0, 0, 0, 0, 0, 1, 0, 1, 0, 5, 0, 6, 0, 0, 0, 0]);
    bytes
}

fn write_jar(path: &Path, entries: &[(&str, &[u8])]) {
    let mut jar = zip::ZipWriter::new(File::create(path).unwrap());
    for (name, bytes) in entries {
        jar.start_file(
            *name,
            zip::write::SimpleFileOptions::default().compression_method(zip::CompressionMethod::Deflated),
        )
        .unwrap();
        jar.write_all(bytes).unwrap();
    }
    jar.finish().unwrap();
}

#[test]
fn the_plan_reads_the_classes_of_each_jar() {
    let Some(binary) = binary() else { return };
    let directory = tempfile::tempdir().unwrap();
    let root = directory.path();
    let first = root.join("first-tests.jar");
    let second = root.join("second-tests.jar");
    write_jar(
        &first,
        &[
            ("module-info.class", b"not a class file"),
            ("META-INF/versions/21/pkg/A.class", b"not a class file"),
            ("pkg/A.class", &class_file("pkg/A")),
            ("pkg/Dup.class", &class_file("pkg/Dup")),
        ],
    );
    write_jar(&second, &[("pkg/B.class", &class_file("pkg/B")), ("pkg/b.txt", b"text")]);
    let plan = root.join("out.testplan");
    let weights = root.join("out.weights");

    let output = run(
        &binary,
        &[
            format!("--output={}", plan.display()),
            "--shards=2".to_owned(),
            format!("--jar=_main/pkg/second-tests.jar={}", second.display()),
            format!("--jar=_main/pkg/first-tests.jar={}", first.display()),
            "--empty-jar=_main/pkg/sample_test.jar".to_owned(),
            format!("--weights={}", weights.display()),
        ],
    );
    assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
    assert_eq!(String::from_utf8_lossy(&output.stderr), "");
    assert_eq!(
        fs::read_to_string(&plan).unwrap(),
        "version\t1\nshards\t2\njar\t_main/pkg/first-tests.jar\njar\t_main/pkg/sample_test.jar\njar\t_main/pkg/second-tests.jar\n0\tpkg.A\n1\tpkg.B\n0\tpkg.Dup\n"
    );
    // the three units with a test method share 100 %
    assert_eq!(
        fs::read_to_string(&weights).unwrap(),
        "0\t3333333\tpkg.A\n1\t3333333\tpkg.B\n0\t3333333\tpkg.Dup\n"
    );

    let class_weights = root.join("tests.class-weights.tsv");
    fs::write(&class_weights, "# shares\n80.00\tpkg.Dup\n").unwrap();
    let output = run(
        &binary,
        &[
            format!("--output={}", plan.display()),
            "--shards=2".to_owned(),
            format!("--jar=_main/pkg/first-tests.jar={}", first.display()),
            format!("--class-weights={}", class_weights.display()),
            format!("--weights={}", weights.display()),
        ],
    );
    assert!(output.status.success(), "{}", String::from_utf8_lossy(&output.stderr));
    assert_eq!(fs::read_to_string(&weights).unwrap(), "1\t2000000\tpkg.A\n0\t8000000\tpkg.Dup\n");

    // the copy that runs depends on the order of the classpath, so a class in two jars fails the plan
    write_jar(&second, &[("pkg/Dup.class", &class_file("pkg/Dup"))]);
    let output = run(
        &binary,
        &[
            format!("--output={}", plan.display()),
            "--shards=1".to_owned(),
            format!("--jar=_main/pkg/first-tests.jar={}", first.display()),
            format!("--jar=_main/pkg/second-tests.jar={}", second.display()),
        ],
    );
    assert_eq!(output.status.code(), Some(1));
    assert_eq!(
        String::from_utf8_lossy(&output.stderr),
        "ERROR: the jars _main/pkg/first-tests.jar and _main/pkg/second-tests.jar both hold the class pkg.Dup, so the plan cannot tell which copy runs\n"
    );
}

#[test]
fn a_refused_input_fails_with_one_line_and_writes_no_plan() {
    let Some(binary) = binary() else { return };
    let directory = tempfile::tempdir().unwrap();
    let jar = directory.path().join("tests.jar");
    let plan = directory.path().join("out.testplan");
    let cases: [(&[u8], &[&str], String); 3] = [
        (
            &class_file("pkg/A"),
            &["--shards=2"],
            "the shard count 2 is greater than the 1 test units of the jars _main/pkg/tests.jar: lower `shard_count` of the target"
                .to_owned(),
        ),
        (
            b"PK",
            &["--shards=1"],
            format!(
                "cannot read the jar {}: cannot read the class file pkg/A.class: the class file ends at byte 2, but 4 more bytes are expected",
                jar.display()
            ),
        ),
        (
            &class_file("pkg/A"),
            &["--shards=1", "--class-weights=missing.tsv"],
            "cannot read missing.tsv: No such file or directory (os error 2)".to_owned(),
        ),
    ];
    for (bytes, options, message) in cases {
        write_jar(&jar, &[("pkg/A.class", bytes)]);
        let mut arguments = vec![
            format!("--output={}", plan.display()),
            format!("--jar=_main/pkg/tests.jar={}", jar.display()),
        ];
        arguments.extend(options.iter().map(|option| (*option).to_owned()));
        let output = run(&binary, &arguments);
        assert_eq!(output.status.code(), Some(1));
        assert_eq!(String::from_utf8_lossy(&output.stderr), format!("ERROR: {message}\n"));
        assert!(!plan.exists());
    }
}
