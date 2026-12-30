---
layout: blog.html
title: Never hash your own outputs
description: A caching bug that no cycle detection can find
---

# Never hash your own outputs

For a while, Deder's `compile` task was cached, but it never used the cache.  
Nothing changed, you ran it again, and it compiled again. Every time.

The build was correct, all tests passed, and there was no error. It was only slow.


## How caching works

Like in many build tools, a cached task in Deder has a key: a hash of everything it depends on.
If the key is the same as the last time, the task is skipped, and its old result is used.

When a task depends on a directory, the hash covers *all the files in it*. This is what you want for sources:

```
sources ──► compile ──► jar
```

Change a source file, its hash changes, and `compile` runs again.


## What went wrong

`compile` needs a classpath, so it depended on the task that makes it. Looks reasonable.

But a module's classpath also has *the module's own classes* directory.
Scala code can use Java classes made by annotation processors during the same compilation, so the compiler has to see them.

And who writes to that directory? `compile` does.

```
compile ── depends on ──► classpath ── has ──► classes/
   │                                              ▲
   └────────────────── writes to ─────────────────┘
```

So every run did this:

1. hash `classes/`, as a part of the key
2. the key is different than the last time, so compile
3. write to `classes/`, which changes the key for the next run

There were two more of these: the directories for SemanticDB files and for generated Java sources.

On a project with about 14,000 class files, each build also had to read and hash all of them, only to find out
that it can't use the cache.


## Why nothing caught it

Deder checks that tasks don't depend on each other in a circle. But there was no circle in the task graph:
`compile` depends on `classpath`, and `classpath` doesn't depend on `compile`.

The circle goes through the **file system**, and the task graph knows nothing about that.

You might also expect it to settle down after a run or two: same sources, same classes, same hash.
But compiler output isn't always the same byte for byte, even when the sources are. So it didn't have to stop.


## The fix

`compile` [doesn't depend on its output directories anymore](https://github.com/sake92/deder/pull/84).
It still needs to know where they are, but the *path* is always the same, so it can be computed when the task runs:

```scala
// before: the hash of all the files in it is a part of the key
.dependsOn(compileClasspathTask)

// after: it's just a path
val classesDir = ctx.out / os.up / "classes"
```

An output directory is a place, not an input.


## Your neighbors shouldn't hash it either

That fixed `compile`, but the tasks *after* it still had to know if the classes changed.
So after each compilation, Deder hashed the whole `classes/` directory for them.

But we already know what the classes were made from: the key of `compile` covers the sources, the options, the compiler
and the dependencies. The same inputs give equivalent classes, even if some bytes are different.  
So now the key *is* the version of the output, and nobody reads the class files.

On a real backend project, compiling after a change in one file went **from 18.8 to 5.3 seconds**.
Most of the time was spent on hashing, not on compiling.

This has a price. If you only change a comment, the key changes, although the classes are probably the same.
The tasks after `compile` then run again. For us that's a good trade: hashing was slow on *every* change.


## The same mistake, with a JDK

Half a year later we found a relative of this bug. You can set `javaHome` in Deder, and that is a directory too.
So with `javaHome` set, [every build hashed the whole JDK](https://github.com/sake92/deder/pull/148).

Every JDK has a small `release` file, with its vendor and version. Now we hash only that.


## What we learned

1. **A cache key is made only of inputs.** If a task writes to it, it's not an input.
2. **Need an output directory? Compute its path**, don't depend on its contents.
3. **Identify an output by what it was made from**, instead of reading it again.
4. **Test that the cache is used.** This is the easiest one to forget. A cache that never works still gives correct results,
   so normal tests pass. Ours now compiles twice, and fails if the second run isn't from the cache.

This isn't only about build tools. You can do the same with a CI cache whose key covers a directory that the job writes to,
or with a Docker image that copies its own build output.

Not sure if you have this problem? Run your build twice without changing anything. If the second run does any work, find out why.

See [Task caching](/reference/caching.html) for how it works in Deder today.
