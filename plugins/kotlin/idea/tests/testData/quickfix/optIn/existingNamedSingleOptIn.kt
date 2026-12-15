// "Opt in for 'MyApi' on 'useBoth'" "true"
// K2_ERROR: ARGUMENT_TYPE_MISMATCH
// K2_ERROR: ASSIGNING_SINGLE_ELEMENT_TO_VARARG_IN_NAMED_FORM_ANNOTATION_ERROR
// K2_ERROR: OPT_IN_USAGE_ERROR
// KTIJ-41578: the named argument has a single class literal, so the fix makes it an array

@RequiresOptIn
annotation class MyApi

@MyApi
fun myApiCall(): Int = 1

@OptIn(markerClass = ExperimentalStdlibApi::class)
fun useBoth(): String = 255.toHexString() + <caret>myApiCall()

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.OptInFixes$ModifyOptInAnnotationFix
