package {{package}}

@main def run(): Unit =
  println(greeting("Deder"))

def greeting(name: String): String =
  s"Hello, $name!"
