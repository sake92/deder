package ba.sake.deder.bsp

import java.net.{StandardProtocolFamily, UnixDomainSocketAddress}
import java.nio.channels.{Channels, ServerSocketChannel, SocketChannel}
import java.nio.file.Files

class UninterruptibleOutputStreamSuite extends munit.FunSuite {

  test("a write from an interrupted thread keeps the connection open, and the thread stays interrupted") {
    val dir = Files.createTempDirectory("dbsp")
    val address = UnixDomainSocketAddress.of(dir.resolve("s"))
    val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(address)
    val client = SocketChannel.open(address)
    val accepted = server.accept()
    val out = UninterruptibleOutputStream(Channels.newOutputStream(accepted))
    try {
      Thread.currentThread().interrupt()
      out.write("one".getBytes)
      assert(Thread.interrupted(), "the interrupt was lost")
      assert(accepted.isOpen)
      out.write("two".getBytes)
      assertEquals(new String(Channels.newInputStream(client).readNBytes(6)), "onetwo")
    } finally {
      Thread.interrupted()
      out.close()
      client.close()
      server.close()
      Files.deleteIfExists(address.getPath)
      Files.delete(dir)
    }
  }
}
