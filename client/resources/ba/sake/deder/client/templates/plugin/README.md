# {{name}}

A [Deder plugin](https://sake92.github.io/deder/howtos/plugins.html) that adds a `hello` task.

```shell
deder exec -t compile               # build the plugin
deder exec -t publishLocal          # publish it to ~/.m2, to try it in another project
```

To use it in another project, add its Pkl schema to that project's `PklProject`
(here as a local dependency; once published, by its `package://` URI):

```pkl
dependencies {
  ["deder"] { uri = "package://pkg.pkl-lang.org/github.com/sake92/deder/config@{{dederVersion}}" }
  ["{{name}}"] = import("../{{name}}/pkl/PklProject")
}
```

and add it to the `plugins` of its `deder.pkl`:

```pkl
import "@{{name}}/{{className}}.pkl" as {{className}}

plugins {
  new {{className}}.{{className}} {}
}
```

Then `deder exec -t hello` runs the task on each module of that project.

- `src/{{className}}Impl.scala`: the plugin, its tasks are built with `TaskBuilder`
- `pkl/{{className}}.pkl`: the plugin's config schema, its `id` and `deps`
- `pkl/PklProject`: publishes the schema as a Pkl package (`pkl project package pkl`), built on the Deder config package
- `resources/META-INF/services/ba.sake.deder.plugin.DederPlugin`: tells Deder which class to load

Before publishing, change `groupId` in `deder.pkl`, the `deps` in `pkl/{{className}}.pkl` and the package URIs in
`pkl/PklProject` to your own.
