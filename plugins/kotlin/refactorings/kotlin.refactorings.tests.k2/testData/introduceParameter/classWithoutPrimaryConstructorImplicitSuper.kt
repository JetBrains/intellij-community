// TARGET:
// WITH_DEFAULT_VALUE: false
open class A {
    fun f() = <selection>1 + 2</selection>
}

class B : A()

class C : A {
    constructor(i: Int)
}

fun test() {
    A()
}