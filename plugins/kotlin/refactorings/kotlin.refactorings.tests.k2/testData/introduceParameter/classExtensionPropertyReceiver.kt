// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    val A.next: Int
        get() = <selection>a + 1</selection>
}

fun test() {
    A(5)
}
