"""The distributions that the rows of `DEV_RUN_CONFIGURATIONS` share. Data only, so a unit test and a test macro can load it."""

def run_distributions(rows):
    """The distributions of `rows`, by name.

    Rows with the same `product`, `additional_modules` and `runtime_module_repository` share one distribution. Its name is
    the shortest name of its rows, and a tie goes to the first name in alphabetical order.

    Args:
        rows: `DEV_RUN_CONFIGURATIONS`, the run configurations of one half by launcher name.

    Returns:
        A dict from the name of a distribution to `struct(product, additional_modules, runtime_module_repository, names)`.
        `names` are the names of its rows in the order of the rows.
    """
    names_by_key = {}
    for name, row in rows.items():
        key = (row.product, tuple(getattr(row, "additional_modules", [])), getattr(row, "runtime_module_repository", False))
        names_by_key.setdefault(key, []).append(name)
    return {
        min([(len(name), name) for name in names])[1]: struct(
            product = product,
            additional_modules = list(additional_modules),
            runtime_module_repository = runtime_module_repository,
            names = names,
        )
        for (product, additional_modules, runtime_module_repository), names in names_by_key.items()
    }

def shared_distributions(rows):
    """The name of the shared distribution of each product of `rows`, by product key.

    It is the distribution of the product with the fewest additional modules. A tie goes to a distribution without a runtime
    module repository, and then to the first name in alphabetical order. IDE Starter selects it for a request with no
    module, and every Starter test of the product runs against it.
    """
    keys = {}
    for name, distribution in run_distributions(rows).items():
        key = (len(distribution.additional_modules), 1 if distribution.runtime_module_repository else 0, name)
        known = keys.get(distribution.product)
        keys[distribution.product] = key if known == None or key < known else known
    return {product: keys[product][2] for product in sorted(keys)}
