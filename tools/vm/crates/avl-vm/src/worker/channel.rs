//! The guest channels that are not a hypervisor exec. [`control_port::ControlPortChannel`] reaches the testing-ui
//! container through the control port of its guest server. [`container::ContainerChannel`] reaches a worker on the
//! Apple `container` engine through a published socket and a mounted directory, beside an exec without stdin.

pub(crate) mod container;
pub(crate) mod control_port;

pub(crate) use container::ContainerChannel;
pub(crate) use control_port::ControlPortChannel;
