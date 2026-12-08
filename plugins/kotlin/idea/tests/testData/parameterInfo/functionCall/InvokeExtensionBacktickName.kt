package test

class A

operator fun A.invoke(i: Int) {
}

class Holder {
    val `my a` = A()
}

fun main(holder: Holder) {
    holder.`my a`(<caret>)
}
