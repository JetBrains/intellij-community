fun test(s: Any) {
    s.foo()
}

fun Any.<caret>foo() = this is String && hasContent()

fun String.hasContent() = length > 0
