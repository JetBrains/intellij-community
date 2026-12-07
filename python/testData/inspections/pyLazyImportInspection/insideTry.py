try:
    <error descr="Lazy imports must appear at module level">lazy</error> import os
except ImportError:
    pass
