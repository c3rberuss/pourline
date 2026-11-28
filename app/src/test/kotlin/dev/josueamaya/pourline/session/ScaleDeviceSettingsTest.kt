package dev.josueamaya.pourline.session

import dev.josueamaya.pourline.protocol.ScaleMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Las funciones puras de los ajustes de la báscula (SPEC-013 §3.1, §3.6). */
class ScaleDeviceSettingsTest {

  @Test
  fun `standby minutes are the seconds divided by sixty and the second value does not matter`() {
    assertEquals(5, standbyMinutes(ScaleMessage.StandbyTime(300, null)))
    assertEquals(7, standbyMinutes(ScaleMessage.StandbyTime(420, 600)))
    assertEquals(1, standbyMinutes(ScaleMessage.StandbyTime(90, 0)))
    assertNull(standbyMinutes(ScaleMessage.StandbyTime(59, 600)))
    assertNull(standbyMinutes(ScaleMessage.StandbyTime(0, 600)))
    assertEquals(standbyMinutes(ScaleMessage.StandbyTime(300, 0)), standbyMinutes(ScaleMessage.StandbyTime(300, 900)))
  }

  @Test
  fun `sensitivity levels map to the labels of the official app`() {
    assertEquals(Sensitivity.HIGH, Sensitivity.fromLevel(1))
    assertEquals(Sensitivity.MEDIUM, Sensitivity.fromLevel(2))
    assertEquals(Sensitivity.LOW, Sensitivity.fromLevel(3))
    assertEquals(Sensitivity.LOW, Sensitivity.fromLevel(0))
    assertEquals(Sensitivity.LOW, Sensitivity.fromLevel(7))
  }

  @Test
  fun `precision is high with 1, low with 10 and ignored otherwise`() {
    assertEquals(Precision.HIGH, Precision.fromValue(1))
    assertEquals(Precision.LOW, Precision.fromValue(10))
    assertNull(Precision.fromValue(5))
  }

  @Test
  fun `an empty name or one of only spaces is rejected`() {
    assertEquals(NameError.EMPTY, checkScaleName("", NAME_MAX_BYTES).error)
    assertEquals(NameError.EMPTY, checkScaleName("   ", NAME_MAX_BYTES).error)
  }

  @Test
  fun `the name limit counts utf-8 bytes`() {
    assertNull(checkScaleName("a".repeat(20), NAME_MAX_BYTES).error)
    assertEquals(NameError.TOO_LONG, checkScaleName("a".repeat(21), NAME_MAX_BYTES).error)
    assertNull(checkScaleName("a".repeat(12), NAME_MAX_BYTES_DEFAULT_MTU).error)
    assertEquals(NameError.TOO_LONG, checkScaleName("a".repeat(13), NAME_MAX_BYTES_DEFAULT_MTU).error)

    // "Báscula ñ" son 9 caracteres y 11 bytes: la "á" y la "ñ" ocupan 2.
    val accented = checkScaleName("Báscula ñ", NAME_MAX_BYTES)
    assertEquals(11, accented.bytes)
    assertEquals(9, accented.remaining)
    assertNull(accented.error)
    // 10 caracteres con 2 bytes cada uno: 20 vale y con uno más no.
    assertNull(checkScaleName("ñ".repeat(10), NAME_MAX_BYTES).error)
    assertEquals(NameError.TOO_LONG, checkScaleName("ñ".repeat(11), NAME_MAX_BYTES).error)
  }

  @Test
  fun `the name is trimmed before counting`() {
    val check = checkScaleName("  Mi DOT  ", NAME_MAX_BYTES)

    assertEquals("Mi DOT", check.name)
    assertEquals(6, check.bytes)
    assertEquals(14, check.remaining)
    assertNull(check.error)
  }
}
