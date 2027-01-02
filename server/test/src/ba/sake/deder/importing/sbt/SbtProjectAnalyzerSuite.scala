package ba.sake.deder.importing.sbt

import munit.FunSuite
import ba.sake.deder.core.{ServerNotification, ServerNotificationsLogger}
import ba.sake.deder.importing.common.*

class SbtProjectAnalyzerSuite extends FunSuite {

    private val noopLogger = ServerNotificationsLogger(_ => ())

    private val scalajsLib = DependencyExport(
                    organization = "org.scala-js",
                    name = "scalajs-library",
                    revision = "1.0.0",
                    extraAttributes = Map.empty,
                    configurations = None,
                    excludes = Seq.empty,
                    crossVersion = "none",
                )
    private val scalanativeLib = DependencyExport(
                    organization = "org.scala-native",
                    name = "nativelib",
                    revision = "0.5.2",
                    extraAttributes = Map.empty,
                    configurations = None,
                    excludes = Seq.empty,
                    crossVersion = "none",
                )

    private def baseModule(
        id: String,
        base: String,
        name: String,
        scalaVersion: String = "3.3.5",
        externalDeps: Seq[DependencyExport] = Seq.empty,
        interProjectDeps: Seq[InterProjectDependencyExport] = Seq.empty,
        plugins: Seq[String] = Seq.empty,
        scalacOptions: Seq[String] = Seq.empty,
        javacOptions: Seq[String] = Seq.empty,
        repositories: Seq[String] = Seq.empty,
        sourceDirs: Seq[String] = Seq("src/main/scala"),
        testSourceDirs: Seq[String] = Seq("src/test/scala"),
        resourceDirs: Seq[String] = Seq.empty,
        testResourceDirs: Seq[String] = Seq.empty,
    ): ExportedProjectExportFile = ExportedProjectExportFile(
        payload = ProjectExport(
            id = id,
            base = base,
            name = name,
            scalaVersion = scalaVersion,
            configurations = Seq(
                ConfigurationExport("compile", javacOptions = javacOptions, scalacOptions = scalacOptions,
                    sourceDirs = sourceDirs, resourceDirs = resourceDirs),
                ConfigurationExport("test", isTest = true, javacOptions = javacOptions, scalacOptions = scalacOptions,
                    sourceDirs = testSourceDirs, resourceDirs = testResourceDirs),
            ),
            interProjectDependencies = interProjectDeps,
            externalDependencies = externalDeps,
            repositories = repositories,
            plugins = plugins,
            organization = "com.example",
            artifactName = name,
            artifactType = "jar",
            artifactClassifier = None,
            version = "0.1.0",
            description = "",
            homepage = None,
            developers = Seq.empty,
            licenses = Seq.empty,
            scmInfo = None,
        ),
        exportedProjectId = id,
        exportedScalaVersion = scalaVersion,
        platform = ExportedPlatform.fromBase(base),
    )

    private def concreteModule(
        group: ModuleGroup,
        scalaVersion: String,
        platform: String,
    ): ConcreteModule =
        group.concreteModules.find(cm =>
            cm.scalaVersion == scalaVersion && cm.platform == platform
        ).getOrElse(fail(s"Missing concrete module for scalaVersion=$scalaVersion platform=$platform"))

    private def withDirs(dirs: Seq[os.Path])(body: => Unit): Unit = {
        dirs.foreach(os.makeDir.all)
        try body
        finally dirs.reverse.foreach { dir =>
            if os.exists(dir) then os.remove.all(dir)
        }
    }

