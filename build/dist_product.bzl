"""The functions of a product file, `<product>.bzl` in the `distPackage` of the product.

A product file states the facts of one product in `PRODUCT`, and the plan generator writes it. The functions keep the file
short. They only compute a value from their arguments, so a unit test can call each of them.
"""

load(":component_names.bzl", "PLATFORM_LIB_COMPONENT")
load(":host_platforms.bzl", "HOST_PLATFORMS")

# The key of the entries that every host platform has.
_ALL = "all"

# The key of a JetBrains Client frontend ends with this suffix.
_FRONTEND_SUFFIX = "JetBrainsClient"

def product_mode(product):
    """The product mode of `product`, the value of `@community//build:dist_stamp_class` for its plugin components.

    A component keeps the mode only when its descriptor refuses modules for it. The plan generator checks this rule against
    `ProductProperties` of each product.
    """
    return "frontend" if product.endswith(_FRONTEND_SUFFIX) else "monolith"

def file(source, path, executable = False):
    """One file that the `platform_assets` component places at `path`."""
    return struct(source = source, path = path, executable = executable)

def archive(repository, directory, includes, executables = [], allow_empty = False):
    """The files of the unpacked archive `repository` that the `platform_assets` component places below `directory`."""
    fields = {"repository": repository, "directory": directory, "includes": includes, "executables": executables}
    if allow_empty:
        fields["allow_empty"] = True
    return struct(**fields)

def _merge_platforms(base, add, remove, key):
    result = {}
    for platform in HOST_PLATFORMS:
        removed = remove.get(_ALL, []) + remove.get(platform, [])
        items = [item for item in base.get(platform, []) if key(item) not in removed] + add.get(_ALL, []) + add.get(platform, [])
        if items:
            result[platform] = items
    return result

def platform_files(base = {}, add = {}, remove = {}):
    """The files of each host platform: `base` without the paths of `remove`, then the files of `add`.

    Args:
        base: The result of another call.
        add: The files by host platform. The key `all` stands for every host platform.
        remove: The paths by host platform or `all`.
    """
    return _merge_platforms(base, add, remove, lambda item: item.path)

def platform_archives(base = {}, add = {}, remove = {}):
    """The archives of each host platform, as `platform_files`. `remove` names the repositories."""
    return _merge_platforms(base, add, remove, lambda item: item.repository)

def merged(base, add = {}, remove = []):
    """The dict `base` without the keys of `remove` and with the entries of `add`."""
    return {key: value for key, value in base.items() if key not in remove} | add

def payload(packed_content_module_jars = [], core_classpath = [], module_system_loaded = None, **fields):
    """The platform `lib/` payload of a product, an entry of `component_inputs`.

    Args:
        packed_content_module_jars: The packing targets that no module set of the payload covers.
        core_classpath: The labels of `packed_content_module_jars` on the core classpath. The module system loads the others.
        module_system_loaded: The labels that the module system loads, when `core_classpath` cannot state them.
        **fields: The other fields of the payload.
    """
    if packed_content_module_jars:
        fields["packed_content_module_jars"] = packed_content_module_jars
        if module_system_loaded == None:
            module_system_loaded = [jar for jar in packed_content_module_jars if jar not in core_classpath]
    if module_system_loaded != None:
        fields["module_system_loaded"] = module_system_loaded
    return struct(**fields)

def _fields(value):
    if type(value) == "dict":
        return dict(value)
    return {name: getattr(value, name) for name in dir(value) if name not in ["to_json", "to_proto"]}

def with_fields(value, **fields):
    """The struct `value` with `fields` in place of the fields of the same names."""
    return struct(**(_fields(value) | fields))

def product_variant(base, values = [], removed = []):
    """The facts of a product that differs from `base` in some values.

    Args:
        base: The `PRODUCT` of another product file.
        values: Pairs of a path and a value. A path is a list of field names and dict keys from the root of `PRODUCT`.
        removed: The paths that the product does not have.
    """
    for path, value in [(path, struct(value = value)) for path, value in values] + [(path, None) for path in removed]:
        # Starlark has no recursion, so one pass collects the parents and another one rebuilds them from the leaf.
        parents = [base]
        for name in path[:-1]:
            parent = parents[-1]
            parents.append(parent[name] if type(parent) == "dict" else getattr(parent, name))
        for index in range(len(path) - 1, -1, -1):
            fields = _fields(parents[index])
            if value == None:
                fields.pop(path[index])
            else:
                fields[path[index]] = value.value
            value = struct(value = fields if type(parents[index]) == "dict" else struct(**fields))
        base = value.value
    return base

def library(key, only = None, without = []):
    """One row of a library table: a library and the installer products that have it. The default is every installer product."""
    return struct(key = key, only = only, without = without)

def product_libraries(rows, product):
    """The keys of the `library` rows that `product` has, in the order of the rows."""
    return [row.key for row in rows if (product in row.only if row.only != None else product not in row.without)]

def application_info_lines(infos, root):
    """The application info sources of each product as text, for a test that runs outside Starlark.

    A line holds the product, the source, the host and the replacements, with a tab between two values.

    Args:
        infos: The `DIST_APPLICATION_INFOS` of one half.
        root: The directory of the half, relative to the root of the monorepo.
    """

    def path(label):
        prefix = "community/" if label.startswith("@community//") else root
        return prefix + label.removeprefix("@community").removeprefix("//").replace(":", "/")

    return [
        "\t".join([product, path(info.source), path(info.host) if hasattr(info, "host") else ""] + getattr(info, "replacements", []))
        for product, info in infos.items()
    ]

def component_inputs(facts, products):
    """The payloads of a product, an entry of `DIST_COMPONENT_INPUTS`.

    The content of the product gives the module sets and the jars of the additional modules of the `platform_lib` payload.
    The module system loads such a jar unless the loading rule of the module is `embedded`. The payload in `facts` states
    only what the content does not give.

    Args:
        facts: The `PRODUCT` of the product. `content_of` names the product whose content it has.
        products: The `PRODUCT` of each product by product key.
    """
    content = products[facts.content_of].content if hasattr(facts, "content_of") else getattr(facts, "content", None)
    if content == None:
        return facts.component_inputs
    stated = facts.component_inputs[PLATFORM_LIB_COMPONENT]
    jars = getattr(content, "content_module_jars", {})
    loading = getattr(content, "content_module_loading", {})
    packed = {}
    for module, label in getattr(content, "content_modules", {}).items():
        jar = jars[module] if module in jars else label
        if jar != None:
            packed[jar] = loading.get(module) != "embedded"
    return facts.component_inputs | {PLATFORM_LIB_COMPONENT: with_fields(
        stated,
        module_sets = getattr(stated, "module_sets", getattr(content, "module_sets", [])),
        packed_content_module_jars = getattr(stated, "packed_content_module_jars", []) + list(packed),
        module_system_loaded = getattr(stated, "module_system_loaded", []) + [jar for jar, loaded in packed.items() if loaded],
    )}
