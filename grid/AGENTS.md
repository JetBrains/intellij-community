# Grid

Before you change the grid implementation, read [impl/README.md](impl/README.md).

## Structure of UI components

These rules apply to the grid views and their tables, for example the main and the pinned table of [TableResultView](impl/src/run/ui/table/TableResultView.java). For other Swing code, follow the [kotlin-ui-swing-component-architecture](../.agents/skills/swing-ui/kotlin-ui-swing-component-architecture/GUIDE.md) guide.

- Dependencies point one way: the owner, its controllers and helpers, its components, the models. A part does not depend on the concrete type of its owner. A model never holds a view or a table.
- The owner installs the listeners, actions, client properties and popups that connect its parts. A part does not ask its owner to install them.
- A part talks to its owner only through a typed interface, for example [GridTableHost](impl/src/run/ui/table/GridTableHost.kt). The interface carries intents, events and questions, but no getters.
- Sibling parts do not know each other. They share models and talk only to their owner.
- Keep each shared state in one owner, and derive it in the parts. A check that must hold for all siblings goes into the owner, or into each sibling.
- `ResultView` is generic. Its methods and KDoc do not name a part that only one implementation has, such as the pinned table.
- Do not pass a dependency or a state as a lambda, a `Supplier` or a method reference. Push the value, and send an event when it changes. You can still use listeners and platform callbacks, such as `Disposer.register` and `invokeLater`.
- Use `ModelIndex` and `ViewIndex` for the rows and columns of the grid, at boundaries and in events. Convert a raw Swing index at the boundary, and do not unwrap a typed index to wrap it again. Do not send `-1` for a missing index in an event.
- For a new grid event, define a named `fun interface`, for example [ResultViewSelectionListener](impl/src/datagrid/ResultViewSelectionListener.kt). Its method and parameters say what happened. Do not use `Consumer<Boolean>`, `Runnable` or `Function` for it.

## Contracts that the compiler does not check

- In transposed mode, a Swing row is a grid column, and a Swing column is a grid row. A `RawIndexConverter` uses grid axes, so swap the Swing axes before a conversion to model indices and after a conversion to view indices. The grid's converter takes positions in the view's column model, and a `GridTable` converter takes the local indices of that table. Do not write your own converter.
- `TableResultView` keeps its `SelectionModel` and `GridScrollPositionManager` as client properties of `getComponent()`. When you change that component, move both. Without them, `SelectionModelUtil.get` and `GridScrollPositionManager.get` return dummy objects and report no error.
- Driver UI tests find grid components by simple class name, for example `@class='GridTable'`. Before you rename such a class or remove it from the component tree, search the Driver locators for its name.
