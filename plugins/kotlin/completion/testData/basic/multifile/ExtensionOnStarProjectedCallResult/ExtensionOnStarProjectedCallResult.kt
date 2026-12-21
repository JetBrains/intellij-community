package main

class Foo<T : Number>(val x: T) {
    fun foo(): T = x
}

fun test(x: Foo<*>) {
    x.foo().<caret>
}

// EXIST: numberExtension
// EXIST: anyExtension
// ABSENT: intExtension
// ABSENT: unrelatedExtension