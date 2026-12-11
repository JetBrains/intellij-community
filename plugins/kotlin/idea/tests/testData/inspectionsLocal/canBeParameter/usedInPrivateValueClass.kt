// PROBLEM: none
// WITH_STDLIB
// A value class needs 'val' on each parameter of the primary constructor
@JvmInline
value class Email(private <caret>val raw: String) {
    init { require("@" in raw) }
}
