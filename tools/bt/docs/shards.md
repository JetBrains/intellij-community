# Shards

The shards of a test target, the advice of a run, and `bt shards --write`. A maintainer of a lane reads this; a run of
the edit loop shows no advice without `--advice`, see the README.

A test target runs in the shards of the `shard_count` of its `BUILD.bazel`, and a target without it runs in one shard.
bt runs one `bazel test` and passes no `--test_sharding_strategy`, so Bazel takes `explicit`. A class or a method
filter runs its target in one JVM (`--test_sharding_strategy=disabled`), also when the target declares a
`shard_count`. `--shards 1` and a lane that names one shard do the same. bt refuses `--shards` with a higher count, and
a lane table that names one. A `--test_sharding_strategy` after `--` wins over bt. With `forced=N` Bazel also shards
each Rust clippy target, whose runner does not report sharding, and fails it.

The JUnit runner never splits a top-level class. After a run without a test filter, with `--advice` or in CI, a `shards` line of the digest
names each target whose class times of the run want more shards than it ran. A target wants one shard per 90 s, or per the
seconds of its heaviest top-level class when that class takes more, at most 8. The line names the shards and the
seconds of the run, and the `shard_count` to set in the `BUILD.bazel`. A target that passed gets the line only when
its seconds exceed 1.5 times 90 s per shard, so a target near the edge, or a loaded host, gives no line in each run.
The advice never names a lower count. bt changes no file for it. The `--json` payload lists the same targets in
`shardAdvice`. A run with a test filter gives no advice, because it times only some classes. An unsharded run, also
one with a `--test_sharding_strategy` after `--`, gives none either. `crates/bt-core/src/shard_advice.rs` gives the
rule.

A target whose shards are uneven gets another `shards` line. Its slowest shard takes more than 1.5 times an even
shard, which is its class seconds over its shards, or its heaviest top-level class when that class takes more. The line
names `bt shards --write <label>`. A target that wants more shards, or that has a shard timeout, gets only that line.

`bt shards --write <pattern>...` runs the test targets that the patterns name, as a bt run without a filter and
without the test cache (`--cache_test_results=no`), and records the shares of their heavy test classes. A pattern is a
label, `//pkg:all` or `//pkg/...`. Each shard runs again under one load, because a cached shard holds the times of
another run under another load. So a write costs the whole test time of its targets. The command reads only the
reports of its own run, so the shares belong to the tree of the checkout. It takes no `--filter`, no `--shards` and no
`--host`: each would give other shares, or put the files on another machine.

Each target of the run gets one line, in the order of the labels. A target that ran in more than one shard gets the
file `<target name>.class-weights.tsv` beside its `BUILD.bazel`, of the main repository or of `@community`. Its first
line names the label and the command, then one row per heavy top-level class follows, `<percent><TAB><binary class
name>`, sorted by the name. The percent has two decimals: the seconds of the class over the seconds of all classes of
the target in the run, rounded down, so the rows of a run sum to at most 100 percent. The entry and the leave of a row
compare the exact share. The file holds shares and no seconds, because the seconds of a class scale with the load of the
machine, by a factor of 6 between an idle host and a loaded lane. A nested class counts in its top-level class. A
class without a row gets its weight from the test plan, the rest of the 100 percent shared evenly, so the rows sum to
at most 100 percent.

A target whose classes took no time gets a `skip` line, and for a pattern one line counts the targets of one shard. A
target gets a `refuse` line when fewer shards reported than the `shard_<k>_of_<n>` of its report paths names, when a
shard came from the cache, when a shard wrote no report of the runner or timed out, when a class ran in two shards,
when it did not build, when its file on the disk is no valid table, and when the write fails. A failed test does not
stop the file, because its shard wrote its report, and the line says so. The command goes on after a refusal. Its exit
code is the code of the run, and at least 3 when a target was refused. A run that bazel ended without a verdict, such
as after an interrupt, refuses each target and writes no file.

A class enters at 2.5 % of an even shard: 2.5 / K percent for a run of K shards, about 2 s with shards of 90 s. The
threshold applies to the share before rounding, so a row can show less, such as 0.31 for 2.5 / 8. The share of a class varies between runs, and each change of the file reruns every shard of the target. So a write merges
the run with the rows of the file. A row keeps its value while the new share stays within a factor of 1.5 of it. A row
leaves when its class is not in the run, or when its share is below the entry share divided by 1.5. When the merged
rows sum to more than 100 %, every row comes from the run, and the line says so. A row of the file above 100.00, a
class of two rows, or rows that sum to more than 100.00 make the file no valid table. `--fresh` ignores the file and
takes each row from the run. The line names how many rows changed, entered and left against the file on the disk, also
with `--fresh`, and bt does not write a file whose text stays. For a new file the output names the line `class_weights = "<file name>"` to add to the `jps_test`
call. `--dry-run` runs the targets and writes nothing. `bins/bt/src/shards.rs` holds the command.

A shard that hits the Bazel timeout of its target is a shard timeout. The digest names the shard and the test where it
stopped, and that test is not a failure. The `--json` payload lists the shard in `shardTimeouts`. Such a target also
gets a `shards` line, without the margin, because its times are lower bounds: it wants one shard more than it ran, but
no more shards than its top-level classes. When one more shard cannot help, because the classes are no more than the
shards or one class fills a shard alone, the line says to raise the timeout or to split the class.
