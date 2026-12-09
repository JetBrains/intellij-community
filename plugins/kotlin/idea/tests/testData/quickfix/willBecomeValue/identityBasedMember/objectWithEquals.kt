// "Add 'data' modifier" "false"
// LANGUAGE_VERSION: 2.5
// K2_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
// K2_AFTER_ERROR: IDENTITY_BASED_MEMBER_IN_WILL_BECOME_VALUE_CLASS
@file:OptIn(ExperimentalValueClassesApi::class)

// A data object cannot declare equals or hashCode
@WillBecomeValue
object <caret>Empty {
    override fun equals(other: Any?): Boolean = other === this
    override fun hashCode(): Int = 0
}
