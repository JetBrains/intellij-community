// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

use super::Classes;
use crate::tests::{names, os_args};

fn mapping(module: &str, class: &str) -> (String, String) {
    (module.to_owned(), class.to_owned())
}

/// The options of the classes never reach libtest, and the other arguments keep their order.
#[test]
fn takes_the_class_of_each_module_from_the_arguments() {
    let args = os_args(&[
        "--nocapture",
        "--wrapper-class-for-module=hop=com.example.HopTest",
        "--wrapper-include-module=hop",
        "--wrapper-class-for-module=bundle=com.example.BundleTest",
    ]);

    let (classes, rest) = Classes::take_from(None, args).expect("the classes");

    assert_eq!(
        classes,
        Classes::new(
            None,
            vec![
                mapping("hop", "com.example.HopTest"),
                mapping("bundle", "com.example.BundleTest")
            ]
        )
    );
    assert_eq!(
        rest,
        os_args(&["--nocapture", "--wrapper-include-module=hop"])
    );
    assert!(classes.maps_modules());
    let (plain, _) =
        Classes::take_from(Some("C".to_owned()), os_args(&["--shuffle"])).expect("the classes");
    assert!(!plain.maps_modules());
    assert!(plain.is_active());
}

#[test]
fn refuses_an_option_without_a_module_or_a_class() {
    for arg in [
        "--wrapper-class-for-module=hop",
        "--wrapper-class-for-module==C",
        "--wrapper-class-for-module=hop=",
    ] {
        let error = Classes::take_from(None, os_args(&[arg])).expect_err("a refusal");

        assert!(
            error.to_string().contains("must name a module and a class"),
            "{error}"
        );
    }
}

#[test]
fn refuses_a_module_with_two_classes() {
    let args = os_args(&[
        "--wrapper-class-for-module=hop=A",
        "--wrapper-class-for-module=hop=B",
    ]);

    let error = Classes::take_from(None, args).expect_err("a refusal");

    assert_eq!(
        error.to_string(),
        "The module hop has more than one --wrapper-class-for-module= option."
    );
}

/// A test takes the class of its module, a nested module included, and else the class of the target.
#[test]
fn gives_each_test_the_class_of_its_module() {
    let classes = Classes::new(
        Some("com.example.RestTest".to_owned()),
        vec![mapping("hop", "com.example.HopTest")],
    );

    assert_eq!(
        classes.class_of("hop::noHopSumsAContext"),
        Some("com.example.HopTest")
    );
    assert_eq!(
        classes.class_of("gates::hop::tests::scan"),
        Some("com.example.HopTest")
    );
    assert_eq!(
        classes.class_of("hop_cache::scan"),
        Some("com.example.RestTest")
    );
    assert_eq!(classes.module_class("hop_cache::scan"), None);
    assert_eq!(classes.class_of("hop"), Some("com.example.RestTest"));
    assert!(classes.names("com.example.HopTest"));
    assert!(classes.names("com.example.RestTest"));
    assert!(!classes.names("hop"));
}

#[test]
fn refuses_two_tests_of_one_case_name_under_one_class() {
    let classes = Classes::new(Some("com.example.ModelTest".to_owned()), vec![]);

    let error = classes
        .check(&names(&["model::a", "descriptors::a"]))
        .expect_err("a refusal");

    assert_eq!(
        error.to_string(),
        "The tests model::a and descriptors::a have the one case name a under the class \
         com.example.ModelTest. Rename one of them."
    );
    classes
        .check(&names(&["model::a", "model::b"]))
        .expect("no refusal");
}

/// Two classes of two modules can each hold a case of one name, as two JUnit classes can.
#[test]
fn accepts_one_case_name_under_two_classes() {
    let classes = Classes::new(None, vec![mapping("hop", "A"), mapping("bundle", "B")]);

    classes
        .check(&names(&[
            "hop::scan",
            "bundle::scan",
            "other::scan",
            "more::scan",
        ]))
        .expect("no refusal");
}

#[test]
fn refuses_a_test_in_two_modules_of_two_classes() {
    let classes = Classes::new(None, vec![mapping("gates", "A"), mapping("hop", "B")]);

    let error = classes
        .check(&names(&["gates::hop::scan"]))
        .expect_err("a refusal");

    assert_eq!(
        error.to_string(),
        "The test gates::hop::scan is in the module gates of the class A and in the module hop of the class B. \
         Map only one of them."
    );
}

/// A module that holds no test is a name that the binary does not have, so its class would report nothing.
#[test]
fn refuses_a_module_without_a_test() {
    let classes = Classes::new(None, vec![mapping("hop", "A"), mapping("hops", "B")]);

    let error = classes
        .check(&names(&["hop::scan"]))
        .expect_err("a refusal");

    assert_eq!(
        error.to_string(),
        "The module hops of --wrapper-class-for-module= holds no test of the binary."
    );
}
