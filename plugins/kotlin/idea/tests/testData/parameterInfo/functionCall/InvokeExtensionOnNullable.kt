package test

class A

operator fun A.invoke(i: Int) {
}

fun main(a: A?) {
    a(<caret>)
}
