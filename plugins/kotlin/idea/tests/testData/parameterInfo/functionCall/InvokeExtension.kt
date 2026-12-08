package test

class A

operator fun A.invoke(i: Int) {
}

fun main(args: Array<String>) {
    val a = A()
    a(<caret>)
}
