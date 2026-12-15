// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    val x = try {
        10 / a
    } catch (e: ArithmeticException) {
        <selection>e.hashCode() + a</selection>
    }
}

fun test() {
    A(5)
}
