package ba.sake.deder.tooling

import ba.sake.tupson.{*, given}
import ba.sake.deder.{RequestState, ServerNotification}

/** The JSON Schemas in tooling-protocol/ define the Deder Tooling Protocol: the server's wire types must match them. */
class ToolingSchemaSuite extends munit.FunSuite {

  private val schemaDir = os.pwd / "tooling-protocol"

  private val schemas: Map[String, Json.Obj] =
    os.list(schemaDir)
      .filter(_.ext == "json")
      .map { file =>
        val schema = os.read(file).parseJson[Json] match {
          case obj: Json.Obj => obj
          case other         => fail(s"${file.last} is not a JSON object")
        }
        file.baseName -> schema
      }
      .toMap

  private def field(obj: Json.Obj, name: String): Option[Json] = obj match {
    case Json.Obj(fields) => fields.get(name)
  }

  private def strings(json: Option[Json]): Seq[String] = json match {
    case Some(Json.Arr(items)) => items.collect { case Json.Str(s) => s }
    case _                     => Seq.empty
  }

  private def schema(name: String): Json.Obj =
    schemas.getOrElse(name, fail(s"no schema $name.json in tooling-protocol/"))

  private def properties(name: String): Map[String, Json] = field(schema(name), "properties") match {
    case Some(Json.Obj(props)) => props.toMap
    case _                     => fail(s"$name.json has no properties")
  }

  /** The keys of a value as the server writes it. */
  private def writtenKeys[T: JsonRW](value: T): Set[String] = value.toJson().parseJson[Json] match {
    case Json.Obj(fields) => fields.keySet.toSet
    case other            => fail(s"not written as an object: ${other.toJson()}")
  }

  private def assertMatches[T: JsonRW](schemaName: String, value: T)(using munit.Location): Unit =
    assertEquals(writtenKeys(value), properties(schemaName).keySet, s"fields of $schemaName")

  test("every object schema lists all its properties as required; optional ones are nullable, arrays never") {
    val objectSchemas = schemas.filter((_, s) => field(s, "type").contains(Json.Str("object")))
    assert(objectSchemas.nonEmpty)
    for (name, s) <- objectSchemas do
      val props = properties(name)
      assertEquals(strings(field(s, "required")).toSet, props.keySet, s"required of $name")
      for (prop, p) <- props do
        val isNullableArray = p match {
          case Json.Obj(fs) => strings(fs.get("type")).toSet == Set("array", "null")
          case _            => false
        }
        assert(!isNullableArray, s"$name.$prop: arrays are never null")
  }

  test("the index lists every schema") {
    val indexed = field(schema("tooling-protocol"), "$defs") match {
      case Some(Json.Obj(defs)) => defs.keySet.toSet
      case _                    => fail("tooling-protocol.json has no $defs")
    }
    assertEquals(indexed, schemas.keySet - "tooling-protocol")
  }

  test("every $ref points to a schema") {
    val refPattern = """"\$ref"\s*:\s*"([^"]+)\.json"""".r
    for (name, s) <- schemas do
      for m <- refPattern.findAllMatchIn((s: Json).toJson()) do
        assert(schemas.contains(m.group(1)), s"$name.json refers to missing ${m.group(1)}.json")
  }

  test("params match their schemas") {
    assertMatches("TasksListParams", TasksListParams(Some("m")))
    assertMatches("TasksPlanParams", TasksPlanParams("compile", Seq("m")))
    assertMatches("TasksRunParams", TasksRunParams("compile", Seq("m"), Seq("a")))
    assertMatches("RequestIdParams", RequestIdParams("r"))
    assertMatches("RequestsHistoryParams", RequestsHistoryParams(Some(1)))
    assertMatches("RequestsOutputParams", RequestsOutputParams("r", Some(0)))
  }

