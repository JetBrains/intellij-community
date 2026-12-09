// IS_APPLICABLE: false
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// LANGUAGE_VERSION: 2.5
@file:OptIn(ExperimentalValueClassesApi::class)

@WillBecomeValue
object <caret>Empty {
    override fun toString(): String = "Empty"
}
