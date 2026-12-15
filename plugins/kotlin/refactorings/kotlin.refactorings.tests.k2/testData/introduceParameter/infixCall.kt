// WITH_DEFAULT_VALUE: false

class V(val x: Int) {
    infix fun add(o: V): V {
        return V(x + o.x + <selection>1</selection>)
    }
}

fun test() {
    V(1) add V(2)
    V(1).add(V(2))
}
