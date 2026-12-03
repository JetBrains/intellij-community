//! The tests that run the packer binary are in `bins/plugin-remainder-packer/tests`.

use std::fs;
use std::path::Path;

use planfile::contract::{ArtifactKind, Asset, AssetKind, Filter, Manifest, Operation, Recipe, Reference, Source, VERSION};

use crate::plan;
use crate::tests::*;

mod batches;
mod boundaries;
mod copies;
