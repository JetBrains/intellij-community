package test

class A

operator fun A.invoke(i: Int) {
}

class Holder {
    val a = A()
}

fun main(holder: Holder?) {
    holder?.a(<caret>)
}
