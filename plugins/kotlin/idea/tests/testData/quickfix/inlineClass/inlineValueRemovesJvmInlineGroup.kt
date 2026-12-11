// "Replace with 'inline value'" "true"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// K2_ERROR: JVM_INLINE_WITHOUT_VALUE_CLASS
@[JvmInline]
<caret>inline class Br(val value: Int)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.InlineClassDeprecatedFix
