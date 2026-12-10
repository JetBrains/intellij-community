// PROBLEM: none
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
package test

annotation class JvmInline

@JvmInline
value class <caret>Color(val rgb: Int)
