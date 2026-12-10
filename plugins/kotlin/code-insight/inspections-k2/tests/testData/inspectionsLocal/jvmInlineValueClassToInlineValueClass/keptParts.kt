// PROBLEM: Value class with '@JvmInline' can be replaced with 'inline value class'
// FIX: Replace '@JvmInline' with 'inline' modifier
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
/**
 * A box.
 */
@Deprecated("Use Holder")
// the comment stays
@JvmInline
internal value class <caret>Box<T>(val value: T) {
    fun get(): T = value
}
