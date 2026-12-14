fun test(s: Any) {
    s.foo()
}

fun Any.<caret>foo() = this is String && length > 0
