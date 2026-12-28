interface Foo

class FooImpl : Foo

fun <T : Foo> test(item: T): T {
    return <caret>
}

// EXIST: item
// ABSENT: { itemText: "object : Foo{...}" }
// ABSENT: FooImpl
