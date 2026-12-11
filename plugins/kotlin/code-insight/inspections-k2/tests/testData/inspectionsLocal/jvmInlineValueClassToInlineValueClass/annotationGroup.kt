// PROBLEM: Value class with '@JvmInline' can be replaced with 'inline value class'
// FIX: Replace '@JvmInline' with 'inline' modifier
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
@[<caret>JvmInline]
value class Color(val rgb: Int)
