"""
Data breakpoints: the debugger stops when the value of a watched variable changes.

The check compares the identity of the value and a shallow snapshot of its direct contents. The direct contents are
the items of a list, dict, set or bytearray, and the __dict__ and __slots__ values of an object. A change inside a
nested item does not stop. An in-place change of an object without __dict__ and __slots__, such as a NumPy array,
does not stop either. A container of more than SNAPSHOT_LIMIT items is compared only by its identity and its length.

The tracers call check_data_breakpoints at each line and return event of each traced frame while a data breakpoint
exists. A watch of a local variable ends at the return of its frame. A watch in a generator frame lives until the
client removes it. A data breakpoint lives in one debug session, so its dataId means nothing in the next one.

Each snapshot comes from the suspended thread or from a traced thread, so that the reader thread runs no user code.
A change that the user makes in a pause, such as a Set Value or an evaluation, updates the snapshots, see keep_user_changes.
"""

import ast
import os
import threading

from _pydev_bundle import pydev_log
import pydevd_file_utils
from _pydevd_bundle.pydevd_comm_constants import CMD_SET_DATA_BREAK
from _pydevd_bundle.pydevd_constants import get_thread_id, RETURN_VALUES_DICT

SNAPSHOT_LIMIT = 10000

_MAX_REPR = 100

_GENERATOR_FLAGS = 0x20 | 0x80 | 0x200  # CO_GENERATOR | CO_COROUTINE | CO_ASYNC_GENERATOR

_SCALARS = frozenset({int, float, complex, str, bytes, bool, type(None)})

_IMMUTABLE = (tuple, frozenset, range)

_CONTAINERS = (list, dict, set, bytearray)

_MISSING = object()

_ENDED_MESSAGE = "The frame of the variable ended."

_NO_CHANGE = (None, None, None)

_DATA_ID_PREFIX = "data:"

_guard = threading.local()

# the ident of the thread of the last check, see check_data_breakpoints
_last_check = [None]


_GLOBALS_CALL = "globals()"


def global_evaluate_name(name):
    """The evaluate name of the global `name` in a frame where a local variable hides it."""
    return "%s[%r]" % (_GLOBALS_CALL, name)


def _parse_path(evaluate_name):
    """
    Returns the access path of a plain expression, as a list of ("name" | "global" | "attr" | "item", key), or None.
    Only names, attributes and subscripts with a constant int or str index are plain.
    The root `globals()["name"]` is the global `name`, see global_evaluate_name.
    """
    try:
        node = ast.parse(evaluate_name, mode="eval").body
    except SyntaxError:
        return None
    path = []
    while True:
        if isinstance(node, ast.Name):
            path.append(("name", node.id))
            break
        if _is_globals_call(getattr(node, "value", None)) and isinstance(node, ast.Subscript):
            key = _constant_index(node.slice)
            if type(key) is not str:
                return None
            path.append(("global", key))
            break
        if isinstance(node, ast.Attribute):
            path.append(("attr", node.attr))
            node = node.value
        elif isinstance(node, ast.Subscript):
            key = _constant_index(node.slice)
            if key is _MISSING:
                return None
            path.append(("item", key))
            node = node.value
        else:
            return None
    path.reverse()
    return path


def _is_globals_call(node):
    return (
        isinstance(node, ast.Call)
        and isinstance(node.func, ast.Name)
        and node.func.id == "globals"
        and not node.args
        and not node.keywords
    )


def _constant_index(node):
    if hasattr(ast, "Index") and isinstance(node, ast.Index):  # Python 3.8
        node = node.value
    negative = False
    if isinstance(node, ast.UnaryOp) and isinstance(node.op, ast.USub):
        negative = True
        node = node.operand
    if not isinstance(node, ast.Constant):
        return _MISSING
    value = node.value
    if type(value) is int:
        return -value if negative else value
    if type(value) is str and not negative:
        return value
    return _MISSING


def _slot_names(cls):
    names = []
    for klass in cls.__mro__:
        slots = klass.__dict__.get("__slots__", ())
        if isinstance(slots, str):
            slots = (slots,)
        for name in slots:
            if name not in ("__dict__", "__weakref__"):
                names.append(name)
    return tuple(names)


