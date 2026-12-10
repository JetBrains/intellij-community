// PROBLEM: Value class with '@JvmInline' can be replaced with 'inline value class'
// FIX: Replace '@JvmInline' with 'inline' modifier
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
import kotlin.jvm.JvmInline

@JvmInline
value class <caret>Color(val rgb: Int)