    test("single module produces one ModuleGroup") {
        val mod = baseModule("myapp", os.pwd.toString, "myapp")
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(mod))
        assertEquals(build.moduleGroups.size, 1)
        assertEquals(build.moduleGroups.head.jvmModule.scalaVersion, "3.3.5")
    }

    test("modules that sbt publishes are published, with their Automatic-Module-Name") {
        def rendered(change: ProjectExport => ProjectExport) = {
            val mod = baseModule("myapp", os.pwd.toString, "myapp")
            val build = new SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(mod.copy(payload = change(mod.payload))))
            DederPklRenderer.render(build)
        }
        val licenses = Seq(LicenseExport("MIT", "https://opensource.org/licenses/MIT"))

        val published = rendered(_.copy(licenses = licenses, automaticModuleName = Some("com.example.myapp")))
        assert(clue(published).contains("publish = true"))
        assert(published.contains("pomSettings"))
        assert(published.contains("""manifest { mainAttributes { ["Automatic-Module-Name"] = "com.example.myapp" } }"""))

        // probably an application
        val withoutLicense = rendered(identity)
        assert(!clue(withoutLicense).contains("publish = true"))
        assert(withoutLicense.contains("pomSettings"))
        assert(!withoutLicense.contains("manifest"))

        val skipped = rendered(_.copy(licenses = licenses, publishSkip = true))
        assert(!clue(skipped).contains("publish = true"))
        assert(!skipped.contains("pomSettings"))
    }

    test("warns once about OSGi headers") {
        val messages = scala.collection.mutable.ArrayBuffer.empty[String]
        val logger = ServerNotificationsLogger {
            case l: ServerNotification.Log => messages += l.message
            case _                         => ()
        }
        val modules = Seq("a", "b").map(id => baseModule(id, (os.pwd / id).toString, id, plugins = Seq("com.github.sbt.osgi.SbtOsgi")))
        new SbtProjectAnalyzer(logger).analyze(modules.toIndexedSeq)
        assertEquals(messages.count(_.contains("OSGi")), 1, clue(messages))
    }

    test("topological sort: independent modules appear before dependents") {
        val a = baseModule("a", (os.pwd / "a").toString, "a")
        val b = baseModule("b", (os.pwd / "b").toString, "b",
            interProjectDeps = Seq(InterProjectDependencyExport("a", "default"))
        )
        val c = baseModule("c", (os.pwd / "c").toString, "c",
            interProjectDeps = Seq(InterProjectDependencyExport("b", "default"))
        )
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(c, b, a))
        val names = build.moduleGroups.map(_.builderVarName)
        assertEquals(names.indexOf("a"), 0)
        assertEquals(names.indexOf("b"), 1)
        assertEquals(names.indexOf("c"), 2)
    }

    test("ignores scala-lang auto-added dependencies") {
        val scalaDep = DependencyExport(
            organization = "org.scala-lang", name = "scala3-library", revision = "2.13.15",
            extraAttributes = Map.empty, configurations = None, excludes = Seq.empty, crossVersion = "binary"
        )
        val normalDep = DependencyExport(
            organization = "org.jsoup", name = "jsoup", revision = "1.21.1",
            extraAttributes = Map.empty, configurations = None, excludes = Seq.empty, crossVersion = "none"
        )
        val mod = baseModule("app", os.pwd.toString, "app", externalDeps = Seq(scalaDep, normalDep))
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(mod))
        val depNames = build.moduleGroups.head.jvmModule.deps.map(_.name)
        assert(!depNames.contains("scala3-library"))
        assert(depNames.contains("jsoup"))
    }

    test("the test interface is left out only if it's for tests") {
        def dep(organization: String, name: String, configurations: Option[String]) = DependencyExport(
            organization = organization, name = name, revision = "1.0.0",
            extraAttributes = Map.empty, configurations = configurations, excludes = Seq.empty, crossVersion = "binary"
        )
        def depNames(deps: DependencyExport*) = {
            val build = new SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(baseModule("app", os.pwd.toString, "app", externalDeps = deps)))
            val module = build.moduleGroups.head.jvmModule
            (module.deps ++ module.testDeps).map(_.name)
        }
        assertEquals(depNames(dep("org.scala-js", "scalajs-test-interface", None)), Seq("scalajs-test-interface"))
        assertEquals(depNames(dep("org.scala-js", "scalajs-test-interface", Some("test"))), Seq.empty)
        assertEquals(depNames(dep("org.scala-js", "scalajs-test-bridge", Some("test"))), Seq.empty)
        assertEquals(depNames(dep("org.scala-native", "test-interface", Some("test"))), Seq.empty)
    }

    test("developers can be without an email") {
        val module = baseModule("a", os.pwd.toString, "a")
        val developers = Seq(DeveloperExport("jd", "John Doe", "jd@example.com", ""), DeveloperExport("before", "No Email", "", ""), DeveloperExport("", "", "", ""))
        val withDevelopers = module.copy(payload = module.payload.copy(developers = developers))
        val build = new SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(withDevelopers))
        assertEquals(
            build.moduleGroups.flatMap(_.jvmModule.publish).flatMap(_.developers),
            Seq(DeveloperDef(Some("jd"), Some("John Doe"), Some("jd@example.com")), DeveloperDef(Some("before"), Some("No Email"), None))
        )
    }

    test("preserves scalacOptions from ProjectExport") {
        val mod = baseModule("app", os.pwd.toString, "app", scalacOptions = Seq("-deprecation", "-Xfatal-warnings"))
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(mod))
        val opts = build.moduleGroups.head.jvmModule.scalacOptions
        assertEquals(opts, Seq("-deprecation", "-Xfatal-warnings"))
    }

    test("preserves javacOptions from ProjectExport") {
        val mod = baseModule("app", os.pwd.toString, "app", javacOptions = Seq("-Xlint:unchecked"))
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(mod))
        val opts = build.moduleGroups.head.jvmModule.javacOptions
        assertEquals(opts, Seq("-Xlint:unchecked"))
    }

    test("surfaces crossScalaVersions on ModuleGroup") {
        val mod213 = baseModule("app", os.pwd.toString, "app", scalaVersion = "2.13.15")
        val mod3 = baseModule("app", os.pwd.toString, "app", scalaVersion = "3.3.5")
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(mod213, mod3))
        val group = build.moduleGroups.head
        assertEquals(group.crossScalaVersions, Seq("2.13.15", "3.3.5"))
    }

    test("preserves distinct single-platform per-version exports as concrete modules") {
        val mod213 = baseModule("app", os.pwd.toString, "app", scalaVersion = "2.13.15")
        val mod3 = baseModule(
            "app",
            os.pwd.toString,
            "app",
            scalaVersion = "3.3.5",
            scalacOptions = Seq("-Ykind-projector:underscores"),
        )
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(mod213, mod3))
        val group = build.moduleGroups.head

        assertEquals(
            group.concreteModules.map(cm => (cm.scalaVersion, cm.platform, cm.sbtProjectId)),
            Seq(
                ("2.13.15", "main", "app"),
                ("3.3.5", "main", "app"),
            )
        )
        assertEquals(concreteModule(group, "2.13.15", "main").module.scalacOptions, Seq.empty)
        assertEquals(
            concreteModule(group, "3.3.5", "main").module.scalacOptions,
            Seq("-Ykind-projector:underscores")
        )
    }

    test("preserves concrete platform and scala-version slices for cross-platform builds") {
        val root = os.pwd / "target" / "sbt-project-analyzer-suite" / "core"
        val rootStr = root.toString
        val plugins = Seq("ScalaJSCrossPlugin")
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        withDirs(Seq(root / "jvm", root / "js")) {
            val build = analyzer.analyze(IndexedSeq(
                baseModule("core", s"$rootStr/jvm", "coreJVM", scalaVersion = "2.13.15", plugins = plugins),
                baseModule("core", s"$rootStr/js", "coreJS", scalaVersion = "2.13.15", plugins = plugins, externalDeps = Seq(scalajsLib)),
                baseModule("core", s"$rootStr/jvm", "coreJVM", scalaVersion = "3.3.5", plugins = plugins),
                baseModule("core", s"$rootStr/js", "coreJS", scalaVersion = "3.3.5", plugins = plugins, externalDeps = Seq(scalajsLib)),
            ))

            val group = build.moduleGroups.head
            assertEquals(group.crossScalaVersions, Seq("2.13.15", "3.3.5"))
            assertEquals(
                group.concreteModules.map(cm => (cm.scalaVersion, cm.platform)).sorted,
                Seq(
                    ("2.13.15", "js"),
                    ("2.13.15", "jvm"),
                    ("3.3.5", "js"),
                    ("3.3.5", "jvm"),
                )
            )
        }
    }

    test("plain JVM projects in platform-named directories are separate modules") {
        val root = os.pwd / "target" / "sbt-project-analyzer-suite" / "app-tests"
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        withDirs(Seq(root / ".jvm", root / ".js", root / ".native")) {
            val build = analyzer.analyze(IndexedSeq(
                baseModule("appTestsJVM", s"$root/.jvm", "appTestsJVM"),
                baseModule("appTestsJS", s"$root/.js", "appTestsJS"),
                baseModule("appTestsNative", s"$root/.native", "appTestsNative"),
            ))

            assertEquals(
                build.moduleGroups.flatMap(g => g.concreteModules.map(cm => (g.builderVarName, cm.platform))).sorted,
                Seq(("appTestsJS", "main"), ("appTestsJVM", "main"), ("appTestsNative", "main"))
            )
            assert(build.moduleGroups.flatMap(_.concreteModules).forall(_.module.scalaJsVersion.isEmpty))
        }
    }

    test("resolves inter-project deps to the matching scala-version slice") {
        val lib213 = baseModule("lib", (os.pwd / "lib").toString, "lib", scalaVersion = "2.13.15")
        val lib3 = baseModule("lib", (os.pwd / "lib").toString, "lib", scalaVersion = "3.3.5")
        val app213 = baseModule(
            "app",
            (os.pwd / "app").toString,
            "app",
            scalaVersion = "2.13.15",
            interProjectDeps = Seq(InterProjectDependencyExport("lib", "default")),
        )
        val app3 = baseModule(
            "app",
            (os.pwd / "app").toString,
            "app",
            scalaVersion = "3.3.5",
            interProjectDeps = Seq(InterProjectDependencyExport("lib", "default")),
        )
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(app3, lib3, app213, lib213))
        val appGroup = build.moduleGroups.find(_.builderVarName == "app").get

        assertEquals(
            concreteModule(appGroup, "2.13.15", "main").module.moduleDeps,
            Seq(ModuleDepRef("lib", "main", targetScalaVersion = Some("2.13.15"), isTest = false))
        )
        assertEquals(
            concreteModule(appGroup, "3.3.5", "main").module.moduleDeps,
            Seq(ModuleDepRef("lib", "main", targetScalaVersion = Some("3.3.5"), isTest = false))
        )
    }

    test("inter-project deps go from and to the configurations in their mapping") {
        def moduleDeps(configuration: String) = {
            val lib = baseModule("lib", (os.pwd / "lib").toString, "lib")
            val app = baseModule(
                "app",
                (os.pwd / "app").toString,
                "app",
                interProjectDeps = Seq(InterProjectDependencyExport("lib", configuration)),
            )
            val build = new SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(app, lib))
            val module = build.moduleGroups.find(_.builderVarName == "app").get.concreteModules.head.module
            def names(refs: Seq[ModuleDepRef]) = refs.map(ref => if ref.isTest then "lib.test" else "lib.main")
            (names(module.moduleDeps), names(module.testModuleDeps))
        }
        assertEquals(moduleDeps("default"), (Seq("lib.main"), Seq.empty))
        assertEquals(moduleDeps("compile->test"), (Seq("lib.test"), Seq.empty))
        assertEquals(moduleDeps("compile->compile,test"), (Seq("lib.main", "lib.test"), Seq.empty))
        assertEquals(moduleDeps("compile->compile;test->test"), (Seq("lib.main"), Seq("lib.test")))
        assertEquals(moduleDeps("test"), (Seq.empty, Seq("lib.main")))
        assertEquals(moduleDeps("test->compile"), (Seq.empty, Seq("lib.main")))
        assertEquals(moduleDeps("compile;test->test"), (Seq("lib.main"), Seq("lib.test")))
    }

    test("cross-platform deps keep platform-specific targets") {
        val root = os.pwd / "tmp" / "sbt-project-analyzer-suite" / "cross-platform-deps"
        val rootStr = root.toString
        val plugins = Seq("ScalaJSCrossPlugin", "ScalaNativeCrossPlugin")
        withDirs(Seq(root / "parser" / "jvm", root / "parser" / "js", root / "parser" / "native", root / "util" / "jvm", root / "util" / "js", root / "util" / "native", root / "ast" / "jvm", root / "ast" / "js", root / "ast" / "native")) {
            val analyzer = new SbtProjectAnalyzer(noopLogger)
            val build = analyzer.analyze(IndexedSeq(
                baseModule("parserJVM", s"$rootStr/parser/jvm", "parser", plugins = plugins),
                baseModule("parserJS", s"$rootStr/parser/js", "parser", plugins = plugins, externalDeps = Seq(scalajsLib)),
                baseModule("parserNative", s"$rootStr/parser/native", "parser", plugins = plugins, externalDeps = Seq(scalanativeLib)),
                baseModule("utilJVM", s"$rootStr/util/jvm", "util", plugins = plugins, interProjectDeps = Seq(InterProjectDependencyExport("parserJVM", "compile->compile;test->test"))),
                baseModule("utilJS", s"$rootStr/util/js", "util", plugins = plugins, externalDeps = Seq(scalajsLib), interProjectDeps = Seq(InterProjectDependencyExport("parserJS", "compile->compile;test->test"))),
                baseModule("utilNative", s"$rootStr/util/native", "util", plugins = plugins, externalDeps = Seq(scalanativeLib), interProjectDeps = Seq(InterProjectDependencyExport("parserNative", "compile->compile;test->test"))),
                baseModule("astJVM", s"$rootStr/ast/jvm", "ast", plugins = plugins, interProjectDeps = Seq(InterProjectDependencyExport("parserJVM", "compile->compile;test->test"), InterProjectDependencyExport("utilJVM", "compile->compile;test->test"))),
                baseModule("astJS", s"$rootStr/ast/js", "ast", plugins = plugins, externalDeps = Seq(scalajsLib), interProjectDeps = Seq(InterProjectDependencyExport("parserJS", "compile->compile;test->test"), InterProjectDependencyExport("utilJS", "compile->compile;test->test"))),
                baseModule("astNative", s"$rootStr/ast/native", "ast", plugins = plugins, externalDeps = Seq(scalanativeLib), interProjectDeps = Seq(InterProjectDependencyExport("parserNative", "compile->compile;test->test"), InterProjectDependencyExport("utilNative", "compile->compile;test->test"))),
            ))

            val astGroup = build.moduleGroups.find(_.builderVarName == "ast").get
            assertEquals(
                concreteModule(astGroup, "3.3.5", "js").module.moduleDeps.map(_.targetPlatform).sorted,
                Seq("js", "js")
            )
            assertEquals(
                concreteModule(astGroup, "3.3.5", "native").module.moduleDeps.map(_.targetPlatform).sorted,
                Seq("native", "native")
            )
        }
    }

    test("falls back to the only exported slice when inter-project deps cross scala patch versions") {
        val root = os.pwd / "target" / "sbt-project-analyzer-suite" / "snowplow-repro"
        val compatibility = baseModule(
            id = "compatibility",
            base = (root / "compatibility").toString,
            name = "msc_compatibility",
            scalaVersion = "2.13.18",
            interProjectDeps = Seq(
                InterProjectDependencyExport("schemaDdlSubschema", "test->test;compile->compile"),
            ),
        )
        val schemaDdlSubschema = baseModule(
            id = "schemaDdlSubschema",
            base = (root / "schema-ddl-subschema").toString,
            name = "schema_ddl_subschema",
            scalaVersion = "2.13.17",
        )
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(compatibility, schemaDdlSubschema))
        val compatibilityGroup = build.moduleGroups.find(_.builderVarName == "msc_compatibility").get

        assertEquals(
            concreteModule(compatibilityGroup, "2.13.18", "main").module.moduleDeps,
            Seq(ModuleDepRef("schema_ddl_subschema", "main", targetScalaVersion = Some("2.13.17"), isTest = false))
        )
        assertEquals(
            concreteModule(compatibilityGroup, "2.13.18", "main").module.testModuleDeps,
            Seq(ModuleDepRef("schema_ddl_subschema", "main", targetScalaVersion = Some("2.13.17"), isTest = true))
        )
        assert(
            build.moduleGroups.map(_.builderVarName).indexOf("schema_ddl_subschema") <
                build.moduleGroups.map(_.builderVarName).indexOf("msc_compatibility")
        )

        val rendered = DederPklRenderer.render(build)
        assert(rendered.contains("schema_ddl_subschema.main"))
    }

    test("does not fall back when multiple exported slices exist and none matches") {
        val root = os.pwd / "target" / "sbt-project-analyzer-suite" / "no-fallback-guard"
        val depender = baseModule(
            id = "depender",
            base = (root / "depender").toString,
            name = "depender",
            scalaVersion = "2.12.19",
            interProjectDeps = Seq(
                InterProjectDependencyExport("library", "test->test;compile->compile"),
            ),
        )
        val library213 = baseModule(
            id = "library",
            base = (root / "library").toString,
            name = "library",
            scalaVersion = "2.13.15",
        )
        val library3 = baseModule(
            id = "library",
            base = (root / "library").toString,
            name = "library",
            scalaVersion = "3.3.5",
        )
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(depender, library213, library3))
        val dependerGroup = build.moduleGroups.find(_.builderVarName == "depender").get

        assertEquals(concreteModule(dependerGroup, "2.12.19", "main").module.moduleDeps, Seq.empty)
        assertEquals(concreteModule(dependerGroup, "2.12.19", "main").module.testModuleDeps, Seq.empty)
    }

    test("does not fall back when multiple refs exist for the same project and scala version") {
        val root = os.pwd / "target" / "sbt-project-analyzer-suite" / "no-fallback-same-version"
        val depender = baseModule(
            id = "depender",
            base = (root / "depender").toString,
            name = "depender",
            scalaVersion = "2.12.19",
            interProjectDeps = Seq(
                InterProjectDependencyExport("library", "test->test;compile->compile"),
            ),
        )
        val libraryJvm = baseModule(
            id = "library",
            base = (root / "library" / "jvm").toString,
            name = "libraryJVM",
            scalaVersion = "3.3.5",
            plugins = Seq("ScalaJSCrossPlugin"),
        )
        val libraryJs = baseModule(
            id = "library",
            base = (root / "library" / "js").toString,
            name = "libraryJS",
            scalaVersion = "3.3.5",
            plugins = Seq("ScalaJSCrossPlugin"),
            externalDeps = Seq(scalajsLib),
        )
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        withDirs(Seq(root / "library" / "jvm", root / "library" / "js")) {
            val build = analyzer.analyze(IndexedSeq(depender, libraryJvm, libraryJs))
            val dependerGroup = build.moduleGroups.find(_.builderVarName == "depender").get

            assertEquals(concreteModule(dependerGroup, "2.12.19", "main").module.moduleDeps, Seq.empty)
            assertEquals(concreteModule(dependerGroup, "2.12.19", "main").module.testModuleDeps, Seq.empty)
        }
    }

    test("does not exact-match when multiple refs share the same project and scala version") {
        val root = os.pwd / "target" / "sbt-project-analyzer-suite" / "no-exact-match-same-version"
        val depender = baseModule(
            id = "depender",
            base = (root / "depender").toString,
            name = "depender",
            scalaVersion = "3.3.5",
            interProjectDeps = Seq(
                InterProjectDependencyExport("library", "test->test;compile->compile"),
            ),
        )
        val libraryJvm = baseModule(
            id = "library",
            base = (root / "library" / "jvm").toString,
            name = "libraryJVM",
            scalaVersion = "3.3.5",
            plugins = Seq("ScalaJSCrossPlugin"),
        )
        val libraryJs = baseModule(
            id = "library",
            base = (root / "library" / "js").toString,
            name = "libraryJS",
            scalaVersion = "3.3.5",
            plugins = Seq("ScalaJSCrossPlugin"),
            externalDeps = Seq(scalajsLib),
        )
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        withDirs(Seq(root / "library" / "jvm", root / "library" / "js")) {
            val build = analyzer.analyze(IndexedSeq(depender, libraryJvm, libraryJs))
            val dependerGroup = build.moduleGroups.find(_.builderVarName == "depender").get

            assertEquals(concreteModule(dependerGroup, "3.3.5", "main").module.moduleDeps, Seq.empty)
            assertEquals(concreteModule(dependerGroup, "3.3.5", "main").module.testModuleDeps, Seq.empty)
        }
    }

    test("counts actual concrete slices when version-platform matrix is sparse") {
        val dep213Jvm = DependencyExport(
            organization = "org.example", name = "core-jvm-213", revision = "1.0.0",
            extraAttributes = Map.empty, configurations = None, excludes = Seq.empty, crossVersion = "none"
        )
        val dep213Js = DependencyExport(
            organization = "org.example", name = "core-js-213", revision = "1.0.0",
            extraAttributes = Map.empty, configurations = None, excludes = Seq.empty, crossVersion = "none"
        )
        val dep3Jvm = DependencyExport(
            organization = "org.example", name = "core-jvm-3", revision = "1.0.0",
            extraAttributes = Map.empty, configurations = None, excludes = Seq.empty, crossVersion = "none"
        )
        val root = os.pwd / "target" / "sbt-project-analyzer-suite" / "core-matrix"
        val rootStr = root.toString
        val plugins = Seq("ScalaJSCrossPlugin")
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        withDirs(Seq(root / "jvm", root / "js")) {
            analyzer.analyze(IndexedSeq(
                baseModule("core", s"$rootStr/jvm", "coreJVM", scalaVersion = "2.13.15", plugins = plugins, externalDeps = Seq(dep213Jvm)),
                baseModule("core", s"$rootStr/js", "coreJS", scalaVersion = "2.13.15", plugins = plugins, externalDeps = Seq(scalajsLib, dep213Js)),
                baseModule("core", s"$rootStr/jvm", "coreJVM", scalaVersion = "3.3.5", plugins = plugins, externalDeps = Seq(dep3Jvm)),
            ))

            val summary = analyzer.summary()
            assertEquals(summary.modulesImported, 6)
            assertEquals(summary.dependenciesMapped, 3)
        }
    }

    test("maps custom repositories") {
        val mod = baseModule("app", os.pwd.toString, "app", repositories = Seq("https://repo.example.com/maven"))
        val analyzer = new SbtProjectAnalyzer(noopLogger)
        val build = analyzer.analyze(IndexedSeq(mod))
        assertEquals(build.repositories.size, 1)
        assertEquals(build.repositories.head.url, "https://repo.example.com/maven")
    }

    test("cross-full modules retain non-standard shared source dirs outside platform base") {
        val root = os.pwd / "tmp" / "sbt-project-analyzer-suite" / "cross-full-shared-dirs"
        val plugins = Seq("ScalaJSCrossPlugin", "ScalaNativeCrossPlugin")
        withDirs(Seq(root / "jvm", root / "js", root / "native", root / "shared") ++
            Seq("js-jvm", "js-native", "jvm-native").map(d => root / d / "src/main/scala")) {
            val jvmSources = Seq(
                (root / "jvm" / "src" / "main" / "scala").toString,
                (root / "shared" / "src" / "main" / "scala").toString,
                (root / "js-jvm" / "src" / "main" / "scala").toString,
                (root / "jvm-native" / "src" / "main" / "scala").toString,
                (root / "jvm-native" / "src" / "main" / "scala-3").toString, // doesn't exist
            )
            val jsSources = Seq(
                (root / "js" / "src" / "main" / "scala").toString,
                (root / "shared" / "src" / "main" / "scala").toString,
                (root / "js-jvm" / "src" / "main" / "scala").toString,
                (root / "js-native" / "src" / "main" / "scala").toString,
            )
            val nativeSources = Seq(
                (root / "native" / "src" / "main" / "scala").toString,
                (root / "shared" / "src" / "main" / "scala").toString,
                (root / "js-native" / "src" / "main" / "scala").toString,
                (root / "jvm-native" / "src" / "main" / "scala").toString,
            )
            val analyzer = new SbtProjectAnalyzer(noopLogger)
            val build = analyzer.analyze(IndexedSeq(
                baseModule("astJVM", (root / "jvm").toString, "ast", plugins = plugins, sourceDirs = jvmSources),
                baseModule("astJS", (root / "js").toString, "ast", plugins = plugins, externalDeps = Seq(scalajsLib), sourceDirs = jsSources),
                baseModule(
                    "astNative",
                    (root / "native").toString,
                    "ast",
                    plugins = plugins,
                    sourceDirs = nativeSources,
                    externalDeps = Seq(scalanativeLib),
                ),
            ))

            val group = build.moduleGroups.head
            assertEquals(concreteModule(group, "3.3.5", "jvm").module.sources.sorted, Seq(
                "js-jvm/src/main/scala",
                "jvm-native/src/main/scala",
            ))
            assertEquals(concreteModule(group, "3.3.5", "js").module.sources.sorted, Seq(
                "js-jvm/src/main/scala",
                "js-native/src/main/scala",
            ))
            assertEquals(concreteModule(group, "3.3.5", "native").module.sources.sorted, Seq(
                "js-native/src/main/scala",
                "jvm-native/src/main/scala",
            ))
        }
    }

    test("filterManagedDirs removes src_managed, resource_managed, and target/ paths") {
        val input = Seq(
            "src/main/scala",
            "src/main/resources",
            "target/scala-2.13/src_managed/main",
            "target/resource_managed/main",
            "some/path/with/target/in/middle/src",
        )
        val result = SbtProjectAnalyzer.filterManagedDirs(input)
        assertEquals(result, Seq("src/main/scala", "src/main/resources"))
    }

    test("relativizeTo makes paths relative to base") {
        val base = os.Path("/home/user/project/moduleA")
        val input = Seq(
            "/home/user/project/moduleA/src/main/scala",
            "/home/user/project/moduleA/src/main/resources",
            "/home/user/project/moduleB/src/main/scala",
        )
        val result = SbtProjectAnalyzer.relativizeTo(base, input)
        assertEquals(result, Seq("src/main/scala", "src/main/resources"))
    }

    test("source directories outside of the module are kept") {
        val root = os.pwd / "tmp" / "sbt-project-analyzer-suite" / "outside-dirs"
        withDirs(Seq(root / "app/one", root / "app/src/main/scala", root / "app/src/test/scala")) {
            val pe = baseModule("app", (root / "app/one").toString, "app",
                sourceDirs = Seq("app/one/src/main/scala", "app/src/main/scala", "app/missing/src").map(d => (root / os.SubPath(d)).toString))
            val build = SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(pe.withTest(_.copy(
                sourceDirs = Seq((root / "app/src/test/scala").toString)))))
            val module = build.moduleGroups.head.jvmModule
            assertEquals(module.sources, Seq("../src/main/scala"))
            assertEquals(module.testSources, Seq("../src/test/scala"))
        }
    }

    test("filterManagedDirs handles empty input") {
        val result = SbtProjectAnalyzer.filterManagedDirs(Seq.empty)
        assertEquals(result, Seq.empty)
    }

    test("relativizeTo handles empty input") {
        val result = SbtProjectAnalyzer.relativizeTo(os.pwd, Seq.empty)
        assertEquals(result, Seq.empty)
    }

    test("dirsMissingInLayout leaves out only what the layout has for the Scala version") {
        import ba.sake.deder.config.DederProject.DirLayout
        def missing(layout: DirLayout, scalaVersion: String)(dirs: String*) =
            SbtProjectAnalyzer.dirsMissingInLayout(dirs, layout, scalaVersion)

        val custom = Seq("src/main/scala-2.x", "src/main/scala-3-2.13+", "src/main/scala-2.12-2.13", "src/main/java-17",
            "custom/path/to/src", "generated/src/main/scala")
        val standard = Seq("src/main/scala", "src/main/java", "src/main/resources", "src/test/scala", "src/test/scala-2.13",
            "src/main/scala-2", "src/main/scala-2.13", "src/main/scala-2.13.18", "src/main/scala-2.13+")
        assertEquals(missing(DirLayout.SBT, "2.13.18")((custom ++ standard)*), custom)
        assertEquals(missing(DirLayout.SBT, "3.3.6")("src/main/scala-3", "src/main/scala-3.3+", "src/main/scala-2.13+"), Seq("src/main/scala-2.13+"))
        assertEquals(missing(DirLayout.SBT, "2.12.21")("src/main/scala-2.13-", "src/main/scala-2.13+"), Seq("src/main/scala-2.13+"))

        val customCross = Seq("shared/src/main/scala-2.x", "custom/shared/src/main/scala", "jvm/src/main/java",
            "jvm/src/main/resources", "jvm/src/main/scala-2.13", ".js/src/test/scala-2", "shared/src/main/java")
        val standardCross = Seq("shared/src/main/scala", "shared/src/main/scala-2.13+", "shared/src/main/resources",
            "src/main/scala-2", "src/main/java", "jvm/src/main/scala", ".jvm/src/test/scala")
        assertEquals(missing(DirLayout.SBT_CROSS_FULL, "2.13.18")((customCross ++ standardCross)*), customCross)

        assertEquals(missing(DirLayout.DEFAULT, "2.13.18")(standard*), standard)
    }

    test("compileOrder is set only in modules with both Java and Scala sources") {
        val root = os.temp.dir()
        def order(name: String, compileOrder: String, files: String*) = {
            files.foreach(f => os.write.over(root / name / os.SubPath(f), "", createFolders = true))
            def dirs(scope: String) = Seq("scala", "java").map(d => (root / name / "src" / scope / d).toString)
            val pe = baseModule(name, (root / name).toString, name, sourceDirs = dirs("main"), testSourceDirs = dirs("test"))
            SbtProjectAnalyzer.compileOrder(pe.withMain(_.copy(compileOrder = compileOrder)).payload)
        }
        assertEquals(order("scala", "Mixed", "src/main/scala/A.scala", "src/test/java/B.java"), None)
        assertEquals(order("both", "Mixed", "src/main/scala/A.scala", "src/main/java/B.java"), Some("mixed"))
        assertEquals(order("both", "ScalaThenJava"), Some("scala-then-java"))
        assertEquals(order("both", "JavaThenScala"), None)
        assertEquals(order("tests", "Mixed", "src/test/scala/A.scala", "src/test/java/B.java"), Some("mixed"))
    }

    test("sbt's options for pipelining become `pipelining`, without the path of its JAR") {
        def imported(options: Seq[String], testOptions: Seq[String]) = {
            val pe = baseModule("core", (os.pwd / "core").toString, "core")
            val build = SbtProjectAnalyzer(ServerNotificationsLogger(_ => ())).analyze(IndexedSeq(
                pe.withMain(_.copy(scalacOptions = options)).withTest(_.copy(scalacOptions = testOptions))))
            val module = build.moduleGroups.head.jvmModule
            (module.pipelining, module.scalacOptions, module.testScalacOptions.getOrElse(module.scalacOptions))
        }
        val main = Seq("-Ypickle-java", "-Ypickle-write", "/me/core/target/early/early.jar", "-deprecation")
        val test = Seq("-Ypickle-java", "-Ypickle-write", "/me/core/target/test-early/early.jar")
        assertEquals(imported(main, test ++ main), (true, Seq("-deprecation"), Seq("-deprecation")))
        assertEquals(imported(Seq("-deprecation"), Seq("-feature")), (false, Seq("-deprecation"), Seq("-feature")))
    }

    test("javaOptions of tests are imported if sbt uses them, without paths of this machine") {
        def options(fork: Boolean, options: String*) = {
            val pe = baseModule("core", (os.pwd / "core").toString, "core")
            val build = SbtProjectAnalyzer(ServerNotificationsLogger(_ => ())).analyze(IndexedSeq(
                pe.withTest(_.copy(fork = fork, javaOptions = options))))
            val module = build.moduleGroups.head.jvmModule
            (module.testJvmOptions, module.testsRunInProjectRoot)
        }
        assertEquals(options(fork = true, "-Dx=1", s"-Ddir=${os.pwd / "core"}"), (Seq("-Dx=1"), false))
        // sbt runs them in its own JVM, in the root of the build
        assertEquals(options(fork = false, "-Dx=1"), (Seq.empty, true))
    }

    test("mainClass and javaOptions of run are imported, tests don't inherit them") {
        def rendered(fork: Boolean) = {
            val pe = baseModule("core", (os.pwd / "core").toString, "core")
            DederPklRenderer.render(SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(
                pe.withMain(_.copy(mainClass = Some("x.Main"), fork = fork, javaOptions = Seq("-Dx=1", "-Dx=1"))))))
        }
        val forked = rendered(fork = true)
        assert(clue(forked).contains("    mainClass = \"x.Main\"\n    jvmOptions {\n      \"-Dx=1\"\n    }\n"))
        assert(forked.contains("    jvmOptions = new Listing {}\n"))
        // sbt ignores them too
        assert(!clue(rendered(fork = false)).contains("jvmOptions"))
    }

    test("javaOptions of run for the whole build are imported only in the app") {
        def imported(mainClass: Option[String]) = {
            def project(name: String) = baseModule(name, (os.pwd / name).toString, name)
                .withMain(_.copy(fork = true, javaOptions = Seq("-Xmx1g")))
            val build = SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(project("app").withMain(_.copy(mainClass = mainClass)), project("lib")))
            build.moduleGroups.map(g => g.builderVarName -> g.jvmModule.jvmOptions).toMap
        }
        assertEquals(imported(Some("x.Main")), Map("app" -> Seq("-Xmx1g"), "lib" -> Seq.empty))
        assertEquals(imported(None), Map("app" -> Seq("-Xmx1g"), "lib" -> Seq("-Xmx1g")))
    }

    test("dependencyOverrides and envVars are imported") {
        val kernel = scalajsLib.copy(organization = "org.typelevel", name = "cats-kernel", revision = "2.13.0", crossVersion = "binary",
            platformOpt = None, configurations = None)
        def rendered(fork: Boolean) = {
            val pe = baseModule("core", (os.pwd / "core").toString, "core")
                .withMain(_.copy(fork = fork, envVars = Map("B" -> "b \"x\"", "A" -> "run")))
                .withTest(_.copy(fork = fork, envVars = Map("A" -> "test")))
            DederPklRenderer.render(SbtProjectAnalyzer(noopLogger, environment = Map.empty).analyze(IndexedSeq(
                pe.copy(payload = pe.payload.copy(dependencyOverrides = Seq(kernel))))))
        }
        val forked = rendered(fork = true)
        assert(clue(forked).contains("    forcedVersions {\n      \"org.typelevel::cats-kernel:2.13.0\"\n    }\n"))
        assert(forked.contains("    forkEnv {\n      [\"A\"] = \"run\"\n      [\"B\"] = \"b \\\"x\\\"\"\n    }\n"))
        // tests inherit those of main, and entries can't be removed
        assert(forked.contains("    forkEnv = new Mapping {\n      [\"A\"] = \"test\"\n    }\n"))
        // sbt ignores them too
        assert(!clue(rendered(fork = false)).contains("forkEnv"))
    }

    test("envVars from the environment of this machine are left out, they can be secrets") {
        val warnings = scala.collection.mutable.ListBuffer.empty[String]
        val logger = ServerNotificationsLogger {
            case log: ServerNotification.Log if log.level == ServerNotification.LogLevel.WARNING => warnings += log.message
            case _ =>
        }
        val pe = baseModule("core", (os.pwd / "core").toString, "core").withTest(_.copy(fork = true, envVars = Map(
            "TOKEN" -> "abc", "RENAMED" -> "long-secret", "MODE" -> "abc", "DIR" -> s"${os.pwd}/data")))
        val build = SbtProjectAnalyzer(logger, environment = Map("TOKEN" -> "abc", "SECRET" -> "long-secret")).analyze(IndexedSeq(pe))
        assertEquals(build.moduleGroups.head.jvmModule.testForkEnv, Map("MODE" -> "abc"))
        assert(clue(warnings.toSeq).exists(_.endsWith(": DIR RENAMED TOKEN")))
        assert(!warnings.exists(_.contains("long-secret")))
    }

    test("configurations with their own sources become modules") {
        val root = os.pwd / "tmp" / "sbt-project-analyzer-suite" / "configurations"
        def dir(path: String) = (root / os.SubPath(path)).toString
        def dependency(name: String, configurations: String) = scalajsLib.copy(
            organization = "org.example", name = name, configurations = Some(configurations))
        withDirs(Seq(root / "app/src/it/scala", root / "app/src/it/resources", root / "app/src/benchmark/scala")) {
            val app = baseModule("app", dir("app"), "app",
                externalDeps = Seq(dependency("both", "it,test"), dependency("only-it", "it"), dependency("only-test", "test")),
                interProjectDeps = Seq(InterProjectDependencyExport("core", "compile->compile;it->test")))
            val it = app.test.copy(name = "it", `extends` = Seq("runtime", "compile"), fork = true, javaOptions = Seq("-Din=it"),
                sourceDirs = Seq(dir("app/src/it/scala"), dir("app/src/it/scala-3")), resourceDirs = Seq(dir("app/src/it/resources")))
            val benchmark = app.main.copy(name = "benchmark", `extends` = Seq("test", "runtime", "compile"), scalacOptions = Seq("-deprecation"),
                mainClass = Some("x.Bench"), sourceDirs = Seq(dir("app/src/benchmark/scala"), dir("app/src/test/scala")))
            val project = app.withTest(_.copy(sourceDirs = Seq(dir("app/src/test/scala"))))
            val build = SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(
                baseModule("core", dir("core"), "core"),
                project.copy(payload = project.payload.copy(configurations = project.configurations ++ Seq(it, benchmark)))))
            val modules = build.moduleGroups.find(_.builderVarName == "app").get.jvmModule
            // dependencies of other configurations aren't in the usual modules
            assertEquals((modules.deps.map(_.name), modules.testDeps.map(_.name)), (Seq.empty, Seq("both", "only-test")))
            val pkl = DederPklRenderer.render(build)
            assert(clue(pkl).contains("""local const app_it = (app.test) {
                |  id = "app-it"
                |  testWorkingDir = "module"
                |  sources = new Listing {
                |    "src/it/scala"
                |  }
                |  resources = new Listing {
                |    "src/it/resources"
                |  }
                |  deps = new Listing {
                |    "org.example:both:1.0.0"
                |    "org.example:only-it:1.0.0"
                |  }
                |  jvmOptions {
                |    "-Din=it"
                |  }
                |  moduleDeps = new Listing {
                |    app.main
                |    core.test
                |  }
                |}""".stripMargin))
            assert(pkl.contains("""local const app_benchmark = (app.main) {
                |  id = "app-benchmark"
                |  mainClass = "x.Bench"
                |  scalacOptions {
                |    "-deprecation"
                |  }
                |  sources = new Listing {
                |    "src/benchmark/scala"
                |  }
                |  resources = new Listing {}
                |  deps = new Listing {}
                |  moduleDeps = new Listing {
                |    app.main
                |    app.test
                |  }
                |  pomSettings = null
                |}""".stripMargin))
            assert(pkl.contains("  ...app.all\n  app_it\n  app_benchmark\n"))
        }
    }

    test("forked tests run in the directory that the build sets") {
        def runInProjectRoot(directory: Option[os.Path]) = {
            val pe = baseModule("core", (os.pwd / "core").toString, "core")
            val forked = pe.withTest(_.copy(fork = true, baseDirectory = directory.map(_.toString)))
            val build = SbtProjectAnalyzer(ServerNotificationsLogger(_ => ())).analyze(IndexedSeq(forked))
            build.moduleGroups.head.jvmModule.testsRunInProjectRoot
        }
        assertEquals(runInProjectRoot(Some(os.pwd)), true)
        assertEquals(runInProjectRoot(Some(os.pwd / "core")), false)
        assertEquals(runInProjectRoot(None), false)
    }

    test("sbt plugins are left out with a warning") {
        val warnings = Seq.newBuilder[String]
        val logger = ServerNotificationsLogger {
            case l: ServerNotification.Log if l.level == ServerNotification.LogLevel.WARNING => warnings += l.message
            case _ => ()
        }
        val plugin = baseModule("plugin", (os.pwd / "plugin").toString, "plugin", "2.12.21")
        val build = SbtProjectAnalyzer(logger).analyze(IndexedSeq(
            baseModule("core", (os.pwd / "core").toString, "core"),
            plugin.copy(payload = plugin.payload.copy(isSbtPlugin = true))))
        assertEquals(build.moduleGroups.map(_.builderVarName), Seq("core"))
        assertEquals(warnings.result(), Seq("Left out sbt plugins, only sbt can build them: plugin"))
    }

    test("generated sources of groups in the same directory are separate, and keep the name of their generator") {
        val root = os.temp.dir()
        def group(name: String, dir: String) = {
            val managed = root / "target" / name / os.SubPath(dir)
            os.write(managed / "Gen.scala", name, createFolders = true)
            val pe = baseModule(name, root.toString, name)
            GeneratedSources.Group(name, root, Seq(pe.withMain(_.copy(
                managedSourceDirs = Seq(managed.toString), managedSources = Seq((managed / "Gen.scala").toString)))))
        }
        def targets(groups: GeneratedSources.Group*) =
            GeneratedSources.plan(groups).copies.keys.toSeq.map(_.relativeTo(root).toString).sorted
        assertEquals(targets(group("a", "src_managed/main"), group("b", "src_managed/main")),
            Seq("src_generated/a/main/Gen.scala", "src_generated/b/main/Gen.scala"))
        assertEquals(targets(group("a", "twirl/main")), Seq("src_generated/main/twirl/Gen.scala"))
    }

    test("optional and provided inter-project deps are compile ones") {
        def targets(mapping: String) = SbtProjectAnalyzer.targetConfigurations(mapping, "compile")
        assertEquals(targets("optional->compile"), Seq("compile"))
        assertEquals(targets("provided"), Seq("compile"))
        assertEquals(targets("test->compile"), Seq.empty)
    }

    test("provided dependencies are passed on by provided->provided") {
        val annotations = DependencyExport(
            organization = "org.example", name = "annotations", revision = "1.0.0",
            extraAttributes = Map.empty, configurations = Some("provided"), excludes = Seq.empty, crossVersion = "none"
        )
        def module(id: String, mapping: String, on: String) =
            baseModule(id, (os.pwd / id).toString, id, interProjectDeps = Seq(InterProjectDependencyExport(on, mapping)))
        val build = new SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(
            baseModule("a", (os.pwd / "a").toString, "a", externalDeps = Seq(annotations)),
            module("b", "compile->compile;provided->provided", on = "a"),
            module("c", "compile->compile;provided->provided", on = "b"),
            module("d", "compile->compile", on = "a")
        ))
        val compileOnly = build.moduleGroups.map(g => g.builderVarName -> g.jvmModule.compileOnlyDeps.map(_.name)).toMap
        assertEquals(compileOnly, Map("a" -> Seq("annotations"), "b" -> Seq("annotations"), "c" -> Seq("annotations"), "d" -> Seq.empty))
    }

    test("provided dependencies are on the test classpath when the test framework comes from another project") {
        def dependency(name: String, configuration: Option[String]) =
            DependencyExport("org.example", name, "1.0.0", Map.empty, configuration, Seq.empty, crossVersion = "none")
        val modules = new SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(
            baseModule("testkit", (os.pwd / "testkit").toString, "testkit", externalDeps = Seq(dependency("testlib", None))),
            baseModule("a", (os.pwd / "a").toString, "a", externalDeps = Seq(dependency("hadoop", Some("provided"))),
                interProjectDeps = Seq(InterProjectDependencyExport("testkit", "test"))),
            baseModule("b", (os.pwd / "b").toString, "b", externalDeps = Seq(dependency("hadoop", Some("provided"))))
        )).moduleGroups.map(g => g.builderVarName -> g.jvmModule).toMap
        assertEquals(modules("a").testDeps.map(_.name), Seq("hadoop"))
        assertEquals(modules("b").testDeps, Seq.empty)
    }

    test("optional dependencies are not passed on") {
        def library(name: String, configurations: String) =
            DependencyExport("org.example", name, "1.0.0", Map.empty, Some(configurations), Seq.empty, crossVersion = "none")
        val deps = Seq(library("integration", "optional"), library("both", "compile;optional"), library("testlib", "test"))
        val build = new SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(
            baseModule("a", (os.pwd / "a").toString, "a", externalDeps = deps),
            baseModule("b", (os.pwd / "b").toString, "b",
                interProjectDeps = Seq(InterProjectDependencyExport("a", "compile->compile;provided->provided")))
        ))
        val modules = build.moduleGroups.map(g => g.builderVarName -> g.jvmModule).toMap
        assertEquals(modules("a").deps.map(_.name), Seq("both"))
        assertEquals(modules("a").compileOnlyDeps.map(_.name), Seq("integration"))
        assertEquals(modules("a").testDeps.map(_.name), Seq("testlib", "integration"))
        assertEquals(modules("b").compileOnlyDeps, Seq.empty)
    }

    test("generated resources of any type are copied to their own directory") {
        val root = os.temp.dir()
        val managed = root / "target/resource_managed/main"
        os.write(managed / "i18n/en.ser", Array[Byte](-1, 0, 1), createFolders = true)
        val pe = baseModule("core", root.toString, "core")
        val plan = GeneratedSources.plan(Seq(GeneratedSources.Group("core", root, Seq(pe.withMain(_.copy(
            managedResourceDirs = Seq(managed.toString), managedResources = Seq((managed / "i18n/en.ser").toString)))))))
        val dir = root / "resources_generated/main"
        assertEquals(plan.dirs, Map(GeneratedSources.Key("core", "3.3.5", "compile", isResource = true) -> dir))
        assertEquals(plan.copies, Map(dir / "i18n/en.ser" -> managed / "i18n/en.ser"))
    }

    test("generated properties that differ only in their timestamp are the same") {
        def mainDirs(properties: String*) = {
            val root = os.temp.dir()
            val exports = properties.zipWithIndex.map { (content, i) =>
                val managed = root / s"p$i" / "target/resource_managed/main"
                os.write(managed / "app.properties", content, createFolders = true)
                val pe = baseModule(s"p$i", (root / s"p$i").toString, "app")
                pe.withMain(_.copy(managedResourceDirs = Seq(managed.toString),
                    managedResources = Seq((managed / "app.properties").toString)))
            }
            GeneratedSources.plan(Seq(GeneratedSources.Group("app", root, exports))).dirs.values.toSet.size
        }
        assertEquals(mainDirs("#Wed Dec 30 17:49:02 CET 2026\nversion=1\n", "#Wed Dec 30 17:49:03 CET 2026\nversion=1\n"), 1)
        assertEquals(mainDirs("#Wed Dec 30 17:49:02 CET 2026\nversion=1\n", "#Wed Dec 30 17:49:02 CET 2026\nversion=2\n"), 2)
    }

    private def dep(org: String, name: String, configurations: Option[String], excludes: Seq[DependencyExcludeExport] = Seq.empty) =
        DependencyExport(org, name, "1.0", Map.empty, configurations, excludes, crossVersion = "none")

    test("maps provided dependencies, annotation processors and exclusions") {
        val module = baseModule(
            "app", (os.pwd / "app").toString, "app",
            externalDeps = Seq(
                dep("com.x", "lib", None, Seq(DependencyExcludeExport("com.y", "bad"), DependencyExcludeExport("com.z", "*"))),
                dep("jakarta.servlet", "jakarta.servlet-api", Some("provided")),
                dep("org.projectlombok", "lombok", Some("provided->default(compile)")),
                dep("com.x", "testlib", Some("test"))
            )
        )
        val build = SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(module))
        val m = build.moduleGroups.head.concreteModules.head.module
        assertEquals(m.deps.map(_.formatted), Seq("com.x:lib:1.0,exclude=com.y%bad,exclude=com.z%*"))
        assertEquals(m.compileOnlyDeps.map(_.name), Seq("jakarta.servlet-api", "lombok"))
        assertEquals(m.annotationProcessorDeps.map(_.name), Seq("lombok"))
        assertEquals(m.testDeps.map(_.name), Seq("testlib", "jakarta.servlet-api"))

        val pkl = DederPklRenderer.render(build)
        assert(pkl.contains("compileOnlyDeps {\n      \"jakarta.servlet:jakarta.servlet-api:1.0\""), pkl)
        assert(pkl.contains("javacAnnotationProcessorDeps {\n      \"org.projectlombok:lombok:1.0\""), pkl)
    }

    test("cross-version modules keep a provided dependency of one version in that version") {
        val base = (os.pwd / "lib").toString
        val (common, only213) = (dep("com.x", "common", Some("provided")), dep("com.x", "only213", Some("provided")))
        val build = SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(
            baseModule("lib", base, "lib", "2.13.16", externalDeps = Seq(common, only213)),
            baseModule("lib", base, "lib", "3.3.6", externalDeps = Seq(common))
        ))
        val pkl = DederPklRenderer.render(build)
        val expected =
            """        compileOnlyDeps {
              |          "com.x:common:1.0"
              |          when (sv == "2.13.16") {
              |            "com.x:only213:1.0"
              |          }
              |        }""".stripMargin
        assert(pkl.contains(expected), pkl)
    }

    test("formats cross versions of the other Scala, and of the full Scala version") {
        def format(crossVersion: String, scalaVersion: String, platform: Option[String] = None) =
            SbtProjectAnalyzer.formatDependency(
                DependencyExport("com.x", "lib", "1.0", Map.empty, None, Seq.empty, crossVersion, platform), scalaVersion)
        assertEquals(format("for3Use2_13", "3.3.6"), "com.x:lib_2.13:1.0")
        assertEquals(format("for3Use2_13", "3.3.6", Some("ScalaJS")), "com.x:lib_sjs1_2.13:1.0")
        assertEquals(format("for3Use2_13", "2.12.21"), "com.x::lib:1.0")
        assertEquals(format("for3Use2_13", "2.13.18", Some("ScalaJS")), "com.x::lib::1.0")
        assertEquals(format("for2_13Use3", "2.13.18"), "com.x:lib_3:1.0")
        assertEquals(format("for2_13Use3", "3.3.6"), "com.x::lib:1.0")
        assertEquals(format("patch", "2.12.21"), "com.x:::lib:1.0")
    }

    test("dependencies keep their classifier") {
        def artifact(classifier: Option[String], extension: String = "jar") =
            DependencyArtifactExport("server", extension, extension, classifier)
        def formatted(artifacts: DependencyArtifactExport*) = DependencyExport(
            organization = "org.example", name = "server", revision = "1.0.0", extraAttributes = Map.empty,
            configurations = Some("test"), excludes = Seq.empty, crossVersion = "binary", artifacts = artifacts
        ).splitByArtifact.map(SbtProjectAnalyzer.formatDependency(_, "2.13.18"))
        assertEquals(formatted(), Seq("org.example::server:1.0.0"))
        assertEquals(formatted(artifact(Some("tests"))), Seq("org.example::server:1.0.0,classifier=tests"))
        assertEquals(formatted(artifact(None), artifact(Some("tests"))), Seq("org.example::server:1.0.0", "org.example::server:1.0.0,classifier=tests"))
        assertEquals(formatted(artifact(Some("dist"), "zip")), Seq("org.example::server:1.0.0,classifier=dist,type=zip,ext=zip"))
        // withSources()
        assertEquals(formatted(artifact(None), artifact(Some("sources"))), Seq("org.example::server:1.0.0"))
    }

    test("a Scala.js project outside of a js directory is on the js platform") {
        val base = (os.pwd / "dom").toString
        val options = Seq("-P:scalajs:mapSourceURI:file:/x->https://y", "-P:scalajs:nowarnGlobalExecutionContext")
        val js = baseModule("dom", base, "dom", externalDeps = Seq(scalajsLib), scalacOptions = options,
            plugins = Seq("org.scalajs.sbtplugin.ScalaJSPlugin"))
        val module = SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(js)).moduleGroups.head.concreteModules.head
        assertEquals(module.platform, "js")
        assertEquals(module.module.scalaJsVersion, Some("1.0.0"))
        assertEquals(module.module.scalacOptions, Seq("-P:scalajs:nowarnGlobalExecutionContext"))
        // e.g. an sbt plugin or a linker, it only uses a library of Scala.js
        val jvm = baseModule("tool", base, "tool", externalDeps = Seq(scalajsLib.copy(name = "scalajs-linker")))
        assertEquals(SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(jvm)).moduleGroups.head.concreteModules.head.platform, "main")
    }

    test("generated sources are added to the modules, projects with the same files share a directory") {
        val root = os.temp.dir()
        def project(platform: String, version: String, content: String) = {
            val base = root / "core" / s".$platform"
            val managed = base / "target" / version / "src_managed/main"
            os.write(managed / "x/Gen.scala", content, createFolders = true)
            val pe = baseModule(s"core$platform", base.toString, "core", version)
            pe.withMain(_.copy(
                managedSourceDirs = Seq(managed.toString), managedSources = Seq((managed / "x/Gen.scala").toString)))
        }
        def plan(projects: ExportedProjectExportFile*) = GeneratedSources.plan(Seq(GeneratedSources.Group("core", root / "core", projects)))
        def dirs(plan: GeneratedSources) = plan.dirs.toSeq
            .map((k, dir) => (k.projectId, k.scalaVersion, dir.relativeTo(root / "core/src_generated/main").toString)).sorted

        val perVersion = plan(project("jvm", "2.13.18", "a"), project("js", "2.13.18", "a"), project("jvm", "3.3.6", "b"))
        assertEquals(dirs(perVersion), Seq(
            ("corejs", "2.13.18", "scala-2.13"), ("corejvm", "2.13.18", "scala-2.13"), ("corejvm", "3.3.6", "scala-3")))
        // the shared file is copied once
        assertEquals(perVersion.copies.keys.toSeq.map(_.relativeTo(root / "core").toString).sorted, Seq(
            "src_generated/main/scala-2.13/x/Gen.scala", "src_generated/main/scala-3/x/Gen.scala"))

        os.remove.all(root / "core")
        assertEquals(dirs(plan(project("jvm", "2.13.18", "a"), project("jvm", "3.3.6", "a"))).map(_._3), Seq("", ""))
        os.remove.all(root / "core")
        assertEquals(dirs(plan(project("jvm", "3.3.6", "a"), project("js", "3.3.6", "b"))).map(_._3),
            Seq("js-scala-3", "jvm-scala-3"))
    }

    test("compiler plugins for tests are not used in the main module") {
        val base = (os.pwd / "dom").toString
        def plugin(name: String, configuration: String) =
            DependencyExport("com.x", name, "1.0", Map.empty, Some(configuration), Seq.empty, "full", None)
        val pe = baseModule("dom", base, "dom", externalDeps = Seq(
            plugin("everywhere", "plugin->default(compile)"), plugin("only-tests", "scala-js-test-plugin")))
        val pkl = DederPklRenderer.render(SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(pe)))
        val (main, test) = pkl.splitAt(pkl.indexOf("testTemplate"))
        assert(main.contains("everywhere") && !main.contains("only-tests"), pkl)
        // added to the inherited ones
        assert(test.contains("scalacPluginDeps {") && test.contains("only-tests") && !test.contains("everywhere"), pkl)
    }

    test("a projectMatrix is one cross module, in the directory with its sources") {
        val root = os.pwd / "tmp" / "sbt-project-analyzer-suite" / "matrix"
        val nativeLib = scalanativeLib
        withDirs(Seq(root / "lib/src/main/scala", root / "lib/src/main/scalajs", root / "lib/js-native/src/main/scala")) {
            def row(id: String, version: String, platform: String, name: String = "lib", source: String = "lib") = {
                val dirs = Seq("src/main/scala", s"src/main/scala$platform", "js-native/src/main/scala")
                    .filter(d => platform != "jvm" || !d.startsWith("js-native"))
                val (plugins, libs) = platform match {
                    case "js"     => (Seq("org.scalajs.sbtplugin.ScalaJSPlugin"), Seq(scalajsLib))
                    case "native" => (Seq("scala.scalanative.sbtplugin.ScalaNativePlugin"), Seq(nativeLib))
                    case _        => (Seq.empty, Seq.empty)
                }
                baseModule(id, (root / ".sbt/matrix" / id).toString, name, version, plugins = plugins, externalDeps = libs,
                    sourceDirs = dirs.map(d => (root / source / os.SubPath(d)).toString))
            }
            val rows = Seq(row("lib", "3.3.8", "jvm"), row("libJS", "3.3.8", "js"), row("libJS3_8", "3.8.4", "js"))
            val build = SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq.from(rows))
            val group = build.moduleGroups match { case Seq(g) => g; case gs => fail(s"${gs.map(_.root)}") }
            assertEquals(os.Path(group.root, os.pwd), root / "lib")
            assertEquals(group.crossScalaVersions.sorted, Seq("3.3.8", "3.8.4"))
            assertEquals(concreteModule(group, "3.3.8", "main").module.sources, Seq.empty)
            assertEquals(concreteModule(group, "3.8.4", "js").module.sources.sorted,
                Seq("js-native/src/main/scala", "src/main/scalajs"))
            // JVM is only on 3.3.8
            assert(DederPklRenderer.render(build).contains("if (sv == \"3.8.4\") List(m.js, m.js_test) else List("))

            // custom axes: the same platform and Scala version twice
            val custom = SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(row("libA", "3.3.8", "jvm"), row("libB", "3.3.8", "jvm")))
            assertEquals(custom.moduleGroups.map(_.builderVarName).sorted, Seq("libA", "libB"))
        }
    }

    test("dependencies of custom configurations are left out") {
        val configurations = Seq(None, Some("compile->compile;test->test"), Some("optional"), Some("javafmtRuntime"), Some("it"))
        val deps = configurations.zipWithIndex.map((c, i) => dep("com.x", s"lib$i", c))
        val native = DependencyExport(
            "org.scala-native", "test-interface-sbt-defs", "0.5.12", Map.empty, None, Seq.empty, "binary", Some("ScalaNative"))
        val pe = baseModule("lib", (os.pwd / "lib").toString, "lib", externalDeps = deps ++ Seq(native))
        val pkl = DederPklRenderer.render(SbtProjectAnalyzer(noopLogger).analyze(IndexedSeq(pe)))
        assertEquals(Seq("lib0", "lib2", "lib3", "lib4").filter(pkl.contains), Seq("lib0", "lib2"))
        assert(pkl.contains("org.scala-native::test-interface-sbt-defs::0.5.12"), pkl)
    }

    test("modules can depend on another version of the same binary Scala version") {
        def lib(version: String) = baseModule("lib", (os.pwd / "lib").toString, "lib", version)
        def targetVersion(appVersion: String) = {
            val app = baseModule("app", (os.pwd / "app").toString, "app", appVersion,
                interProjectDeps = Seq(InterProjectDependencyExport("lib", "default")))
            val build = SbtProjectAnalyzer(noopLogger).analyze(
                IndexedSeq(lib("2.12.21"), lib("2.13.18"), lib("3.3.9"), lib("3.8.4"), app))
            val group = build.moduleGroups.find(_.builderVarName == "app").get
            concreteModule(group, appVersion, "main").module.moduleDeps.map(_.targetScalaVersion.get)
        }
        assertEquals(targetVersion("3.10.1"), Seq("3.8.4"))
        assertEquals(targetVersion("3.7.0"), Seq("3.3.9"))
        assertEquals(targetVersion("3.3.1"), Seq("3.3.9"))
        assertEquals(targetVersion("2.13.16"), Seq("2.13.18"))
        assertEquals(targetVersion("2.11.12"), Seq.empty)
    }
}
