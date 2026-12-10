// PROBLEM: none
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// With full value classes, a 'value class' without 'inline' is a full value class
value class <caret>Color(val rgb: Int)
