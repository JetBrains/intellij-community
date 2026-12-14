//! The test plugin that drives the lane IDE: the bridge of Air, or the plugin that the runtime descriptor names in
//! `ide.bridgePlugin`.
//!
//! A lane process reads one descriptor, so the plugin is set once, by [`install`], before the process installs a
//! plugin or sends a request. A process that installs none drives the bridge of Air.

use std::sync::OnceLock;

use avl_wire::runtime::BridgePlugin;

use super::ide::REQUIRED_CONTEXT_PLUGINS;
use super::readiness::REQUEST_PACKAGE;
use super::reload::BRIDGE_PLUGIN_ID;

static INSTALLED: OnceLock<BridgePlugin> = OnceLock::new();

/// Sets the test plugin of this process to `plugin`. The first call wins, and `None` keeps the bridge of Air.
pub(crate) fn install(plugin: Option<&BridgePlugin>) {
    if let Some(plugin) = plugin {
        INSTALLED.get_or_init(|| plugin.clone());
    }
}

/// The plugin directories that the IDE context must hold: the plugin that reloads, then its resident part.
pub(crate) fn required_directories() -> [&'static str; 2] {
    INSTALLED.get().map_or(REQUIRED_CONTEXT_PLUGINS, |plugin| {
        [plugin.directory.as_str(), plugin.resident_directory.as_str()]
    })
}

/// The plugin directory of the plugin that reloads.
pub(crate) fn directory() -> &'static str {
    required_directories()[0]
}

/// The id of the plugin that reloads.
pub(crate) fn plugin_id() -> &'static str {
    INSTALLED.get().map_or(BRIDGE_PLUGIN_ID, |plugin| plugin.plugin_id.as_str())
}

/// The prefix of the type of every request.
pub(crate) fn request_package() -> &'static str {
    INSTALLED.get().map_or(REQUEST_PACKAGE, |plugin| plugin.request_package.as_str())
}
