// "Replace with 'inline value'" "true"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// K2_ERROR: JVM_INLINE_WITHOUT_VALUE_CLASS
// 'inline value class' is inline on every platform, so the fix removes '@JvmInline'
@JvmInline
<caret>inline class Foo(val x: Int)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.InlineClassDeprecatedFix
