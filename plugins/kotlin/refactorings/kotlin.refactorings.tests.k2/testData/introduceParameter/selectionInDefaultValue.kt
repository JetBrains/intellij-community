// WITH_DEFAULT_VALUE: false
fun foo(a: Int = <selection>1 + 2</selection>) = a

fun test() {
    foo()
    foo(5)
}

// IGNORE_K2