// PROBLEM: none
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// Without the option, '@JvmInline value class' stays
@JvmInline
value class <caret>Color(val rgb: Int)
