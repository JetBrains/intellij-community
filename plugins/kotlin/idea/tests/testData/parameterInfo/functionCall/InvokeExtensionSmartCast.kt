package test

class A

operator fun A.invoke(i: Int) {
}

fun main(x: Any) {
    if (x is A) {
        x(<caret>)
    }
}
