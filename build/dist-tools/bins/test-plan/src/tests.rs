use std::fs;

use test_plan::{ClassWeights, units};

use super::read_jar;

#[test]
fn the_units_of_real_compiler_output() {
    // `testdata/fixtures.jar` is javac and kotlinc output of `fixtures/src`; `fixtures/BUILD.bazel` states how to rebuild it
    let mut classes = Vec::new();
    read_jar(&testkit::testdata("fixtures.jar"), &mut classes).unwrap();
    let names: Vec<String> = units(classes, &ClassWeights::default())
        .into_iter()
        .map(|unit| unit.name + "\n")
        .collect();
    let expected = fs::read_to_string(testkit::testdata("fixtures.units.txt")).unwrap();
    let expected: String = expected
        .lines()
        .filter(|line| !line.starts_with('#'))
        .map(|line| format!("{line}\n"))
        .collect();
    assert_eq!(names.concat(), expected);
}
