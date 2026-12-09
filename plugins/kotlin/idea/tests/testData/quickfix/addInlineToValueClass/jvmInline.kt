// "Add 'inline' modifier" "false"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// '@JvmInline' already makes the class inline
@JvmInline
<caret>value class Color(val rgb: Int)
