// "Replace with 'inline value'" "true"
// LANGUAGE_VERSION: 2.5
/** A wrapper. */
@Suppress("unused")
internal /* kind */ <caret>inline class `My Box`<T : Any>(val `the value`: T) {
    fun isEmpty(): Boolean = `the value`.toString().isEmpty()
}
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.InlineClassDeprecatedFix
