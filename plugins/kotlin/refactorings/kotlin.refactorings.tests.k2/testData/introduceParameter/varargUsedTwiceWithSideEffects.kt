// WITH_DEFAULT_VALUE: false
class A(val n: Int)

fun foo(vararg items: Any): Int {
    return (<selection>items.size + items.size</selection>) * 2
}

fun test() {
    var k = 0
    foo(A(1), k++)
}
