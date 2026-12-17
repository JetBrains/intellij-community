// ATTACH_LIBRARY_COMPILE_ONLY: shadedElement
// ATTACH_LIBRARY_RUNTIME_ONLY: realElement

// IDEA-388972: evaluating across the shading/relocation boundary on the compiled path.
// Element compiles against shaded.Reference but loads at runtime from real.Reference. See llm-wiki tasks/IDEA-388972.

import com.example.idea388972.Element

private fun callWith(block: () -> Any?): Any? = block()

fun main() {
    val el = Element()
    // indy-free, interpreted by eval4j on de-relocated bytecode:
    // EXPRESSION: el.reference
    // RESULT: instance of com.example.idea388972.real.Reference(id=ID): Lcom/example/idea388972/real/Reference;

    // EXPRESSION: run { el.reference }
    // RESULT: instance of com.example.idea388972.real.Reference(id=ID): Lcom/example/idea388972/real/Reference;

    // non-inline lambda -> invokedynamic -> compiled path on de-relocated bytecode:
    // EXPRESSION: callWith { el.reference }
    // RESULT: instance of com.example.idea388972.real.Reference(id=ID): Lcom/example/idea388972/real/Reference;

    // a field read on the compiled path: the mapping comes from the live field, not from a method:
    // EXPRESSION: callWith { el.ref }
    // RESULT: instance of com.example.idea388972.real.Reference(id=ID): Lcom/example/idea388972/real/Reference;

    //Breakpoint!
    println(el)
}