def _same(value):
    return value


def _copy_container(value):
    if isinstance(value, list):
        return list(value)
    if isinstance(value, dict):
        return dict(value)
    if isinstance(value, set):
        return set(value)
    return bytes(value)


def _snapshot(value):
    """
    Returns (value, view, contents, is_scalar). A check compares view(value) with contents.
    The plan of the view is fixed here, so that a check is one identity test and one comparison.
    A view gives the live contents, so a check copies nothing. Only the snapshot copies them.
    """
    value_type = type(value)
    if value_type in _SCALARS:
        return value, None, None, True
    if value is _MISSING or isinstance(value, _IMMUTABLE):
        return value, None, None, False
    if isinstance(value, _CONTAINERS):
        if len(value) > SNAPSHOT_LIMIT:
            return value, len, len(value), False
        return value, _same, _copy_container(value), False
    try:
        has_dict = isinstance(object.__getattribute__(value, "__dict__"), dict)
    except Exception:
        has_dict = False
    names = _slot_names(value_type)
    if has_dict and not names:

        def view(obj):
            return object.__getattribute__(obj, "__dict__")

        copy = dict

    elif names:

        def view(obj):
            slots = tuple([getattr(obj, name, _MISSING) for name in names])
            return (object.__getattribute__(obj, "__dict__"), slots) if has_dict else slots

        def copy(contents):
            return (dict(contents[0]), contents[1]) if has_dict else contents

    else:
        return value, None, None, False
    try:
        return value, view, copy(view(value)), False
    except Exception:
        return value, None, None, False


def _changed(state, value):
    previous, view, contents, is_scalar = state
    if value is not previous:
        if is_scalar and type(value) is type(previous):
            return not (value == previous)
        return True
    if view is None:
        return False
    try:
        return not (contents == view(value))
    except Exception:
        return True


def _short_repr(value):
    if value is _MISSING:
        return "<not defined>"
    try:
        text = repr(value)
    except Exception:
        return "<repr failed>"
    return text if len(text) <= _MAX_REPR else text[: _MAX_REPR - 3] + "..."


def _change_values(state, value):
    """The old and the new text of a change: the values, or the contents of a mutated value."""
    previous, view, contents, _is_scalar = state
    if value is not previous or view is None:
        return _short_repr(previous), _short_repr(value)
    if view is len:
        return "size %s" % (contents,), "size %s" % (len(value),)
    try:
        return _short_repr(contents), _short_repr(view(value))
    except Exception:
        return "<repr failed>", "<repr failed>"


def _type_name(value):
    return None if value is _MISSING else type(value).__name__


class _Target(object):
    """A watched path. A local path holds its frame, a global path holds the globals of its module."""

    def __init__(self, evaluate_name, path, frame, globals_dict):
        self.evaluate_name = evaluate_name
        self.path = path
        self.frame = frame
        self.globals_dict = globals_dict
        # the generation of the last dataBreakpointInfo request of the target, see DataBreakpoints.set_watches
        self.generation = 0
        # True after the return or the unwind of the frame of a local path
        self.ended = False
        # the snapshot that a new watch of the target starts from, see data_breakpoint_info_for_expression
        self.state = None

    @property
    def target(self):
        """The target itself, so that a target and a watch both have `target` and `state`."""
        return self

    def key(self):
        """Two targets with the same key watch the same data."""
        return self.path_key, id(self.frame) if self.frame is not None else id(self.globals_dict)

    @property
    def path_key(self):
        """The path without the kind of its root, so that `x` and `globals()["x"]` of a global target are the same path."""
        return tuple([self.path[0][1]] + self.path[1:])

    def resolve(self):
        kind, name = self.path[0]
        try:
            scope = self.frame.f_locals if self.frame is not None else self.globals_dict
            value = scope[name]
            for kind, key in self.path[1:]:
                value = getattr(value, key) if kind == "attr" else value[key]
            return value
        except Exception:
            return _MISSING


class _Watch(object):
    """
    One data breakpoint. A setDataBreakpoints request keeps the watch of an unchanged breakpoint,
    so that its id and its snapshot stay.
    """

    def __init__(self, breakpoint_id, target):
        self.breakpoint_id = breakpoint_id
        self.target = target
        self.state = target.state
        # the details of the last change, see get_data_breakpoint_hits
        self.last_hit = None


