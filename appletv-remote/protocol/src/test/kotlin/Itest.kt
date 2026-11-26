import de.atvremote.protocol.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking

// Pairs with tools/fake_atv.py, reconnects with pair-verify and sends buttons.
fun main(args: Array<String>) = runBlocking {
    val port = args.getOrNull(0)?.toInt() ?: 49153
    val pin = args.getOrNull(1) ?: "1111"
    val identity = Identity.create()
    val c1 = CompanionClient("127.0.0.1", port, identity, "Test Handy") { println(it) }
    c1.connect()
    c1.startPairing()
    val creds = c1.finishPairing(pin)
    println("PAIR OK atvId=${String(creds.atvId)} ltpk=${creds.atvLtpk.size}B")
    c1.close()

    val c2 = CompanionClient("127.0.0.1", port, identity, "Test Handy") { println(it) }
    c2.connect()
    c2.verify(creds)
    println("VERIFY OK")
    c2.startSession()
    println("SESSION OK")
    c2.hid(HidCommand.Select, true); c2.hid(HidCommand.Select, false)
    val r = c2.request("_hidC", mapOf("_hBtS" to 1, "_hidC" to HidCommand.Menu.code))
    println("HID response: $r")
    delay(300)
    c2.close()
    println("ALL OK")
}
