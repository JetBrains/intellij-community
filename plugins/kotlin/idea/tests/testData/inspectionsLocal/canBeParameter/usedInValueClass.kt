// PROBLEM: none
// WITH_STDLIB
// A value class needs 'val' on each parameter of the primary constructor
@JvmInline
value class Id(<caret>val v: Int) {
    init { require(v > 0) }
}
