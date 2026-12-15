// WITH_DEFAULT_VALUE: false
open class A {
    constructor(s: String)

    constructor() : this("")

    fun f() = <selection>1 + 2</selection>
}

class B : A {
    constructor() : super("b")
}

class C : A {
    constructor(i: Int) : super()
}

fun test() {
    A("a")
    A()
    A().f()
}