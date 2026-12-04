Functions to see which processes lock files on Windows.
See `api.kt`.

To delete a directory in a test, use `deleteCheckLocking(dir)`. Do not put an OS check around it, such as
`SystemInfo.isWindows` or `OS.CURRENT`, and do not add a `deleteRecursively()` after it. The function reads the Eel
machine of the directory: on Windows it stops the Python, pip and conda processes that lock a file, and on other
machines (Linux, WSL, Docker) it deletes the directory recursively.
