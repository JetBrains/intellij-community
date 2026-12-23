fun foo(p: Int) {}
fun foo(p: String) {}

fun bar(p1: Any, p2: Any, p3: Any, p4: Any) {
    if (p1 is Int && p2 is String && p3 is Char) {
        foo(<caret>)
    }
}

// EXIST: { lookupString: "p1", typeText: "Int" }
// EXIST: { lookupString: "p2", typeText: "String" }
// ABSENT: p3
// ABSENT: p4
