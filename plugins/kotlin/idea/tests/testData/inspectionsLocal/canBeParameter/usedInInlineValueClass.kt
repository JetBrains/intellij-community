// PROBLEM: none
// LANGUAGE_VERSION: 2.5
// WITH_STDLIB
// An inline value class needs 'val' on each parameter of the primary constructor
inline value class Id(<caret>val v: Int) {
    init { require(v > 0) }
}
