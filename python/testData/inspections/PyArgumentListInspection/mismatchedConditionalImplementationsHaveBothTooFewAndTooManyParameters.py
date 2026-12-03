if undefined:
    def f(x):
        pass
else:
    def f(x, y, z):
        pass

f<warning descr="No signature of 'f' matches the arguments. Argument types: (Literal[1], Literal[2]). Expected one of: (x), (x, y, z)">(1, 2)</warning>