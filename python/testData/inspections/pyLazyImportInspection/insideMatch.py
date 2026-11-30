x = 1
match x:
    case 1:
        lazy import os
    case 2:
        try:
            <error descr="lazy imports must appear at module level">lazy</error> import sys
        except ImportError:
            pass
        else:
            <error descr="lazy imports must appear at module level">lazy</error> import json
    case _:
        lazy from os.path import join
