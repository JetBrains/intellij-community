// WITH_DEFAULT_VALUE: false

open class Base<T> {
    open fun f(x: T) {
        val p = <selection>listOf(x)</selection>
    }
}

class Child : Base<String>() {
    override fun f(x: String) {}
}

class GenericChild<U> : Base<U>() {
    override fun f(x: U) {}
}