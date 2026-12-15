// WITH_DEFAULT_VALUE: false

class V(val x: Int) {
    operator fun get(a: Int): Int {
        return x + a + <selection>1</selection>
    }
}

fun test() {
    V(1).get(2)
}
