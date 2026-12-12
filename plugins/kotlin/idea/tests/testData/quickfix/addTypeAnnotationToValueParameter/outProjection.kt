// "Add type 'List<Number>' to parameter 'items'" "true"
// K2_ERROR: SYNTAX
// K2_ERROR: VALUE_PARAMETER_WITHOUT_EXPLICIT_TYPE

class Box<T>(val items: List<T>)

class Foo(val box: Box<out Number>, val items = box.items<caret>)
// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.k2.codeinsight.fixes.AddTypeAnnotationToValueParameterFixFactory$AddTypeAnnotationToValueParameterFix
