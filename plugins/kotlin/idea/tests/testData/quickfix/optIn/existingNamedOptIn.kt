// "Opt in for 'MyApi' on 'useBoth'" "true"
// K2_ERROR: OPT_IN_USAGE_ERROR
// KTIJ-41578: the existing @OptIn has a named argument, so the fix adds the marker to its array

@RequiresOptIn
annotation class MyApi

@MyApi
fun myApiCall(): Int = 1

@OptIn(markerClass = [ExperimentalStdlibApi::class])
fun useBoth(): String = 255.toHexString() + <caret>myApiCall()

// FUS_QUICKFIX_NAME: org.jetbrains.kotlin.idea.quickfix.OptInFixes$ModifyOptInAnnotationFix
