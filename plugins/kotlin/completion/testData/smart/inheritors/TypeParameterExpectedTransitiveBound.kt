interface Foo

class FooImpl : Foo

fun <S : Foo, T : S> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// EXIST: { itemText: "object : Foo{...}" }
// EXIST: FooImpl
