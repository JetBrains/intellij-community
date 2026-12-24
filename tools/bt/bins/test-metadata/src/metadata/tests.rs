use clap::Parser as _;
use pretty_assertions::assert_eq;
use tempfile::TempDir;

use super::*;

const OUTPUT_BASE: &str = "2bd3cb95011b89f245615c4315705f58";
const CONFIGURATION: &str = "execroot/_main/bazel-out/local_linux-fastbuild";
/// Where the archive of the Bazel logs holds the testlogs of [Build].
const ARCHIVED_TESTLOGS: &str = "logs.zip!/2bd3cb95011b89f245615c4315705f58/execroot/_main/bazel-out/local_linux-fastbuild/testlogs";

/// The output of one Bazel build with the reports of its tests.
struct Build {
    root: TempDir,
}

impl Build {
    fn new(reports: &[(&str, &str)]) -> Self {
        let build = Self {
            root: tempfile::Builder::new().prefix("test-metadata").tempdir().unwrap(),
        };
        fs::create_dir_all(build.configuration().join("testlogs")).unwrap();
        fs::create_dir_all(build.runfiles()).unwrap();
        for (target, xml) in reports {
            let directory = build.configuration().join("testlogs").join(target);
            fs::create_dir_all(&directory).unwrap();
            fs::write(directory.join("test.xml"), xml).unwrap();
        }
        build
    }

    fn with_owners(self, rows: &str) -> Self {
        fs::write(self.root.path().join("owners.ndjson"), rows).unwrap();
        self
    }

    fn configuration(&self) -> PathBuf {
        self.root.path().join(OUTPUT_BASE).join(CONFIGURATION)
    }

    /// The working directory of a program that `bazel run` starts.
    fn runfiles(&self) -> PathBuf {
        self.configuration().join("bin/tools/bt/test-metadata.runfiles/_main")
    }

    /// The messages of the step, with `extra` arguments.
    fn messages(&self, extra: &[&str]) -> Vec<String> {
        let arguments = ["test-metadata", "--logs-base", "logs.zip!", "--test-class-owners", "owners.ndjson"];
        let args = Args::try_parse_from(arguments.iter().chain(extra)).unwrap();
        let mut out = Vec::new();
        run(&args, &self.runfiles(), Some(self.root.path()), &mut out).unwrap();
        String::from_utf8(out).unwrap().lines().map(str::to_owned).collect()
    }
}

fn suites(suites: &[(&str, &str)]) -> String {
    let suites: Vec<String> = suites
        .iter()
        .map(|(name, cases)| format!("<testsuite name=\"{name}\">{cases}</testsuite>"))
        .collect();
    format!("<testsuites>{}</testsuites>", suites.join("\n"))
}

fn log_message(test: &str, target: &str) -> String {
    format!("##teamcity[testMetadata testName='{test}' type='artifact' name='Logs' value='{ARCHIVED_TESTLOGS}/{target}/test.log']")
}

fn owner_message(test: &str) -> String {
    format!("##teamcity[testMetadata testName='{test}' type='text' name='Code Owner' value='First Team']")
}

const FIRST_TEAM: &str = r#"{"fqn":"com.example.FirstTest","owner":"First Team"}"#;

