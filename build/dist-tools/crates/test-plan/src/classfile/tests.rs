use super::{ClassFile, Nesting, decode_modified_utf8};
use crate::test_support::{ACC_ABSTRACT, ACC_ANNOTATION, ACC_FINAL, ACC_INTERFACE, ACC_PRIVATE, ACC_PUBLIC, ACC_STATIC, Class};

fn read(class: &Class) -> ClassFile {
    ClassFile::read(&class.bytes()).unwrap()
}

#[test]
fn the_reader_takes_the_facts_of_the_unit_rule() {
    let class = read(
        &Class::new("pkg.FooTest")
            .extends("pkg.Base")
            .implements("pkg.Api")
            .implements("java.lang.Runnable")
            .annotated("org.junit.platform.suite.api.Suite")
            .annotated("kotlin.Metadata")
            .method("helper")
            .static_method("suite")
            .inner_entry("pkg.FooTest$Inner", Some("pkg.FooTest"), Some("Inner"), ACC_PUBLIC),
    );
    assert_eq!(
        class,
        ClassFile {
            name: "pkg.FooTest".to_owned(),
            super_name: Some("pkg.Base".to_owned()),
            access_flags: ACC_PUBLIC,
            has_enclosing_method: false,
            nesting: None,
            interfaces: vec!["pkg.Api".to_owned(), "java.lang.Runnable".to_owned()],
            has_test_method: false,
            has_suite_method: true,
            has_non_static_inner: true,
            annotations: vec!["org.junit.platform.suite.api.Suite".to_owned(), "kotlin.Metadata".to_owned()],
        }
    );
    assert!(class.has_unit_shape());
}

#[test]
fn a_test_method_has_an_annotation_or_a_test_prefix_and_a_static_nested_member_is_no_inner_class() {
    let class = read(&Class::new("pkg.A").method("testOld").inner_entry(
        "pkg.A$Nested",
        Some("pkg.A"),
        Some("Nested"),
        ACC_PUBLIC | ACC_STATIC,
    ));
    assert!(class.has_test_method);
    assert!(!class.has_non_static_inner);
    assert!(read(&Class::new("pkg.B").annotated_method("works")).has_test_method);
    // an instance method `suite` is no JUnit 3 suite
    assert!(!read(&Class::new("pkg.C").method("suite")).has_suite_method);
}

#[test]
fn an_abstract_class_an_interface_and_an_annotation_are_no_units() {
    for flags in [
        ACC_PUBLIC | ACC_ABSTRACT,
        ACC_PUBLIC | ACC_INTERFACE | ACC_ABSTRACT,
        ACC_INTERFACE | ACC_ABSTRACT | ACC_ANNOTATION,
    ] {
        assert!(!read(&Class::new("pkg.Base").flags(flags)).has_unit_shape(), "{flags:#06x}");
    }
}

#[test]
fn a_static_nested_class_is_a_unit_in_an_abstract_class_and_in_an_interface() {
    let in_abstract = read(&Class::new("pkg.Base$Nested").member_of("pkg.Base", ACC_PUBLIC | ACC_STATIC));
    assert_eq!(
        in_abstract.nesting,
        Some(Nesting {
            outer: Some("pkg.Base".to_owned()),
            flags: ACC_PUBLIC | ACC_STATIC
        })
    );
    assert!(in_abstract.has_unit_shape());
    let in_interface = read(&Class::new("pkg.Api$Impl").member_of("pkg.Api", ACC_PUBLIC | ACC_STATIC | ACC_FINAL));
    assert!(in_interface.has_unit_shape());
}

#[test]
fn a_private_static_nested_class_is_a_unit() {
    // Jupiter reports a private test class only after it loads the class, so the plan keeps it
    let nested = read(
        &Class::new("pkg.Outer$Hidden")
            .member_of("pkg.Outer", ACC_PRIVATE | ACC_STATIC)
            .annotated_method("works"),
    );
    assert!(nested.has_unit_shape());
}

#[test]
fn a_non_static_inner_class_is_no_unit() {
    let inner = read(
        &Class::new("pkg.Outer$Inner")
            .member_of("pkg.Outer", ACC_PUBLIC | ACC_FINAL)
            .annotated_method("works"),
    );
    assert!(inner.is_non_static_inner());
    assert!(!inner.has_unit_shape());
}

#[test]
fn a_kotlin_member_class_with_a_digit_name_is_a_unit() {
    // Kotlin `class `1` { class `1` }`: the binary name `pkg.1$1` of a member class without `EnclosingMethod`
    let class = read(&Class::new("pkg.1$1").member_of("pkg.1", ACC_PUBLIC | ACC_STATIC | ACC_FINAL));
    assert!(class.has_unit_shape());
}

