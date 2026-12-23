class Outer {
    inner class Middle {
        inner class Inner {
            fun bar() {
                foo(<caret>)
            }
        }
    }
}

fun foo(p: Outer) {}
fun foo(p: Outer.Middle.Inner) {}

// EXIST: this
// EXIST: this@Outer
// ABSENT: this@Middle