#[test]
fn only_a_failed_test_links_to_the_log_beside_its_report() {
    let build = Build::new(&[
        (
            "alpha/test",
            &suites(&[(
                "",
                r#"<testcase classname="com.example.FirstTest" name="passed"/>
                   <testcase classname="com.example.FirstTest" name="simple"><failure/></testcase>
                   <testcase classname="com.example.SecondTest" name="parameterized[1]"><error/></testcase>
                   <testcase classname="com.example.SecondTest" name="skipped"><skipped/></testcase>"#,
            )]),
        ),
        (
            "beta/test/shard_1_of_2",
            &suites(&[(
                "",
                r#"<testcase classname="com.example.ThirdTest" name="third"><failure/></testcase>"#,
            )]),
        ),
        (
            "gamma/test",
            &suites(&[("", r#"<testcase classname="com.example.FourthTest" name="passed"/>"#)]),
        ),
    ])
    .with_owners("");

    assert_eq!(
        build.messages(&[]),
        [
            log_message("com.example.FirstTest.simple", "alpha/test"),
            log_message("com.example.SecondTest.parameterized|[1|]", "alpha/test"),
            log_message("com.example.ThirdTest.third", "beta/test/shard_1_of_2"),
        ]
    );
}

#[test]
fn a_report_that_is_cut_off_is_a_warning_and_does_not_drop_the_other_reports() {
    let build = Build::new(&[
        ("alpha/test", "<testsuites><testsuite><testcase"),
        ("beta/test", ""),
        (
            "gamma/test",
            &suites(&[(
                "",
                r#"<testcase classname="com.example.ThirdTest" name="third"><failure/></testcase>"#,
            )]),
        ),
    ])
    .with_owners("");

    let messages = build.messages(&[]);

    assert_eq!(messages.len(), 3, "{messages:#?}");
    for (message, target) in messages.iter().zip(["alpha", "beta"]) {
        assert!(message.starts_with("##teamcity[message text='No test metadata from "), "{message}");
        assert!(message.contains(target) && message.ends_with("status='WARNING']"), "{message}");
    }
    assert_eq!(messages[2], log_message("com.example.ThirdTest.third", "gamma/test"));
}

/// The names that TeamCity stored for the tests of a Bazel `test.xml`.
#[test]
fn a_test_has_the_name_that_teamcity_gives_it() {
    let rows = [
        // the suite, the class, the name of the case, and the name on TeamCity
        ("a.SvgTest", "a.SvgTest", "simple()", "a.SvgTest.simple()"),
        (
            "a.ModelsTest",
            "a.ModelsTest",
            "a request waits[[1] V1]",
            "a.ModelsTest.a request waits[[1] V1]",
        ),
        // `: ` in the parameters
        (
            "a.VersionTest",
            "a.VersionTest",
            "v[v-prefix: x=\"1.0\"]",
            "a.VersionTest.v[v-prefix: x=\"1.0\"]",
        ),
        // a name that starts with the class name has no second class name
        ("a.ThirdTest", "a.ThirdTest", "a.ThirdTest.dynamic", "a.ThirdTest.dynamic"),
        // a test of a class of another suite, such as a JUnit 4 `Suite`
        ("a.AllTests", "a.SecondTest", "test", "a.AllTests: a.SecondTest.test"),
        ("a.FirstTest", "", "Class Configuration", "a.FirstTest: Class Configuration"),
        // a Rust test: the suite is the Bazel label, the class name is the module path
        (
            "//host/air-acp:test",
            "channel::tests",
            "keeps_them",
            "//host/air-acp:test: channel::tests.keeps_them",
        ),
        // a test without a class name, such as clippy, has the name of its suite
        ("native/clippy-linux", "", "native/clippy-linux", "native/clippy-linux"),
        ("", "a.FourthTest", "test", "a.FourthTest.test"),
    ];
    for (suite_name, class_name, name, expected) in rows {
        let case = TestCase {
            class_name: class_name.to_owned(),
            name: name.to_owned(),
            suite_name: suite_name.to_owned(),
            outcome: bt_junit::Outcome::Passed,
            failure: None,
            time_seconds: 0.0,
        };
        assert_eq!(team_city_name(&case), expected);
    }
}

#[test]
fn every_test_gets_the_owner_of_its_class_by_default() {
    let build = Build::new(&[("alpha/test", &owned_report())]).with_owners(FIRST_TEAM);

    assert_eq!(
        build.messages(&[]),
        [
            log_message("com.example.FirstTest.simple", "alpha/test"),
            log_message("com.example.FirstTest$Nested.nested", "alpha/test"),
            log_message("com.example.UnownedTest.unowned", "alpha/test"),
            owner_message("com.example.FirstTest.simple"),
            owner_message("com.example.FirstTest.passed"),
            owner_message("com.example.FirstTest.skipped"),
            owner_message("com.example.FirstTest$Nested.nested"),
            owner_message("com.example.FirstTest$Nested|[MONOLITH|].SPLIT: Class Configuration"),
        ]
    );
}

#[test]
fn only_a_failed_test_gets_its_owner_on_request() {
    let build = Build::new(&[("alpha/test", &owned_report())]).with_owners(FIRST_TEAM);

    assert_eq!(
        build.messages(&["--owners-of", "failed"]),
        [
            log_message("com.example.FirstTest.simple", "alpha/test"),
            log_message("com.example.FirstTest$Nested.nested", "alpha/test"),
            log_message("com.example.UnownedTest.unowned", "alpha/test"),
            owner_message("com.example.FirstTest.simple"),
            owner_message("com.example.FirstTest$Nested.nested"),
        ]
    );
}

fn owned_report() -> String {
    suites(&[
        (
            "com.example.FirstTest",
            r#"<testcase classname="com.example.FirstTest" name="simple"><failure/></testcase>
               <testcase classname="com.example.FirstTest" name="passed"/>
               <testcase classname="com.example.FirstTest" name="skipped"><skipped/></testcase>"#,
        ),
        (
            "com.example.FirstTest$Nested",
            r#"<testcase classname="com.example.FirstTest$Nested" name="nested"><error/></testcase>"#,
        ),
        (
            "com.example.UnownedTest",
            r#"<testcase classname="com.example.UnownedTest" name="unowned"><failure/></testcase>"#,
        ),
        (
            "com.example.FirstTest$Nested[MONOLITH].SPLIT",
            r#"<testcase classname="" name="Class Configuration"/>"#,
        ),
    ])
}

#[test]
fn a_build_without_the_owners_file_keeps_the_log_links() {
    let build = Build::new(&[("alpha/test", &owned_report())]);

    let messages = build.messages(&[]);

    assert_eq!(messages.len(), 4, "{messages:#?}");
    assert!(
        messages[3].starts_with("##teamcity[message text='No code owners of the tests: cannot read "),
        "{}",
        messages[3]
    );
}

#[test]
fn a_build_without_testlogs_is_a_warning() {
    let build = Build::new(&[]);
    fs::remove_dir(build.configuration().join("testlogs")).unwrap();

    let messages = build.messages(&[]);

    assert_eq!(messages.len(), 1, "{messages:#?}");
    assert!(
        messages[0].starts_with("##teamcity[message text='No test metadata: cannot list "),
        "{}",
        messages[0]
    );
}

#[test]
fn a_directory_outside_bazel_out_names_no_testlogs() {
    assert_eq!(testlogs_of(Path::new("/work/repo")), None);
    assert_eq!(testlogs_of(Path::new("/work/bazel-out")), None);
    assert_eq!(
        testlogs_of(Path::new("/b/execroot/_main/bazel-out/k8-fastbuild/bin/x.runfiles/_main")),
        Some(PathBuf::from("/b/execroot/_main/bazel-out/k8-fastbuild/testlogs"))
    );
}
