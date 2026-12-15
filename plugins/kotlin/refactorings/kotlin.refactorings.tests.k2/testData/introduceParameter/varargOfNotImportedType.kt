// WITH_DEFAULT_VALUE: false
fun foo(vararg units: java.util.concurrent.TimeUnit): Int {
    return (<selection>units.size + 1</selection>) * 2
}

fun test() {
    foo(java.util.concurrent.TimeUnit.SECONDS)
}
