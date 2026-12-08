package test

class Box<T>

operator fun <T> Box<T>.invoke(t: T) {
}

fun main() {
    val box = Box<String>()
    box(<caret>)
}
