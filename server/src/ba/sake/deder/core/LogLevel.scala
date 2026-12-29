package ba.sake.deder.core

import ba.sake.tupson.JsonRW

enum LogLevel derives JsonRW:
  case ERROR, WARNING, INFO, DEBUG, TRACE
