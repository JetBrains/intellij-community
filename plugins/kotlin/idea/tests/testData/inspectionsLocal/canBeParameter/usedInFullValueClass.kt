// PROBLEM: none
// LANGUAGE_VERSION: 2.5
// COMPILER_ARGUMENTS: -XXLanguage:+FullValueClasses
// WITH_STDLIB
// A value class with two properties needs 'val' on each parameter of the primary constructor
value class Point(<caret>val x: Int, val y: Int) {
    init { require(x > 0) }
    fun sum(): Int = y
}
