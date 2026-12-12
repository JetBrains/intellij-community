// INTENTION_TEXT: "Iterate over 'List<Number>'"
class Box<T>(val items: List<T>)

fun foo(b: Box<out Number>) {
    b.items<caret>
}

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.codeInsight.intentions.IterateExpressionIntention