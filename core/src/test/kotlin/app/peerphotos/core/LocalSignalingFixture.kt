package app.peerphotos.core

import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch

/** Starts the production Android LAN signaling server for real-browser tests. */
object LocalSignalingFixture {
    @JvmStatic fun main(args: Array<String>) {
        val server = LocalSignalingServer(InetSocketAddress("127.0.0.1", 0))
        Runtime.getRuntime().addShutdownHook(Thread { server.close() })
        println("READY ws://127.0.0.1:${server.awaitPort()}/v1"); System.out.flush()
        CountDownLatch(1).await()
    }
}
