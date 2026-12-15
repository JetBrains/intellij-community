// "Create class 'Unknown'" "false"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// K2_ERROR: UNRESOLVED_REFERENCE
// K2_AFTER_ERROR: UNRESOLVED_REFERENCE
// KTIJ-40791: a '@JvmInline value class' cannot extend a class, the same as an 'inline value class'
@JvmInline
value class A(val a: String) : Unknown<caret>
