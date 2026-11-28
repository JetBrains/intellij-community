// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

//! The class file writer of the tests. It writes the parts that the reader reads, as javac and kotlinc lay them out.

use std::collections::HashMap;

pub(crate) const ACC_PUBLIC: u16 = 0x0001;
pub(crate) const ACC_PRIVATE: u16 = 0x0002;
pub(crate) const ACC_STATIC: u16 = 0x0008;
pub(crate) const ACC_FINAL: u16 = 0x0010;
pub(crate) const ACC_INTERFACE: u16 = 0x0200;
pub(crate) const ACC_ABSTRACT: u16 = 0x0400;
pub(crate) const ACC_ANNOTATION: u16 = 0x2000;

/// A method of a [`Class`].
struct Method {
    name: String,
    flags: u16,
    annotated: bool,
}

/// An entry of the attribute `InnerClasses`.
struct InnerEntry {
    inner: String,
    outer: Option<String>,
    simple_name: Option<String>,
    flags: u16,
}

/// A class file to write, in binary names with `.`.
pub(crate) struct Class {
    name: String,
    super_name: Option<String>,
    flags: u16,
    interfaces: Vec<String>,
    methods: Vec<Method>,
    annotations: Vec<String>,
    enclosing_class: Option<String>,
    inner_entries: Vec<InnerEntry>,
}

impl Class {
    /// A public class with the superclass `java.lang.Object` and no method.
    pub(crate) fn new(name: &str) -> Self {
        Self {
            name: name.to_owned(),
            super_name: Some("java.lang.Object".to_owned()),
            flags: ACC_PUBLIC,
            interfaces: Vec::new(),
            methods: Vec::new(),
            annotations: Vec::new(),
            enclosing_class: None,
            inner_entries: Vec::new(),
        }
    }

    pub(crate) fn flags(mut self, flags: u16) -> Self {
        self.flags = flags;
        self
    }

    pub(crate) fn extends(mut self, super_name: &str) -> Self {
        self.super_name = Some(super_name.to_owned());
        self
    }

    pub(crate) fn implements(mut self, interface: &str) -> Self {
        self.interfaces.push(interface.to_owned());
        self
    }

    /// Adds a runtime-visible class annotation of the type `name`, with an int element and an array of one string.
    pub(crate) fn annotated(mut self, name: &str) -> Self {
        self.annotations.push(name.to_owned());
        self
    }

    /// Adds a public static method with no annotation.
    pub(crate) fn static_method(mut self, name: &str) -> Self {
        self.methods.push(Method {
            name: name.to_owned(),
            flags: ACC_PUBLIC | ACC_STATIC,
            annotated: false,
        });
        self
    }

    /// Adds a method with no annotation.
    pub(crate) fn method(mut self, name: &str) -> Self {
        self.methods.push(Method {
            name: name.to_owned(),
            flags: ACC_PUBLIC,
            annotated: false,
        });
        self
    }

    /// Adds a method with the runtime-visible annotation `@org.junit.jupiter.api.Test`.
    pub(crate) fn annotated_method(mut self, name: &str) -> Self {
        self.methods.push(Method {
            name: name.to_owned(),
            flags: ACC_PUBLIC,
            annotated: true,
        });
        self
    }

    /// Adds the attribute `EnclosingMethod` with the class `outer`, as a local or an anonymous class has it.
    pub(crate) fn enclosed_by(mut self, outer: &str) -> Self {
        self.enclosing_class = Some(outer.to_owned());
        self
    }

    /// Adds an entry to the attribute `InnerClasses`. A member class has `outer`; a local class has only a simple name;
    /// an anonymous class has neither.
    pub(crate) fn inner_entry(mut self, inner: &str, outer: Option<&str>, simple_name: Option<&str>, flags: u16) -> Self {
        self.inner_entries.push(InnerEntry {
            inner: inner.to_owned(),
            outer: outer.map(str::to_owned),
            simple_name: simple_name.map(str::to_owned),
            flags,
        });
        self
    }

    /// The entry of a member class in its own `InnerClasses`: the simple name is the part after the last `$`.
    pub(crate) fn member_of(self, outer: &str, flags: u16) -> Self {
        let inner = self.name.clone();
        let simple_name = inner.rsplit('$').next().unwrap_or_default().to_owned();
        self.inner_entry(&inner, Some(outer), Some(&simple_name), flags)
    }

