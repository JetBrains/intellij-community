// "Make 'a' 'private'" "false"
data class A(<caret>internal val a: String = "") {
    fun foo() {
        a
    }
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.AddModifierFix