from typing import Callable


def foo() -> Callable:
    pass


def bar() -> Callable[..., str]:
    pass


def baz() -> Callable[[int, str], str]:
    pass


cllbl_a = foo()
cllbl_a()
cllbl_a(1)
cllbl_a(1, "2")


cllbl_b = bar()
cllbl_b()
cllbl_b(1)
cllbl_b(1, "2")


cllbl_c = baz()
cllbl_c(<warning descr="These arguments don't match the signature. Argument types: (). Expected: (int, str)">)</warning>
cllbl_c(1<warning descr="These arguments don't match the signature. Argument types: (Literal[1]). Expected: (int, str)">)</warning>
cllbl_c(1, "2")
cllbl_c(1, "2", <warning descr="Unexpected argument">3</warning>)