class DataBreakpoints(object):
    """The data breakpoints of one debugger. Each method runs under the main lock of the debugger."""

    def __init__(self):
        self._lock = threading.Lock()
        # orders the update of the snapshot of a watch between the traced threads, see _take_change
        self.snapshot_lock = threading.Lock()
        self._next_data_id = 0
        self._generation = 0
        self._targets = {}
        self.watches = ()
        self.hits = {}

    def add_target(self, target):
        """
        Returns (data_id, target) for the path of `target`.
        The same path in the same frame or module keeps its dataId and its known target.
        """
        key = target.key()
        with self._lock:
            for known_id, known in self._targets.items():
                if known.key() == key and not known.ended:
                    known.generation = self._generation
                    return known_id, known
            self._next_data_id += 1
            data_id = "%s%d" % (_DATA_ID_PREFIX, self._next_data_id)
            target.generation = self._generation
            self._targets[data_id] = target
            return data_id, target

    def get_target(self, data_id):
        """The target of `data_id`, or None when the dataId is unknown or its target went away."""
        with self._lock:
            return self._targets.get(data_id)

    def snapshot_holders(self):
        """The watches and the targets that are not ended. Each one has a `state` and a `target`."""
        with self._lock:
            holders = [watch for watch in self.watches if not watch.target.ended]
            holders.extend(target for target in self._targets.values() if not target.ended)
            return holders

    def set_watches(self, py_db, watches):
        """
        Sets the watches and the has_data_breakpoints flag of `py_db` together, see end_watches.
        A target that no breakpoint uses can keep a frame alive, so it goes away.
        A target of a dataBreakpointInfo request since the previous call stays, because its setDataBreakpoints request can come next.
        """
        with self._lock:
            self.watches = tuple(watches)
            py_db.has_data_breakpoints = bool(watches)
            self._generation += 1
            used = set(id(watch.target) for watch in watches)
            self._targets = dict(
                (key, target)
                for key, target in self._targets.items()
                if id(target) in used or target.generation >= self._generation - 1
            )

    def end_watches(self, py_db, watches):
        """
        Clears the has_data_breakpoints flag of `py_db` when all of `watches` ended and they are still the current watches.
        Returns True when it clears the flag. A new set of watches from the reader thread keeps the flag.
        """
        with self._lock:
            if self.watches is not watches or not all(watch.target.ended for watch in watches):
                return False
            py_db.has_data_breakpoints = False
            return True


def get_data_breakpoints(py_db):
    data_breakpoints = getattr(py_db, "data_breakpoints", None)
    if data_breakpoints is None:
        data_breakpoints = py_db.data_breakpoints = DataBreakpoints()
    return data_breakpoints


def data_breakpoint_info(py_db, variable, name, scope):
    """
    Returns (data_id, description) for the child `name` of the suspended `variable`.
    The data_id is None when the child cannot be watched.
    """
    child = variable.get_child_variable_named(name, scope=scope)
    if child is None:
        return None, "The variable %s is not found." % (name,)
    if getattr(child, "_is_return_value", False):
        return None, "A return value cannot be watched."
    if child.frame is None:
        return None, "The value of %s has no frame, so it cannot be watched." % (name,)
    return data_breakpoint_info_for_expression(py_db, child.frame, child.evaluate_name, scope is not None and scope.scope == "globals")


def data_breakpoint_info_for_expression(py_db, frame, evaluate_name, in_globals=False):
    """
    Returns (data_id, description) for the expression path `evaluate_name` in `frame`.
    The data_id is None when the expression is not a plain path.
    """
    path = _parse_path(evaluate_name) if evaluate_name else None
    if not path:
        return None, "The value %s has no simple expression path, so it cannot be watched." % (evaluate_name,)
    root = path[0][1]
    if root == RETURN_VALUES_DICT:
        return None, "A return value cannot be watched."

    _remember_suspended_line(py_db)
    is_global = in_globals or path[0][0] == "global" or frame.f_locals is frame.f_globals or root not in frame.f_locals
    if is_global:
        target = _Target(evaluate_name, path, None, frame.f_globals)
    else:
        target = _Target(evaluate_name, path, frame, None)
    data_id, target = get_data_breakpoints(py_db).add_target(target)
    value = target.resolve()
    # this runs in the suspended thread, so the snapshot of a new watch runs no user code in the reader thread
    target.state = _snapshot(value)
    return data_id, evaluate_name


