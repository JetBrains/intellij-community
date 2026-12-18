// PROBLEM: none

import kotlin.Suppress as MySuppress

@MySuppress("<caret>UNUSED_PARAMETER")
class A {
    fun check(a: String) {
        4
    }
}
