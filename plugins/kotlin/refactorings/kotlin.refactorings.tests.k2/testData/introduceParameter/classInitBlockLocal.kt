fun use(x: Int) {}

// TARGET:
// WITH_DEFAULT_VALUE: false
class A(val a: Int) {
    init {
        val t = 1
        use(<selection>t + a</selection>)
    }
}

fun test() {
    A(5)
}
