package main

class Foo<T : Number>(val x: T) {
    fun foo(): T = x
}

fun test(x: Foo<in Int>) {
    x.foo().<caret>
}

// EXIST: numberExtension
// ABSENT: intExtension
