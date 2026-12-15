// "Create class 'Unknown'" "false"
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// K2_ERROR: UNRESOLVED_REFERENCE
// K2_AFTER_ERROR: UNRESOLVED_REFERENCE
inline value class A(val a: String) : Unknown<caret>
