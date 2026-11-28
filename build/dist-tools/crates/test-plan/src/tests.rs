use super::{ClassFile, ClassWeights, MINIMAL_WEIGHT, Plan, SHARE_FLOOR, Unit, WEIGHT_PER_PERCENT, assign, is_class_entry, units};
use crate::test_support::{ACC_ABSTRACT, ACC_FINAL, ACC_INTERFACE, ACC_PUBLIC, ACC_STATIC, Class};

fn classes(classes: &[Class]) -> Vec<ClassFile> {
    classes.iter().map(|class| ClassFile::read(&class.bytes()).unwrap()).collect()
}

fn unit(name: &str, weight: u64) -> Unit {
    Unit {
        name: name.to_owned(),
        weight,
    }
}

#[test]
fn the_entries_of_a_jar_that_the_plan_reads() {
    assert!(is_class_entry("pkg/FooTest.class"));
    assert!(is_class_entry("Default.class"));
    assert!(!is_class_entry("module-info.class"));
    assert!(!is_class_entry("META-INF/versions/9/module-info.class"));
    assert!(!is_class_entry("META-INF/versions/21/pkg/FooTest.class"));
    assert!(!is_class_entry("pkg/messages.properties"));
}

fn names(units: &[Unit]) -> Vec<&str> {
    units.iter().map(|unit| unit.name.as_str()).collect()
}

#[test]
fn a_unit_has_the_shape_and_a_test_in_sight_an_unknown_supertype_or_a_class_annotation() {
    let units = units(
        classes(&[
            Class::new("pkg.Base")
                .flags(ACC_PUBLIC | ACC_ABSTRACT)
                .annotated_method("inherited"),
            Class::new("pkg.Base$Nested")
                .member_of("pkg.Base", ACC_PUBLIC | ACC_STATIC)
                .annotated_method("nested"),
            Class::new("pkg.Api").flags(ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT),
            Class::new("pkg.Api$Impl")
                .member_of("pkg.Api", ACC_PUBLIC | ACC_STATIC | ACC_FINAL)
                .method("testIt"),
            // only an inherited test from a base in the jars
            Class::new("pkg.Inherits").extends("pkg.Base"),
            Class::new("pkg.InheritsTwice").extends("pkg.Inherits"),
            // only an interface in the jars declares the test method, as a default method
            Class::new("pkg.WithTests")
                .flags(ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT)
                .annotated_method("fromInterface"),
            Class::new("pkg.ImplementsTests").implements("pkg.WithTests"),
            // a base of another module: its methods are unknown
            Class::new("pkg.OutsideBase").extends("com.intellij.testFramework.LightPlatformTestCase"),
            // a JUnit 3 class
            Class::new("pkg.JUnit3").extends("junit.framework.TestCase").method("testOld"),
            Class::new("pkg.JUnit3Suite").static_method("suite"),
            // a suite without methods
            Class::new("pkg.AllTests")
                .annotated("org.junit.platform.suite.api.Suite")
                .annotated("kotlin.Metadata"),
            // a test class with only a @Nested inner class
            Class::new("pkg.Outer").inner_entry("pkg.Outer$Inner", Some("pkg.Outer"), Some("Inner"), ACC_PUBLIC),
            Class::new("pkg.Outer$Inner")
                .member_of("pkg.Outer", ACC_PUBLIC)
                .annotated_method("a"),
            Class::new("pkg.Outer$1")
                .enclosed_by("pkg.Outer")
                .inner_entry("pkg.Outer$1", None, None, 0)
                .method("testAnonymous"),
            Class::new("pkg.1$1")
                .member_of("pkg.1", ACC_PUBLIC | ACC_STATIC | ACC_FINAL)
                .annotated_method("digits"),
            // no unit: a Kotlin class with only `kotlin.Metadata`, and a production class of the platform types
            Class::new("pkg.KotlinData").annotated("kotlin.Metadata").method("component1"),
            Class::new("pkg.Task")
                .implements("java.lang.Runnable")
                .implements("kotlin.jvm.functions.Function0")
                .method("run"),
            Class::new("pkg.Plain").method("helper"),
            // no unit: supertypes and class annotations of the JDK, also of the JDK of one OS only
            Class::new("pkg.Gesture")
                .extends("apple.laf.JRSUIControl")
                .implements("com.apple.eawt.event.GesturePhaseListener")
                .implements("sun.misc.SignalHandler")
                .method("gestureBegan"),
            Class::new("pkg.Handler")
                .extends("jdk.jfr.Event")
                .implements("com.sun.net.httpserver.HttpHandler")
                .implements("javax.swing.Action")
                .annotated("jdk.jfr.Name")
                .annotated("javax.annotation.processing.Generated"),
        ]),
        &ClassWeights::default(),
    );
    assert_eq!(
        names(&units),
        [
            "pkg.1$1",
            "pkg.AllTests",
            "pkg.Api$Impl",
            "pkg.Base$Nested",
            "pkg.ImplementsTests",
            "pkg.Inherits",
            "pkg.InheritsTwice",
            "pkg.JUnit3",
            "pkg.JUnit3Suite",
            "pkg.Outer",
            "pkg.OutsideBase",
        ]
    );
}

