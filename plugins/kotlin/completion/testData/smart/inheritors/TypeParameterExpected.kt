interface Foo

class FooImpl : Foo
object FooObject : Foo
class Other

fun <T : Foo> consume(item: T) {}

fun test() {
    consume(<caret>)
}

// EXIST: { itemText: "object : Foo{...}" }
// EXIST: FooImpl
// EXIST: FooObject
// ABSENT: Other
