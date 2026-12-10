// PROBLEM: Value class with '@JvmInline' can be replaced with 'inline value class'
// FIX: Replace '@JvmInline' with 'inline' modifier
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// '@JvmInline value class' and 'inline value class' are both inline classes with full value classes
@JvmInline
value class <caret>Color(val rgb: Int)
