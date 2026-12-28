interface I<T>

class StringImpl : I<String>
class IntImpl : I<Int>
class GenericImpl<E> : I<E>

fun <T : I<String>> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// EXIST: { itemText: "object : I<String>{...}" }
// EXIST: StringImpl
// EXIST: GenericImpl
// ABSENT: IntImpl
