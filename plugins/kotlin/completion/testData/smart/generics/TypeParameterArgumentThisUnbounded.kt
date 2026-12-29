fun <T> consume(item: T) {}

class Foo {
    fun test() {
        consume(<caret>)
    }
}

// EXIST: this
