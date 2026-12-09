// "Replace with 'inline value'" "false"
// LANGUAGE_VERSION: 2.4
// WITH_STDLIB
// Before 2.5 there is no explicit 'inline value' syntax, so the fix gives '@JvmInline value'
<caret>inline class Foo(val x: Int)