  test("results match their schemas") {
    val jvm = JvmInfoDto("21", "vendor", "os", "arch", 8, 1, 2)
    assertMatches("JvmInfo", jvm)
    assertMatches("ServerInfo", ServerInfoDto("1", "1.0", "/p", 1, "t", 1, 1, 0, true, Some("e"), jvm))
    assertMatches("Module", ModuleDto("m", "scala", "m", Seq("c"), Some("3"), Some("1"), Some("0.5")))
    assertMatches("Task", TaskDto("compile", "d", "c", "standard", Seq("scala"), false, Some("p")))
    assertMatches("Plan", PlanDto(Seq(Seq("m.compile"))))
    assertMatches("RunResult", RunResultDto("r"))
    val lock = LockProgressDto(1, 2, Some("m.compile"), Some("r"))
    assertMatches("LockProgress", lock)
    val stages = StageProgressDto(1, 2, Seq("a"), Seq("b"), Seq("c"), Seq("d"), Seq("e"))
    assertMatches("StageProgress", stages)
    val outcome = OutcomeDto("m", true, Some("e"), false)
    assertMatches("Outcome", outcome)
    val finished = FinishedDto(1, true, Some("e"), Seq(outcome), Some("s"))
    assertMatches("Finished", finished)
    assertMatches("Request", RequestDto("r", "cli", "compile", Seq("m"), "t", "QUEUED", Some(lock), Some(stages), Some(finished)))
    assertMatches("OutputPage", OutputPageDto(Seq.empty, 0, false, false))
    assertMatches("CancelResult", CancelResultDto(true))
    val durations = DurationStatsDto(1, 2, 3, 4, 5, 6)
    assertMatches("DurationStats", durations)
    assertMatches("TaskStats", TaskStatsDto("compile", 1, 1, 0, Some("e"), durations))
    assertMatches("Cache", CacheDto("c", 1, 1, 1, 0.5, 0))
    assertMatches("PurgeResult", PurgeResultDto(1, 1))
    assertMatches("Plugin", PluginDto("p", true, Some("e"), Seq("t")))
  }

  test("output entries match their schemas, and kinds are the schema names") {
    val entries: Seq[OutputEntry] = Seq(
      OutputEntry.Output(0, "t", "x"),
      OutputEntry.Log(0, "t", "INFO", Some("m"), "x"),
      OutputEntry.TaskProgress(0, "t", "m", "compile", 1, 2),
      OutputEntry.CompileStarted(0, "t", "m", Seq("a")),
      OutputEntry.CompileDiagnostic(0, "t", "m", "ERROR", Some("a"), Some(1), Some(1), "x"),
      OutputEntry.CompileFinished(0, "t", "m", 0, 0),
      OutputEntry.RunSubprocess(0, "t", Seq("java"), Map("A" -> "1"), false),
      OutputEntry.RequestFinished(0, "t", true)
    )
    val mapping = field(schema("OutputEntry"), "discriminator") match {
      case Some(Json.Obj(d)) =>
        d.get("mapping") match {
          case Some(Json.Obj(m)) => m.keySet.toSet
          case _                 => fail("OutputEntry.json has no discriminator mapping")
        }
      case _ => fail("OutputEntry.json has no discriminator")
    }
    val kinds = entries.map { entry =>
      val json = entry.toJson().parseJson[Json]
      val kind = json match {
        case Json.Obj(fields) => fields.get("kind").collect { case Json.Str(k) => k }.getOrElse(fail("no kind"))
        case _                => fail("not an object")
      }
      assertEquals(writtenKeys(entry) - "kind", properties(kind).keySet, s"fields of $kind")
      kind
    }
    // with one sample per case, this also catches a new OutputEntry case without a schema
    assertEquals(kinds.toSet, mapping, "every kind has a schema, every schema a kind")
  }

  test("enums match their schemas") {
    def values(name: String): Seq[String] = strings(field(schema(name), "enum"))
    assertEquals(values("RequestState"), RequestState.values.toSeq.map(_.toString))
    assertEquals(values("LogLevel"), ServerNotification.LogLevel.values.toSeq.map(_.toString))
    assertEquals(values("Severity"), Seq("ERROR", "WARNING", "INFO"))
  }
}
