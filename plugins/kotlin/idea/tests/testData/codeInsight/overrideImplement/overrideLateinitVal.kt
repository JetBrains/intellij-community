// COMPILER_ARGUMENTS: -XXLanguage:+LateinitVals

open class Parent {
    open lateinit val name: String
}

class Child : Parent() {
    <caret>
}
