// TARGET:
// NAME: p
class A(val a: Int) {
    val p = 0

    fun foo() = <selection>2</selection> * a
}

fun test() {
    A(1)
}
