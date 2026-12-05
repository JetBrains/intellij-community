// "Add initializer" "true"
// K2_ERROR: MUST_BE_INITIALIZED
class Foo {
    constructor()
    constructor(x: Int)
    <caret>var x: String
        set(value) {}

    init {
        x = ""
    }
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.InitializePropertyQuickFixFactories$InitializePropertyModCommandAction