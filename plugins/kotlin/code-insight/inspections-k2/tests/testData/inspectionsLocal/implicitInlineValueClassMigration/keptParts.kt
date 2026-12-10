// PROBLEM: Value class is inline only because it has one property
// FIX: Add explicit 'inline' modifier
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// K2_ERROR: INLINE_VALUE_CLASS_WITHOUT_EXPLICIT_INLINE_ERROR
/**
 * A box.
 */
@Deprecated("Use Holder")
// the comment stays
internal value class <caret>Box<T>(val value: T) {
    fun get(): T = value
}
