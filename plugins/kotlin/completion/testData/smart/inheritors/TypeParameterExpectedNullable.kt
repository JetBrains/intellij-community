interface Foo

class FooImpl : Foo

fun <T : Foo> consume(item: T?) {}

fun test() {
    consume(<caret>)
}

// EXIST: { itemText: "object : Foo{...}" }
// EXIST: FooImpl