def _remember_suspended_line(py_db):
    """
    Runs in the suspended thread. Its top frame runs the current line after the resume, so a change there names this line.
    The tracers do not remember the line of a stop that came before the first data breakpoint.
    """
    frames_list = py_db.suspended_frames_manager.get_frames_list(get_thread_id(threading.current_thread()))
    top_frame = next(iter(frames_list), None) if frames_list is not None else None
    if top_frame is not None:
        _guard.location = (top_frame.f_code.co_filename, top_frame.f_lineno)
        _last_check[0] = threading.get_ident()


def set_data_breakpoints(py_db, breakpoints, next_breakpoint_id):
    """
    Replaces all data breakpoints. Returns one (breakpoint_id, verified, message) for each input, in order.
    A breakpoint with the same dataId as before keeps its watch.
    A data breakpoint has no condition and no hit condition, so a breakpoint with one is not verified.
    The function runs in the reader thread, so it runs no user code.
    """
    data_breakpoints = get_data_breakpoints(py_db)
    old_watches = data_breakpoints.watches
    reusable = list(old_watches)
    watches = []
    results = []
    for bp in breakpoints:
        access_type = bp.get("accessType")
        target = data_breakpoints.get_target(bp.get("dataId"))
        if access_type not in (None, "write"):
            results.append((next_breakpoint_id(), False, "Only a stop on a change of the value is supported."))
        elif bp.get("condition") or bp.get("hitCondition"):
            results.append((next_breakpoint_id(), False, "A data breakpoint does not support a condition or a hit count."))
        elif target is None:
            results.append((next_breakpoint_id(), False, "The data breakpoint is no longer available."))
        elif target.ended:
            results.append((next_breakpoint_id(), False, _ENDED_MESSAGE))
        else:
            watch = _take_watch(reusable, target)
            if watch is None:
                watch = _Watch(next_breakpoint_id(), target)
            watches.append(watch)
            results.append((watch.breakpoint_id, True, None))

    data_breakpoints.set_watches(py_db, watches)
    py_db.on_breakpoints_changed(removed=not watches)
    if set(map(id, watches)) != set(map(id, old_watches)):
        # the hasDataBreakpoint attribute of a fetched variable is stale now
        _send_variables_invalidated(py_db)
    return results


def _take_watch(watches, target):
    """Removes from `watches` and returns the watch of `target`, or returns None."""
    for i, watch in enumerate(watches):
        if watch.target is target:
            del watches[i]
            return watch
    return None


def _send_variables_invalidated(py_db):
    from _pydevd_bundle._debug_adapter.pydevd_schema import InvalidatedEvent, InvalidatedEventBody
    from _pydevd_bundle.pydevd_net_command import NetCommand

    event = InvalidatedEvent(InvalidatedEventBody(areas=["variables"]))
    py_db.writer.add_command(NetCommand(0, 0, event, is_json=True))


def pop_data_breakpoint_hit(py_db, thread_id, stop_reason):
    """Returns (hitBreakpointIds, text) of the stop of the thread, or (None, None)."""
    if stop_reason != "data breakpoint":
        return None, None
    data_breakpoints = getattr(py_db, "data_breakpoints", None)
    if data_breakpoints is None:
        return None, None
    return data_breakpoints.hits.pop(thread_id, (None, None))


def _send_watch_ended(py_db, breakpoint_id):
    """
    Sends the JetBrains extension event 'pydevdDataBreakpointEnded'. Its body is {"breakpointId": int}.
    The client knows a standard 'breakpoint' event only for a source or a function breakpoint.
    """
    from _pydevd_bundle.pydevd_net_command import NetCommand

    event = {
        "type": "event",
        "event": "pydevdDataBreakpointEnded",
        "body": {"breakpointId": breakpoint_id},
    }
    py_db.writer.add_command(NetCommand(0, 0, event, is_json=True))


