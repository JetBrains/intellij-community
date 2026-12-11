// PROBLEM: none
// WITH_STDLIB
// A deprecated inline class needs 'val' on each parameter of the primary constructor
inline class Id(<caret>val v: Int) {
    init { require(v > 0) }
}