#[test]
fn the_rows_weigh_their_units_and_the_rest_goes_evenly_to_the_units_with_a_test_in_sight() {
    let weights = ClassWeights::parse(
        "# shares of the class time\n60.00\tpkg.Heavy\n30.5\tpkg.Abstract\n9\tpkg.Gone\n",
        "x.class-weights.tsv",
    )
    .unwrap();
    let units = units(
        classes(&[
            Class::new("pkg.Heavy").annotated_method("a"),
            // a row of a class that is no unit goes to its static nested units
            Class::new("pkg.Abstract").flags(ACC_PUBLIC | ACC_ABSTRACT),
            Class::new("pkg.Abstract$First")
                .member_of("pkg.Abstract", ACC_PUBLIC | ACC_STATIC)
                .annotated_method("a"),
            Class::new("pkg.Abstract$Second")
                .member_of("pkg.Abstract", ACC_PUBLIC | ACC_STATIC)
                .annotated_method("b"),
            Class::new("pkg.Light").annotated_method("a"),
            Class::new("pkg.Lighter").annotated_method("a"),
            Class::new("pkg.Production").extends("com.intellij.openapi.Disposable"),
        ]),
        &weights,
    );
    let percent = WEIGHT_PER_PERCENT;
    assert_eq!(
        units,
        vec![
            unit("pkg.Abstract$First", 30 * percent / 2 + percent / 4),
            unit("pkg.Abstract$Second", 30 * percent / 2 + percent / 4),
            unit("pkg.Heavy", 60 * percent),
            // the rows that matched a unit leave 9.5 %; the row of `pkg.Gone` counts for nothing
            unit("pkg.Light", 95 * percent / 20),
            unit("pkg.Lighter", 95 * percent / 20),
            unit("pkg.Production", MINIMAL_WEIGHT),
        ]
    );
}

#[test]
fn rows_of_100_percent_leave_the_floor_to_the_other_units() {
    let weights = ClassWeights::parse("#\n60\tpkg.A\n40\tpkg.B\n", "w").unwrap();
    let units = units(
        classes(&[
            Class::new("pkg.A").annotated_method("a"),
            Class::new("pkg.B").annotated_method("b"),
            Class::new("pkg.C").annotated_method("c"),
        ]),
        &weights,
    );
    assert_eq!(units[2], unit("pkg.C", SHARE_FLOOR));
}

#[test]
fn a_malformed_weights_line_names_the_file_and_the_line() {
    for (text, message) in [
        (
            "#\n12.345\tpkg.A\n",
            "w:2: expected a percent with at most two decimals, but got `12.345`",
        ),
        ("#\n1.\tpkg.A\n", "w:2: expected a percent with at most two decimals, but got `1.`"),
        ("#\n12\n", "w:2: expected `<percent>\\t<class>`, but got `12`"),
        ("#\n1\tpkg.A\n2\tpkg.A\n", "w:3: the class pkg.A has a second row"),
        ("#\n\n1\tpkg.A\n", "w:2: expected `<percent>\\t<class>`, but got ``"),
        ("#\n100.01\tpkg.A\n", "w:2: the share 100.01 of pkg.A is above 100.00"),
        (
            "#\n184467440737095516\tpkg.A\n",
            "w:2: the share 184467440737095516 of pkg.A is above 100.00",
        ),
        (
            "#\n60.5\tpkg.A\n39.51\tpkg.B\n",
            "w:3: the shares sum to 100.01 with this row, above 100.00",
        ),
    ] {
        assert_eq!(format!("{:#}", ClassWeights::parse(text, "w").unwrap_err()), message);
    }
}