def check_data_breakpoints(py_db, frame, thread, is_return):
    """
    Checks each watch. On a change, it suspends the thread with CMD_SET_DATA_BREAK.
    At the return or the unwind of the frame of a local watch, the watch ends and the client gets an event.
    When no watch is left, the tracers stop the check.

    The thread that finds a change is not always the thread that made it, and the check cannot tell them apart.
    When another thread ran a traced line since the previous check of this thread, the hit has no location.
    """
    if getattr(_guard, "active", False):
        # user code that the check calls, such as __eq__, must not check again
        return
    _guard.active = True
    ident = threading.get_ident()
    try:
        data_breakpoints = py_db.data_breakpoints
        if _last_check[0] == ident:
            # the change happened in the line of the previous event of this thread
            changed_at = getattr(_guard, "location", None) or (frame.f_code.co_filename, frame.f_lineno)
        else:
            changed_at = (None, None)
        hit_ids = []
        texts = []
        ended_targets = {}
        watches = data_breakpoints.watches
        for watch in watches:
            target = watch.target
            if target.ended:
                continue
            value = target.resolve()
            old_text, new_text, old_type = _take_change(data_breakpoints, watch, value)
            if old_text is not None:
                hit_ids.append(watch.breakpoint_id)
                texts.append("%s: %s -> %s" % (target.evaluate_name, old_text, new_text))
                watch.last_hit = {
                    "breakpointId": watch.breakpoint_id,
                    "name": target.evaluate_name,
                    "oldValue": old_text,
                    "oldType": old_type,
                    "newValue": new_text,
                    "newType": _type_name(value),
                    "path": changed_at[0],
                    "line": changed_at[1],
                }
            if is_return and target.frame is frame and not (frame.f_code.co_flags & _GENERATOR_FLAGS):
                ended_targets[id(target)] = target

        if ended_targets:
            for target in ended_targets.values():
                target.ended = True
                target.frame = None
            for watch in watches:
                if id(watch.target) in ended_targets:
                    _send_watch_ended(py_db, watch.breakpoint_id)
            if data_breakpoints.end_watches(py_db, watches):
                py_db.on_breakpoints_changed(removed=True)

        if hit_ids:
            data_breakpoints.hits[get_thread_id(thread)] = (hit_ids, "\n".join(texts))
            py_db.set_suspend(thread, CMD_SET_DATA_BREAK, suspend_other_threads=py_db.multi_threads_single_notification)
    except Exception:
        pydev_log.exception("Error while checking the data breakpoints.")
    finally:
        _guard.location = _next_location(frame, is_return)
        _last_check[0] = ident
        _guard.active = False


def _take_change(data_breakpoints, watch, value):
    """
    Returns (old text, new text, old type) when `value` changed since the snapshot of `watch`.
    Otherwise all three are None.
    The comparison runs user code, so it runs without the lock.
    When another thread replaced the snapshot in the meantime, that thread reports the change, and this one reports none.
    """
    state = watch.state
    if not _changed(state, value):
        return _NO_CHANGE
    old_text, new_text = _change_values(state, value)
    new_state = _snapshot(value)
    with data_breakpoints.snapshot_lock:
        if watch.state is not state:
            return _NO_CHANGE
        watch.state = new_state
    return old_text, new_text, _type_name(state[0])


def _next_location(frame, is_return):
    """The line that runs until the next event: the line of a line event, or the calling line of a return event."""
    if is_return:
        frame = frame.f_back
        if frame is None:
            return None
    return frame.f_code.co_filename, frame.f_lineno


def has_data_breakpoint(py_db, frame, evaluate_name):
    """Tells if a data breakpoint watches the expression path `evaluate_name` in `frame`."""
    if not py_db.has_data_breakpoints or frame is None or not evaluate_name:
        return False
    path = None
    for watch in py_db.data_breakpoints.watches:
        target = watch.target
        if target.ended:
            continue
        if target.evaluate_name == evaluate_name:
            kind, root = target.path[0]
        else:
            # a global target has two spellings: `x` and `globals()["x"]`
            if target.frame is not None:
                continue
            if not (evaluate_name.startswith(_GLOBALS_CALL) or evaluate_name.startswith(target.path[0][1])):
                # a variable with another root name cannot match, so it needs no parse
                continue
            if path is None:
                path = _parse_path(evaluate_name) or ()
            if not path or tuple([path[0][1]] + path[1:]) != target.path_key:
                continue
            kind, root = path[0]
        if target.frame is frame:
            return True
        if target.frame is None and target.globals_dict is frame.f_globals:
            if kind == "global" or frame.f_locals is frame.f_globals or root not in frame.f_locals:
                return True
    return False


