# {{name}}

A [Deder plugin](https://sake92.github.io/deder/howtos/plugins.html) that adds a `hello` task.

```shell
deder exec -t compile               # build the plugin
deder exec -t publishLocal          # publish it to ~/.m2, to try it in another project
```

To use it, add it to the `plugins` of another project's `deder.pkl`, importing its Pkl schema
(here by a relative path; once published, by its URL):

```pkl
import "../{{name}}/resources/{{className}}.pkl" as {{className}}

plugins {
  new {{className}}.{{className}} {}
}
```

Then `deder exec -t hello` runs the task on each module of that project.

- `src/{{className}}Impl.scala`: the plugin, its tasks are built with `TaskBuilder`
- `resources/{{className}}.pkl`: the plugin's config schema, its `id` and `deps`
- `resources/META-INF/services/ba.sake.deder.plugin.DederPlugin`: tells Deder which class to load

Before publishing, change `groupId` in `deder.pkl` and the `deps` in `resources/{{className}}.pkl` to your own.
