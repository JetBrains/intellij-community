public inline fun <T, R> with(receiver: T, f: T.() -> R): R = receiver.f()

lateinit var other: A

// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    fun f() = <selection>with(other) { this.a + a }</selection>
}

fun test() {
    A(5)
}