def get_data_breakpoint_hits(py_db, breakpoint_ids):
    """Returns the details of the last change of each data breakpoint in `breakpoint_ids`."""
    data_breakpoints = getattr(py_db, "data_breakpoints", None)
    if data_breakpoints is None:
        return []
    wanted = set(breakpoint_ids)
    hits = []
    for watch in data_breakpoints.watches:
        if watch.breakpoint_id in wanted and watch.last_hit is not None:
            hit = dict(watch.last_hit)
            if hit["path"] is not None:
                # The client knows the file by its client path, as in the stackTrace response.
                abs_path = pydevd_file_utils.get_abs_path_real_path_and_base_from_file(hit["path"])[0]
                path, hit["line"], _changed = py_db.source_mapping.map_to_client(abs_path, hit["line"])
                hit["path"] = pydevd_file_utils.map_file_to_client(path)[0]
            hits.append(hit)
    return hits


def keep_user_changes(method):
    """
    Wraps an internal command that can change a watched value, such as an evaluation or a Set Value.
    A change that the command makes updates the snapshot, so that the next check does not report it as a hit.
    A change of the program before the command still stops, so the command keeps the snapshot of that holder.
    """

    def run(py_db, *args, **kwargs):
        data_breakpoints = getattr(py_db, "data_breakpoints", None)
        if data_breakpoints is None:
            return method(py_db, *args, **kwargs)
        # a comparison with the current snapshot copies nothing
        unchanged = _guarded(
            lambda: [
                holder
                for holder in data_breakpoints.snapshot_holders()
                if holder.state is not None and not _changed(holder.state, holder.target.resolve())
            ]
        )
        try:
            return method(py_db, *args, **kwargs)
        finally:
            _guarded(lambda: _accept_changes(unchanged))

    return run


def _accept_changes(holders):
    for holder in holders:
        value = holder.target.resolve()
        if _changed(holder.state, value):
            holder.state = _snapshot(value)


def add_breakpoint_to_data_stop(py_db, thread, breakpoint_id):
    """Adds the hit of a line breakpoint to the data breakpoint stop of the thread, so that the client reports both."""
    data_breakpoints = py_db.data_breakpoints
    thread_id = get_thread_id(thread)
    hit_ids, text = data_breakpoints.hits.get(thread_id, (None, None))
    if hit_ids is not None and breakpoint_id not in hit_ids:
        data_breakpoints.hits[thread_id] = (hit_ids + [breakpoint_id], text)


def handle_line_breakpoint_in_data_stop(py_db, thread, info, bp, frame):
    """
    Handles a line breakpoint on the line of a data breakpoint stop, as the settrace tracer does.
    The log expression, the condition and the hit count of the line breakpoint apply, and a logpoint logs.
    The thread is already suspended, so a hit only goes to the stop, see add_breakpoint_to_data_stop.
    """
    if bp.expression is not None:
        py_db.handle_breakpoint_expression(bp, info, frame)
    if bp.has_condition and not py_db.handle_breakpoint_condition(info, bp, frame):
        return
    if bp.is_logpoint:
        if info.pydev_message:
            py_db.writer.add_command(py_db.cmd_factory.make_io_message(info.pydev_message + os.linesep, "1"))
        return
    add_breakpoint_to_data_stop(py_db, thread, bp.breakpoint_id)


def _guarded(function):
    """Runs `function` so that the user code it calls does not run check_data_breakpoints."""
    active = getattr(_guard, "active", False)
    _guard.active = True
    try:
        return function()
    except Exception:
        pydev_log.exception("Error while updating the data breakpoint snapshots.")
        return []
    finally:
        _guard.active = active