#[test]
fn a_local_and_an_anonymous_class_are_no_units() {
    let local = read(
        &Class::new("pkg.Outer$1Local")
            .enclosed_by("pkg.Outer")
            .inner_entry("pkg.Outer$1Local", None, Some("Local"), 0),
    );
    assert!(local.has_enclosing_method);
    assert!(!local.has_unit_shape());
    let anonymous = read(
        &Class::new("pkg.Outer$1")
            .enclosed_by("pkg.Outer")
            .inner_entry("pkg.Outer$1", None, None, ACC_STATIC),
    );
    assert_eq!(
        anonymous.nesting,
        Some(Nesting {
            outer: None,
            flags: ACC_STATIC
        })
    );
    assert!(!anonymous.has_unit_shape());
}

#[test]
fn the_entry_of_another_class_does_not_nest_the_class() {
    let outer = read(&Class::new("pkg.Outer").inner_entry("pkg.Outer$Inner", Some("pkg.Outer"), Some("Inner"), ACC_PUBLIC));
    assert_eq!(outer.nesting, None);
    assert!(outer.has_unit_shape());
}

#[test]
fn an_entry_without_an_outer_class_is_no_inner_class() {
    // JUnit takes a class whose own entry has no outer class and no `EnclosingMethod` for a top-level class
    let class = read(&Class::new("pkg.Odd").inner_entry("pkg.Odd", None, Some("Odd"), ACC_PUBLIC));
    assert!(!class.is_non_static_inner());
    assert!(class.has_unit_shape());
}

#[test]
fn a_name_with_a_tab_or_a_line_end_is_refused() {
    for name in ["pkg.A\tB", "pkg.A\nB", "pkg.A\rB"] {
        let error = ClassFile::read(&Class::new(name).bytes()).unwrap_err();
        assert_eq!(
            format!("{error:#}"),
            format!("the class name {name:?} has a tab or a line end, which the plan text cannot hold")
        );
    }
}

#[test]
fn a_bad_class_file_is_refused() {
    let error = ClassFile::read(b"PK\x03\x04").unwrap_err();
    assert_eq!(format!("{error:#}"), "not a class file: the magic number is not 0xCAFEBABE");

    let bytes = Class::new("pkg.Foo").method("test").bytes();
    let error = ClassFile::read(&bytes[..bytes.len() - 3]).unwrap_err();
    assert_eq!(
        format!("{error:#}"),
        format!("the class file ends at byte {}, but 2 more bytes are expected", bytes.len() - 3)
    );

    let mut bytes = Class::new("pkg.Foo").bytes();
    // the tag of the first constant, after the magic, the version and the count
    bytes[10] = 2;
    let error = ClassFile::read(&bytes).unwrap_err();
    assert_eq!(format!("{error:#}"), "the constant pool entry 1 has the unknown tag 2");

    let mut bytes = Class::new("pkg.Foo").bytes();
    // a count of 2 ends the pool inside the long of entries 1 and 2
    bytes[8..10].copy_from_slice(&2_u16.to_be_bytes());
    let error = ClassFile::read(&bytes).unwrap_err();
    assert_eq!(format!("{error:#}"), "the constant pool ends inside a long or a double, entry 1");

    assert_eq!(
        format!("{:#}", decode_modified_utf8(b"a\0").unwrap_err()),
        "the name has the byte 0x00 at 1, which modified UTF-8 writes as two bytes"
    );
}

#[test]
fn modified_utf8_decodes_two_and_three_byte_units_and_surrogate_pairs() {
    assert_eq!(decode_modified_utf8("pkg/Тест".as_bytes()).unwrap(), "pkg/Тест");
    // U+1F600 as the two encoded surrogates D83D and DE00
    assert_eq!(decode_modified_utf8(&[0xED, 0xA0, 0xBD, 0xED, 0xB8, 0x80]).unwrap(), "\u{1F600}");
    // NUL as two bytes
    assert_eq!(decode_modified_utf8(&[0xC0, 0x80]).unwrap(), "\0");
    assert_eq!(
        format!("{:#}", decode_modified_utf8(&[0xED, 0xA0, 0xBD]).unwrap_err()),
        "the name has an unpaired surrogate"
    );
    assert_eq!(
        format!("{:#}", decode_modified_utf8(&[0xC3]).unwrap_err()),
        "the name has no continuation byte at 1"
    );
}
