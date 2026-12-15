// WITH_DEFAULT_VALUE: false

class V {
    var x = 0

    operator fun set(a: Int, b: Int) {
        x = a + b + <selection>1</selection>
    }
}

fun test() {
    V().set(2, 3)
}