#[test]
fn the_first_class_of_a_name_counts() {
    let units = units(
        classes(&[Class::new("pkg.Dup"), Class::new("pkg.Dup").annotated_method("second")]),
        &ClassWeights::default(),
    );
    assert_eq!(units, []);
}

#[test]
fn a_cycle_of_supertypes_ends() {
    let units = units(
        classes(&[
            Class::new("pkg.A").extends("pkg.B").method("testA"),
            Class::new("pkg.B").extends("pkg.A"),
        ]),
        &ClassWeights::default(),
    );
    assert_eq!(names(&units), ["pkg.A", "pkg.B"]);
}

#[test]
fn the_heaviest_unit_goes_first_to_the_lightest_shard() {
    let units = [unit("a", 5), unit("b", 3), unit("c", 3), unit("d", 2), unit("e", 1)];
    // the loads go from (5, 0, 0) to (5, 3, 3); d goes to the lower index of the equal loads, and e to the lighter shard
    assert_eq!(assign(&units, 3), vec![0, 1, 2, 1, 2]);
    assert_eq!(assign(&units, 1), vec![0; 5]);
}

#[test]
fn an_equal_weight_orders_by_name() {
    let units = [unit("z", 1), unit("y", 1), unit("x", 1)];
    assert_eq!(assign(&units, 2), vec![0, 1, 0]);
}

#[test]
fn the_plan_text_names_the_jars_and_the_shard_of_each_unit() {
    let plan = Plan::new(
        2,
        vec!["b-tests.jar".to_owned(), "a-tests.jar".to_owned()],
        classes(&[
            Class::new("pkg.Big").annotated_method("one").annotated_method("two"),
            Class::new("pkg.Small").annotated("org.junit.runner.RunWith"),
            Class::new("pkg.Mid").method("testOne"),
        ]),
        &ClassWeights::default(),
    )
    .unwrap();
    assert_eq!(
        plan.text(),
        "version\t1\nshards\t2\njar\ta-tests.jar\njar\tb-tests.jar\n0\tpkg.Big\n1\tpkg.Mid\n0\tpkg.Small\n"
    );
    assert_eq!(plan.weights_text(), "0\t5000000\tpkg.Big\n1\t5000000\tpkg.Mid\n0\t1\tpkg.Small\n");
}

#[test]
fn one_shard_without_units_is_a_plan_without_units() {
    let plan = Plan::new(
        1,
        vec!["_main/pkg/a.jar".to_owned()],
        classes(&[Class::new("pkg.Plain")]),
        &ClassWeights::default(),
    )
    .unwrap();
    assert_eq!(plan.text(), "version\t1\nshards\t1\njar\t_main/pkg/a.jar\n");
}

#[test]
fn a_plan_refuses_more_shards_than_units_and_a_repeated_jar_name() {
    let two = || classes(&[Class::new("pkg.A").annotated_method("a"), Class::new("pkg.B").annotated_method("b")]);
    let none = ClassWeights::default();
    let error = Plan::new(3, vec!["a.jar".to_owned()], two(), &none).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        "the shard count 3 is greater than the 2 test units of the jars a.jar: lower `shard_count` of the target"
    );
    let error = Plan::new(2, vec!["a.jar".to_owned()], Vec::new(), &none).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        "the jars a.jar hold no test unit, so the 2 shards of the target would run nothing: the target needs no `shard_count`"
    );
    let error = Plan::new(0, vec!["a.jar".to_owned()], two(), &none).unwrap_err();
    assert_eq!(format!("{error:#}"), "the shard count is 0, but a plan has at least one shard");
    let error = Plan::new(1, vec!["a.jar".to_owned(), "a.jar".to_owned()], Vec::new(), &none).unwrap_err();
    assert_eq!(format!("{error:#}"), "the jar a.jar occurs twice");
}
