package dev.josueamaya.pourline.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Los vectores hex se calcularon de forma independiente (script Python), no con este código. */
class ProtocolTest {

  private fun hex(s: String): ByteArray =
    s.split(" ").filter { it.isNotBlank() }.map { it.toInt(16).toByte() }.toByteArray()

  @Test
  fun `crc16 modbus matches the standard check value`() {
    assertEquals(0x4B37, Crc16Modbus.compute("123456789".encodeToByteArray()))
  }

  @Test
  fun `commands encode to the expected bytes`() {
    assertArrayEquals(hex("a5 5a 03 0d 00 02 00 00 7b fc"), ScaleCommands.tare().encode())
    assertArrayEquals(hex("a5 5a 03 02 00 01 01 18 67"), ScaleCommands.startTimer().encode())
    assertArrayEquals(hex("a5 5a 02 05 00 00 5a 51"), ScaleCommands.read(Cmd.BATTERY).encode())
  }

  @Test
  fun `weight frame is decoded in grams`() {
    val frames = FrameDecoder().feed(hex("a5 5a 01 01 00 09 00 00 00 b9 00 17 00 2a 00 8e 50"))
    val msg = ScaleMessageParser().parse(frames.single()) as ScaleMessage.Weight
    assertTrue(frames.single().crcValid)
    assertEquals(18.5, msg.weight, 0.0001)
    assertEquals(2.3, msg.flowRate, 0.0001)
    assertEquals(42, msg.seconds)
    assertFalse(msg.outOfRange)
  }

  @Test
  fun `negative weight and flow are signed`() {
    val frame = FrameDecoder().feed(hex("a5 5a 01 01 00 08 ff ff ff f4 ff fb 00 00 35 ec")).single()
    val msg = ScaleMessageParser().parse(frame) as ScaleMessage.Weight
    assertEquals(-1.2, msg.weight, 0.0001)
    assertEquals(-0.5, msg.flowRate, 0.0001)
  }

  @Test
  fun `weight uses ounce scale after unit change`() {
    val parser = ScaleMessageParser()
    parser.parse(Frame(Op.READ, Cmd.WEIGHT_UNIT, byteArrayOf(1)))
    val msg = parser.parse(Frame(Op.NOTIFY, Cmd.WEIGHT, hex("00 00 00 b9 00 17 00 2a"))) as ScaleMessage.Weight
    assertEquals(WeightUnit.OUNCES, msg.unit)
    assertEquals(1.85, msg.weight, 0.0001)
  }

  @Test
  fun `a unit write confirmed only by its ack changes the weight unit`() {
    val weight = Frame(Op.NOTIFY, Cmd.WEIGHT, hex("00 00 00 b9 00 17 00 2a"))
    val parser = ScaleMessageParser()

    parser.onSent(ScaleCommands.setWeightUnit(WeightUnit.OUNCES))
    assertEquals("hasta el Ack sigue en gramos", WeightUnit.GRAMS, (parser.parse(weight) as ScaleMessage.Weight).unit)
    parser.parse(Frame(Op.WRITE, Cmd.WEIGHT_UNIT, byteArrayOf(1)))
    assertEquals(WeightUnit.OUNCES, (parser.parse(weight) as ScaleMessage.Weight).unit)

    parser.onSent(ScaleCommands.setWeightUnit(WeightUnit.GRAMS))
    parser.parse(Frame(Op.WRITE, Cmd.WEIGHT_UNIT, byteArrayOf(0)))
    assertEquals("un Ack de error no la cambia", WeightUnit.OUNCES, (parser.parse(weight) as ScaleMessage.Weight).unit)
    parser.parse(Frame(Op.WRITE, Cmd.WEIGHT_UNIT, byteArrayOf(1)))
    assertEquals("un Ack sin escritura pendiente no la cambia", WeightUnit.OUNCES, (parser.parse(weight) as ScaleMessage.Weight).unit)
  }

