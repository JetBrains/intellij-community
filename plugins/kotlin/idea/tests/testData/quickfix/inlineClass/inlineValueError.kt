// "Replace with 'inline value'" "true"
// LANGUAGE_VERSION: 2.5
// COMPILER_ARGUMENTS: -XXLanguage:+ExplicitInlineValueClassesSyntaxRequiredOnAllPlatforms
// K2_ERROR: INLINE_CLASS_DEPRECATED_ERROR
<caret>inline class Foo(val x: Int)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.InlineClassDeprecatedFix
