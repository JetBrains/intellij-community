// PROBLEM: Value class is inline only because it has one property
// FIX: Add explicit 'inline' modifier
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
@[JvmInline]
value class <caret>Color(val rgb: Int)