  @Test
  fun `decoder splits concatenated frames and buffers partial ones`() {
    val battery = hex("a5 5a 02 05 00 02 00 57 95 5d")
    val model = hex("a5 5a 02 13 00 06 54 45 53 30 31 37 fa 50")
    val stream = hex("00 ff") + battery + model
    val decoder = FrameDecoder()

    val first = decoder.feed(stream.copyOfRange(0, 15)) // battery completa + 3 bytes de model
    assertEquals(1, first.size)
    assertEquals(ScaleMessage.Battery(percent = 87, status = 0), ScaleMessageParser().parse(first[0]))

    val second = decoder.feed(stream.copyOfRange(15, stream.size))
    assertEquals(
      ScaleMessage.Model(ScaleModel.DOT, "TES017"),
      ScaleMessageParser().parse(second.single()),
    )
  }

  @Test
  fun `write responses are acks`() {
    val frame = FrameDecoder().feed(hex("a5 5a 03 0d 00 01 01 0c 64")).single()
    assertEquals(ScaleMessage.Ack(Cmd.TARE, success = true), ScaleMessageParser().parse(frame))
  }

  @Test
  fun `bad crc is flagged but frame is kept`() {
    val frame = FrameDecoder().feed(hex("a5 5a 02 05 00 02 00 57 00 00")).single()
    assertFalse(frame.crcValid)
  }

  @Test
  fun `round trip through encoder and decoder`() {
    val original = ScaleCommands.setDeviceName("Mi DOT")
    assertEquals(original, FrameDecoder().feed(original.encode()).single())
  }

  @Test
  fun `advertisement identifies the model`() {
    assertEquals(ScaleModel.DOT, AdvertisementInfo.parse(hex("01 01 02"))?.model)
    assertEquals(ScaleModel.ESPRO, AdvertisementInfo.parse(hex("02 03"))?.model)
    assertEquals(null, AdvertisementInfo.parse(hex("05 01")))
  }

  @Test
  fun `standby time writes the seconds in big endian followed by two zeros`() {
    assertArrayEquals(hex("a5 5a 03 16 00 04 01 2c 00 00 17 e2"), ScaleCommands.setStandbyTime(5).encode())
    assertArrayEquals(hex("a5 5a 03 16 00 04 00 3c 00 00 2e e2"), ScaleCommands.setStandbyTime(1).encode())
    assertArrayEquals(hex("a5 5a 03 16 00 04 17 34 00 00 58 66"), ScaleCommands.setStandbyTime(99).encode())
  }

  @Test
  fun `standby time outside 1 to 99 minutes is rejected`() {
    for (minutes in listOf(0, 100, -1)) {
      try {
        ScaleCommands.setStandbyTime(minutes)
        fail("setStandbyTime($minutes) debía lanzar")
      } catch (expected: IllegalArgumentException) {
        // esperado
      }
    }
  }

  @Test
  fun `forget device is an empty write of 0x1A`() {
    assertArrayEquals(hex("a5 5a 03 1a 00 00 60 61"), ScaleCommands.forgetDevice().encode())
  }

  @Test
  fun `power off is an empty write of 0x0B`() {
    assertArrayEquals(hex("a5 5a 03 0b 00 00 65 31"), ScaleCommands.powerOff().encode())
  }

  @Test
  fun `the handshake also reads serial number, sound, sensitivity and standby time`() {
    val cmds = listOf(
      Cmd.BATTERY, Cmd.MODEL, Cmd.BREW_MODE, Cmd.TIMER, Cmd.PRECISION, Cmd.DEVICE_NAME, Cmd.WEIGHT_UNIT,
      Cmd.FIRMWARE_VERSION, Cmd.SERIAL_NUMBER, Cmd.SOUND, Cmd.SENSITIVITY, Cmd.STANDBY_TIME,
    )
    assertEquals(cmds, ScaleCommands.handshake.map { it.cmd })
    assertTrue(ScaleCommands.handshake.all { it.op == Op.READ && it.payload.isEmpty() })
  }
}
