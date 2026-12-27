// COMPILER_ARGUMENTS: -Xcontext-parameters
class A1
class B1
class C1

context(b: B1) fun useB() {}
context(c: C1) fun useC() {}

fun c1(a: A1, b: B1, c: C1) {
    <caret>context(c = c, b = b, a = a) {
        useB()
        useC()
    }
}
