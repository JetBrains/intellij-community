class A:
    pass

assert isinstance(A(), <warning descr="Python versions 2.7, 3.7, 3.8, 3.9 do not allow writing union types as X | Y">(int<caret> | str | (<warning descr="Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'list'">list[str]</warning> | bool | float)) | <warning descr="Python versions 2.7, 3.7, 3.8 do not support parameterizing the builtin 'dict'">dict[str, int]</warning></warning>)