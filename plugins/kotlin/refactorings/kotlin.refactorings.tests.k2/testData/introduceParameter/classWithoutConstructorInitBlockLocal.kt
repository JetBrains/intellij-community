fun use(x: Int) {}

// TARGET:
// WITH_DEFAULT_VALUE: false
class A {
    init {
        val t = 1
        use(<selection>t + 1</selection>)
    }
}

fun test() {
    A()
}
