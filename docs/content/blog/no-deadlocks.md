---
layout: blog.html
title: How Deder runs concurrent commands without deadlocks
description: Sorted locks, a short proof, and what happens when you shuffle them
---

# How Deder runs concurrent commands without deadlocks

You can run several Deder commands in the same project at the same time: `test --watch` in one terminal,
`run` in another, while your IDE compiles in the background.
They all go to one server, and many of them need the same tasks.

Two commands must not run `common.compile` at the same time, because both would write to the same directory.
So there are locks. And where there are locks, there can be deadlocks.

Deder avoids them with one line of code:

```scala
val allTaskInstances = plannedTasks.sortBy(_.id) // essential!!
```

This post explains why that is enough, and what happens without it.


## One lock per task

Every task of every module has its own lock: `common.compile`, `backend.compile`, `backend.test` and so on.

Before a command runs anything, Deder makes its *plan*: the task you asked for, and everything it depends on.
Then it:

1. takes the locks of all the tasks in the plan
2. runs the tasks, as concurrently as possible
3. releases the locks

Commands that share no tasks don't wait for each other at all.


## How it could go wrong

Say that two commands both need `common.compile` and `backend.compile`:

| Command 1 | Command 2 |
|---|---|
| locks `common.compile` | locks `backend.compile` |
| waits for `backend.compile` | waits for `common.compile` |

Each one waits for the other, forever.

In 1971 [Coffman, Elphick and Shoshani](https://doi.org/10.1145/356586.356588) described four conditions
that must *all* be true for a deadlock to happen:

1. **Mutual exclusion**: only one can hold a lock at a time
2. **Hold and wait**: you can hold one lock while waiting for another
3. **No preemption**: nobody can take a lock away from you
4. **Circular wait**: there is a circle, where everybody waits for the next one

Break any of them, and there are no deadlocks.
The first three are hard to give up here, but the last one is easy: everybody takes the locks **in the same order**.
It is also the classic solution to the [dining philosophers problem](https://en.wikipedia.org/wiki/Dining_philosophers_problem).

Deder sorts them by task id, alphabetically. The order doesn't have to mean anything, it only has to be the same for everybody.


## The proof

Suppose there is a deadlock: a circle of commands, where each one waits for a lock held by the next one.

Locks are taken in ascending order, so the lock that a command *waits for* comes after all the locks it already *holds*.  
Follow the circle: command 1 waits for a lock that command 2 holds. Command 2 waits for a later one, which command 3 holds.
Command 3 waits for an even later one...

With every step the lock comes later in the alphabet. But it's a circle, so we end up at the lock where we started,
and it would have to come after itself. That's impossible, so there is no such circle. ∎


## But does it really happen?

A proof is nice, but would anybody notice if we deleted that `sortBy`?
We wrote a stress test: 2,000 requests from 16 threads, each for a random task on a random set of modules.
Then we broke the order on purpose:

| Order of locks | Requests finished | |
|---|---|---|
| sorted by id | 2,000 of 2,000 | in under 2 seconds |
| shuffled | 0, 4 and 1 of 2,000, in three runs | stuck until the test gave up |

It doesn't take bad luck. With shuffled locks, everything stops almost immediately.

Deder keeps track of which request holds which lock, so we could print the circle from the last run:

```
f91f waits for common.task1,  held by 124c
124c waits for backend.task1, held by 0c5c
0c5c waits for uber.task2,    held by f91f
```

The test is now part of Deder's test suite.


### The JVM didn't see it

The JVM can detect deadlocks by itself, with `jstack` or `ThreadMXBean.findDeadlockedThreads()`.
While all 16 requests were stuck, it reported **zero** deadlocked threads.

The reason is that Deder runs requests on virtual threads, and these tools only look at platform threads (we used JDK 21).
So if you use virtual threads and your app hangs, "no deadlock found" doesn't mean that there is none.


### That line isn't as essential as we thought

We also tried a third order: no sorting, just the order of the execution plan. We expected another deadlock,
but all 2,000 requests finished.

The plan is ordered by *stages*. A task's stage depends only on the tasks below it, and a plan always has all of them.
So a task is in the same stage in every plan, and tasks in a stage are sorted by id.
The plan order was a global order all along!

We are keeping the `sortBy` anyway. It's correct for a reason you can see in one line,
and not because of a detail of the planner that somebody could change.


## Sorting is not the whole story

The proof works only if *all* locks follow the rules:

- **All locks are taken before the first task runs.**
  If a running task could start another command, that command would take locks out of order.
  So plugins can't do that. They have to declare what they depend on, and it becomes a part of the plan.
- **Limits come after locks.** Deder also limits how many compilers and test JVMs run at once.
  A task waits for these only when its command already has all of its locks, and it never asks for another task lock
  while it uses one.
- **`deder clean` uses the same order.** It deletes files that other commands could be using, so it takes the same locks.
- **Reloading the build keeps the locks.** When `deder.pkl` changes, all the tasks are created again.
  They used to get new locks too, so a new command could run a task that an old one was still running.

And we did get this wrong once. The server could [hang when `deder.pkl` changed during `--watch`](https://github.com/sake92/deder/pull/156).
The task locks were fine, but there is one more lock, for the state of the project,
and the reload was still holding it while it reran the watched tasks, which need that state too.
Now it releases that lock first.


## What it costs

It's simple, but not free. A command holds all of its locks until it's done, including those of tasks that finished long ago.
So if two commands share a task, the second one waits for the whole first command, not only for that task.

You could release locks earlier, or let several commands read the same result. More would run at the same time,
but it would be much harder to be sure that it's correct.
We prefer the version whose proof fits in three paragraphs.

If a command waits for too long, Deder prints which task it is waiting for, and gives up after 10 minutes
([`taskLockTimeoutSeconds`](/reference/server-properties.html)). You can also cancel it while it waits.
