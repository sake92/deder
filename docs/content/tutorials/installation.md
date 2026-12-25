---
layout: tutorial.html
title: Installation
description: Deder Installation
---

# Installation

### MacOS and Linux (Homebrew)

```shell
brew tap sake92/tap
brew install deder
```

### Windows 10+

```shell
scoop bucket add sake92 https://github.com/sake92/scoop-bucket.git
scoop install deder
```


## Manual installation

1. Download `deder-client.jar` (or a native executable for your OS) from the [early release](https://github.com/sake92/deder/releases/tag/early-access)
2. Rename it to just `deder`:
```bash
mv deder-client.jar deder
```
3. Make it executable:
```bash
chmod +x deder
```
4. Put it in your `PATH`, e.g. by moving it to `/usr/local/bin/`:
```bash
sudo mv deder /usr/local/bin/
```



## Client and server versions

You only install the client. The server version is set per project, by the version of the Deder config package in
its [PklProject](/reference/pkl-project.html):

```pkl
dependencies {
  ["deder"] { uri = "package://pkg.pkl-lang.org/github.com/sake92/deder/config@0.28.0" }
}
```

The client downloads that server version and starts it.
You can override it with `version` in [.deder/server.properties](/reference/server-properties.html).

So the client and server versions don't have to match, and usually won't.
An older client works with a newer server, and `deder version` shows both:

```
Client version: 0.20.0
Server version: 0.24.0
```

This is fine. To upgrade Deder in a project, change the version in `PklProject`: the next command restarts the server
with the new version.
Upgrade the client only when you want a fix or feature in the client itself.
