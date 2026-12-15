// SINGLE_REPLACE
fun foo(): String {
    val x = <selection>"hello"</selection>
    return "hello" + x
}

fun bar() = foo()
