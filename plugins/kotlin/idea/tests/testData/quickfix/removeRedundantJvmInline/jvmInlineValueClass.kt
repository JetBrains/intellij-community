// "Remove redundant '@JvmInline' annotation" "false"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// '@JvmInline value class' is valid, and the annotation is not redundant
@<caret>JvmInline
value class Color(val rgb: Int)