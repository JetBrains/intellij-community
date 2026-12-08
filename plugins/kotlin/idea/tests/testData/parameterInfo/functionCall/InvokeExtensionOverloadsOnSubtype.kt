package test

open class Base

class Derived : Base()

operator fun Base.invoke(i: Int) {
}

operator fun Derived.invoke(s: String) {
}

operator fun String.invoke(b: Boolean) {
}

open class Parent {
    open val v: Base = Base()
}

class Child : Parent() {
    override val v: Derived = Derived()
}

fun main(child: Child) {
    child.v(<caret>)
}
