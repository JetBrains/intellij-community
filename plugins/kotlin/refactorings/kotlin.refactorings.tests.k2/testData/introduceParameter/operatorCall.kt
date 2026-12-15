// WITH_DEFAULT_VALUE: false

class V(val x: Int) {
    operator fun plus(o: V): V {
        return V(x + o.x + <selection>1</selection>)
    }
}

fun test() {
    V(1) + V(2)
    V(1).plus(V(2))
}
