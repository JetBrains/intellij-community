// WITH_DEFAULT_VALUE: false
open class A {
    constructor() {
        val b = <selection>1 + 2</selection>
    }
}

class B : A {
    constructor(i: Int)
}

fun test() {
    A()
}