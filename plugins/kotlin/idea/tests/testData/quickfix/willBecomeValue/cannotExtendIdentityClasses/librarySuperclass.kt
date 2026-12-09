// "/Add '@WillBecomeValue' annotation.*/" "false"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
// K2_AFTER_ERROR: WILL_BECOME_VALUE_CLASS_CANNOT_EXTEND_IDENTITY_CLASSES
@file:OptIn(ExperimentalValueClassesApi::class)

// AbstractIterator is in the library, so the fix cannot mark it
@WillBecomeValue
class Counter(val limit: Int) : <caret>AbstractIterator<Int>() {
    override fun computeNext() = done()
    override fun equals(other: Any?): Boolean = other is Counter && other.limit == limit
    override fun hashCode(): Int = limit
    override fun toString(): String = "Counter($limit)"
}
