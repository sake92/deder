package ba.sake.deder.cli

import ba.sake.tupson.JsonRW

enum LogLevel derives JsonRW:
  case ERROR, WARNING, INFO, DEBUG, TRACE
