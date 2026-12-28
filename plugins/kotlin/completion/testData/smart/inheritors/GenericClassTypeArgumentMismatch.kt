interface Parent<T> {
    fun foo(): T
}

abstract class Bar

class FooX : Bar()
class FooY : Bar()

open class FooXSub : Parent<FooX> {
    override fun foo() = FooX()
}

open class FooYSub : Parent<FooY> {
    override fun foo() = FooY()
}

open class AnySub : Parent<Any> {
    override fun foo() = Any()
}

fun test(a: Parent<Any>) {}

fun abc() {
    val x = FooXSub()
    val y = FooYSub()
    val any = AnySub()
    test(<caret>)
}

// EXIST: any
// EXIST: { itemText: "AnySub" }
// EXIST: { itemText: "object : AnySub(){...}" }
// ABSENT: x
// ABSENT: y
// ABSENT: { itemText: "FooXSub" }
// ABSENT: { itemText: "FooYSub" }
// ABSENT: { itemText: "object : FooXSub(){...}" }
// ABSENT: { itemText: "object : FooYSub(){...}" }
