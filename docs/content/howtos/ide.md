---
layout: howto.html
title: Set up your IDE
---

# Set up your IDE

Deder works with any IDE that supports [BSP](https://build-server-protocol.github.io/). We recommend:

| IDE | Good for |
|---|---|
| [Metals](https://scalameta.org/metals/) | VS Code and other editors, with all the features: refactorings, formatting, running and debugging |
| [IntelliJ IDEA](https://www.jetbrains.com/idea/) | a full IDE, with the Scala plugin |
| [Basamake](https://sake92.github.io/basamake/) | VS Code, lightweight: starts fast and uses less memory. It has navigation, completion, hover and build errors, but no renaming or formatting |

## Metals

Open the project, Metals detects Deder automatically.

## IntelliJ

Run `deder bsp install` in the project root, then open the project as a BSP project.

## Basamake

Install the VSIX from its [releases page](https://github.com/sake92/basamake-vscode/releases) (*Extensions → ... → Install from VSIX*).
When you open a source file, it offers to run `deder bsp install` for you.
If you also have Metals installed, select Basamake when VS Code asks which language server to use.

## If it doesn't connect

Run [`deder doctor`](/reference/doctor.html), it checks the BSP setup too.
