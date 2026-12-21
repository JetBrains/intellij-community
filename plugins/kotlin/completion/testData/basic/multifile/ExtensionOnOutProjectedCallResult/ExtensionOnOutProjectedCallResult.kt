package main

class Foo<T : Number>(val x: T) {
    fun foo(): T = x
}

fun test(x: Foo<out Int>) {
    x.foo().<caret>
}

// EXIST: intExtension
// EXIST: numberExtension
// EXIST: anyExtension
// ABSENT: doubleExtension
// ABSENT: unrelatedExtension
