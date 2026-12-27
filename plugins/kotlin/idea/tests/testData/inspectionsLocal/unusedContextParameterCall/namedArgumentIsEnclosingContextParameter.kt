// COMPILER_ARGUMENTS: -Xcontext-parameters
class A1
class B1

context(a: A1) fun useA() {}
context(b: B1) fun useB() {}

context(a: A1)
fun g(b: B1) {
    <caret>context(b = b, a = a) {
        useA()
        useB()
    }
}
