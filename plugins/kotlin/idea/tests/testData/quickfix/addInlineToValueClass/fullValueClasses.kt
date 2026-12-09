// "Add 'inline' modifier" "false"
// LANGUAGE_VERSION: 2.5
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// With full value classes, a value class without 'inline' is a full value class, and the compiler accepts it
<caret>value class Color(val rgb: Int)