    /// The bytes of the class file, of version 65.
    pub(crate) fn bytes(&self) -> Vec<u8> {
        let mut pool = Pool::default();
        // a long takes two entries, so the reader must count it twice
        pool.long(0x0102_0304_0506_0708);
        let this_class = pool.class(&self.name);
        let super_class = self.super_name.as_deref().map_or(0, |name| pool.class(name));

        let mut body = Vec::new();
        put_u2(&mut body, self.flags);
        put_u2(&mut body, this_class);
        put_u2(&mut body, super_class);
        put_u2(&mut body, u16::try_from(self.interfaces.len()).unwrap());
        for interface in &self.interfaces {
            put_u2(&mut body, pool.class(interface));
        }
        // no field
        put_u2(&mut body, 0);

        put_u2(&mut body, u16::try_from(self.methods.len()).unwrap());
        for method in &self.methods {
            put_u2(&mut body, method.flags);
            put_u2(&mut body, pool.utf8(&method.name));
            put_u2(&mut body, pool.utf8("()V"));
            put_u2(&mut body, u16::from(method.annotated));
            if method.annotated {
                put_u2(&mut body, pool.utf8("RuntimeVisibleAnnotations"));
                put_u4(&mut body, 6);
                put_u2(&mut body, 1);
                put_u2(&mut body, pool.utf8("Lorg/junit/jupiter/api/Test;"));
                put_u2(&mut body, 0);
            }
        }

        let mut attributes = Vec::new();
        if let Some(outer) = &self.enclosing_class {
            put_u2(&mut attributes, pool.utf8("EnclosingMethod"));
            put_u4(&mut attributes, 4);
            put_u2(&mut attributes, pool.class(outer));
            put_u2(&mut attributes, 0);
        }
        if !self.inner_entries.is_empty() {
            put_u2(&mut attributes, pool.utf8("InnerClasses"));
            put_u4(&mut attributes, u32::try_from(2 + 8 * self.inner_entries.len()).unwrap());
            put_u2(&mut attributes, u16::try_from(self.inner_entries.len()).unwrap());
            for entry in &self.inner_entries {
                put_u2(&mut attributes, pool.class(&entry.inner));
                put_u2(&mut attributes, entry.outer.as_deref().map_or(0, |outer| pool.class(outer)));
                put_u2(&mut attributes, entry.simple_name.as_deref().map_or(0, |name| pool.utf8(name)));
                put_u2(&mut attributes, entry.flags);
            }
        }
        if !self.annotations.is_empty() {
            let mut annotations = Vec::new();
            put_u2(&mut annotations, u16::try_from(self.annotations.len()).unwrap());
            for annotation in &self.annotations {
                put_u2(&mut annotations, pool.utf8(&format!("L{};", annotation.replace('.', "/"))));
                put_u2(&mut annotations, 2);
                put_u2(&mut annotations, pool.utf8("k"));
                annotations.push(b'I');
                put_u2(&mut annotations, 1);
                put_u2(&mut annotations, pool.utf8("d1"));
                annotations.push(b'[');
                put_u2(&mut annotations, 1);
                annotations.push(b's');
                put_u2(&mut annotations, pool.utf8("text"));
            }
            put_u2(&mut attributes, pool.utf8("RuntimeVisibleAnnotations"));
            put_u4(&mut attributes, u32::try_from(annotations.len()).unwrap());
            attributes.extend(annotations);
        }
        let attribute_count =
            u16::from(self.enclosing_class.is_some()) + u16::from(!self.inner_entries.is_empty()) + u16::from(!self.annotations.is_empty());
        put_u2(&mut body, attribute_count);
        body.extend(attributes);

        let mut bytes = vec![0xCA, 0xFE, 0xBA, 0xBE, 0, 0, 0, 65];
        put_u2(&mut bytes, pool.next);
        bytes.extend(&pool.bytes);
        bytes.extend(body);
        bytes
    }
}

/// The constant pool of a class file that the writer fills, with one entry per Utf8 text and per class.
struct Pool {
    bytes: Vec<u8>,
    next: u16,
    utf8: HashMap<String, u16>,
    classes: HashMap<String, u16>,
}

impl Default for Pool {
    fn default() -> Self {
        Self {
            bytes: Vec::new(),
            next: 1,
            utf8: HashMap::new(),
            classes: HashMap::new(),
        }
    }
}

impl Pool {
    fn utf8(&mut self, text: &str) -> u16 {
        if let Some(&index) = self.utf8.get(text) {
            return index;
        }
        // the texts of the tests have no NUL and no supplementary character, so UTF-8 is modified UTF-8 here
        self.bytes.push(1);
        put_u2(&mut self.bytes, u16::try_from(text.len()).unwrap());
        self.bytes.extend(text.as_bytes());
        self.take(1, |pool| &mut pool.utf8, text)
    }

    fn class(&mut self, name: &str) -> u16 {
        if let Some(&index) = self.classes.get(name) {
            return index;
        }
        let name_index = self.utf8(&name.replace('.', "/"));
        self.bytes.push(7);
        put_u2(&mut self.bytes, name_index);
        self.take(1, |pool| &mut pool.classes, name)
    }

    fn long(&mut self, value: u64) {
        self.bytes.push(5);
        self.bytes.extend(value.to_be_bytes());
        self.next += 2;
    }

    fn take(&mut self, slots: u16, map: fn(&mut Self) -> &mut HashMap<String, u16>, key: &str) -> u16 {
        let index = self.next;
        self.next += slots;
        map(self).insert(key.to_owned(), index);
        index
    }
}

fn put_u2(bytes: &mut Vec<u8>, value: u16) {
    bytes.extend(value.to_be_bytes());
}

fn put_u4(bytes: &mut Vec<u8>, value: u32) {
    bytes.extend(value.to_be_bytes());
}
