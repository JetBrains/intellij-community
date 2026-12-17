use pretty_assertions::assert_eq;

use super::*;

#[test]
fn only_an_option_other_than_an_exclude_option_narrows_the_run() {
    let main = Junit5Filters::parse("exclude-tag=sample-slow");
    assert!(!main.narrows());
    assert_eq!(main.excluded_tags().collect::<Vec<_>>(), ["sample-slow"]);
    assert_eq!(main.included_tags().count(), 0);
    let slow = Junit5Filters::parse("include-tag=sample-slow;include-package=com.a");
    assert!(slow.narrows());
    assert_eq!(slow.included_tags().collect::<Vec<_>>(), ["sample-slow"]);
    assert!(Junit5Filters::parse(r"include-classname=com\.a\.FooTest").narrows());
    assert!(Junit5Filters::parse("garbage").narrows(), "an entry bt cannot read narrows the run");
    assert!(!Junit5Filters::parse("").narrows());
}

const KOTLIN: &str = r#"package com.a

import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/**
 * The KDoc.
 */
@Tag("sample-slow")
@ExtendWith(
  Foo::class,
)
@Tag(value = "second")
class SlowTest {
  @Test
  fun one() {}
}

@TestApplication
class FastTest {
}
"#;

/// The annotations above a declaration end at the KDoc, and those of the next class end at the blank line before it.
#[test]
fn a_class_declares_the_tags_of_the_annotations_above_it() {
    assert_eq!(declared_tags(KOTLIN, 14), ["sample-slow", "second"]);
    assert_eq!(declared_tags(KOTLIN, 20), Vec::<String>::new());
    assert_eq!(declared_tags(KOTLIN, 0), Vec::<String>::new());
    assert_eq!(declared_tags(KOTLIN, 99), Vec::<String>::new());
}

/// The JUnit `Tag` counts by its FQN or through an import. The `Tag` of the XML serializer is no JUnit tag.
#[test]
fn only_the_junit_tag_counts() {
    let xml = "import com.intellij.util.xmlb.annotations.Tag\n\n@Tag(\"state\")\nclass StateTest\n";
    assert_eq!(declared_tags(xml, 4), Vec::<String>::new());
    let qualified = "@org.junit.jupiter.api.Tag(\"sample-slow\") class SlowTest\n";
    assert_eq!(declared_tags(qualified, 1), ["sample-slow"]);
    let java = "import org.junit.jupiter.api.*;\n\n@Tags({@Tag(\"a\"), @Tag(\"b\")})\npublic class JavaTest {\n}\n";
    assert_eq!(declared_tags(java, 4), ["a", "b"]);
}
