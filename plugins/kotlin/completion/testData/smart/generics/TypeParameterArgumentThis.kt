interface Foo

fun <T : Foo> consume(item: T) {}

class Other {
    fun Foo.test() {
        consume(<caret>)
    }
}

// EXIST: this
// ABSENT: this@Other
