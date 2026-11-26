package de.atvremote.app

import android.content.Context
import android.hardware.ConsumerIrManager
import de.atvremote.protocol.HidCommand

/** All buttons of the on-screen remote. */
enum class RemoteKey(val hid: HidCommand?, val irWhite: Int?, val irAlu: Int?) {
    UP(HidCommand.Up, 0x0B, 0x0B),
    DOWN(HidCommand.Down, 0x0D, 0x0D),
    LEFT(HidCommand.Left, 0x08, 0x08),
    RIGHT(HidCommand.Right, 0x07, 0x07),
    SELECT(HidCommand.Select, 0x04, 0x5D),
    MENU(HidCommand.Menu, 0x02, 0x02),
    PLAY_PAUSE(HidCommand.PlayPause, 0x04, 0x5E),
    HOME(HidCommand.Home, null, null),
    VOL_UP(HidCommand.VolumeUp, null, null),
    VOL_DOWN(HidCommand.VolumeDown, null, null),
    POWER(HidCommand.Sleep, null, null);

    fun irCode(aluminium: Boolean) = if (aluminium) irAlu else irWhite
}

/**
 * Sends Apple Remote IR frames (NEC timing, 38 kHz) through the phone's IR blaster.
 * Frame bytes (LSB first): 0xEE 0x87 <command> <remote id>.
 * Pairing uses the header 0xE0 0x87 (like holding Menu + Right on a real remote).
 */
class IrBlaster(context: Context) {
    private val ir = context.getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager

    val available: Boolean get() = try { ir?.hasIrEmitter() == true } catch (_: Exception) { false }

    private val frequency: Int by lazy {
        val ranges = try { ir?.carrierFrequencies } catch (_: Exception) { null }
        if (ranges.isNullOrEmpty() || ranges.any { 38000 in it.minFrequency..it.maxFrequency }) 38000
        else ranges.first().minFrequency
    }

    private fun frame(b0: Int, b1: Int, cmd: Int, id: Int): IntArray {
        val p = ArrayList<Int>(68)
        p += 9000; p += 4500
        for (byte in intArrayOf(b0, b1, cmd, id)) {
            for (bit in 0 until 8) {
                p += 560
                p += if ((byte shr bit) and 1 == 1) 1690 else 560
            }
        }
        p += 560
        return p.toIntArray()
    }

    private val repeatFrame = intArrayOf(9000, 2250, 560)

    private fun transmit(pattern: IntArray): Boolean = try {
        ir?.transmit(frequency, pattern); true
    } catch (_: Exception) { false }

    fun sendCommand(cmd: Int, remoteId: Int) = transmit(frame(0xEE, 0x87, cmd, remoteId and 0xFF))
    fun sendRepeat() = transmit(repeatFrame)

    /** Pair this remote ID with the Apple TV (same as Menu + Right for 6 s). */
    fun pair(remoteId: Int): Boolean {
        var ok = true
        repeat(3) { ok = ok && transmit(frame(0xE0, 0x87, 0x03, remoteId and 0xFF)); Thread.sleep(60) }
        return ok
    }

    /** Unpair (same as Menu + Left for 6 s). */
    fun unpair(remoteId: Int): Boolean {
        var ok = true
        repeat(3) { ok = ok && transmit(frame(0xE0, 0x87, 0x08, remoteId and 0xFF)); Thread.sleep(60) }
        return ok
    }
}
