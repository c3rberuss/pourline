package dev.josueamaya.pourline.ui.prepare

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Los rangos de la dosis y el ratio de Preparar (D27). */
class FreeBrewInputTest {

  @Test
  fun theDoseGoesFrom5To60WithOneDecimal() {
    assertEquals(5.0, parseFreeDose("5")!!, 1e-9)
    assertEquals(60.0, parseFreeDose("60.0")!!, 1e-9)
    assertEquals(15.5, parseFreeDose("15,5")!!, 1e-9)
    assertNull(parseFreeDose("4.9"))
    assertNull(parseFreeDose("60.1"))
    assertNull(parseFreeDose("15.55"))
  }

  @Test
  fun theRatioGoesFrom10To20WithOneDecimal() {
    assertEquals(10.0, parseFreeRatio("10")!!, 1e-9)
    assertEquals(20.0, parseFreeRatio("20,0")!!, 1e-9)
    assertEquals(16.7, parseFreeRatio("16.7")!!, 1e-9)
    assertNull(parseFreeRatio("9.9"))
    assertNull(parseFreeRatio("20.1"))
    assertNull(parseFreeRatio("16.25"))
  }

  @Test
  fun textThatIsNotANumberIsRejected() {
    listOf("", " ", "abc", "1e", "NaN", "Infinity", "-").forEach {
      assertNull("«$it» no es un número", parseFreeDose(it))
      assertNull("«$it» no es un número", parseFreeRatio(it))
    }
  }

  @Test
  fun surroundingSpacesAreIgnored() {
    assertEquals(18.0, parseFreeDose(" 18 ")!!, 1e-9)
  }

  // --- Empezar sin báscula (SPEC-007) ---

  @Test
  fun `with a recipe the scaleless start is always allowed`() {
    assertTrue(canStartScaleless(hasTarget = true, doseText = "", ratioText = ""))
    assertTrue(canStartScaleless(hasTarget = true, doseText = "80", ratioText = "5"))
    assertTrue(canStartScaleless(hasTarget = true, doseText = "15", ratioText = "16"))
  }

  @Test
  fun `with a scalable recipe its typed dose has to be valid`() {
    assertTrue(canStartScaleless(hasTarget = true, doseText = "", ratioText = "", recipeDoseText = "15"))
    assertTrue(canStartScaleless(hasTarget = true, doseText = "", ratioText = "", recipeDoseText = "12,5"))
    assertFalse(canStartScaleless(hasTarget = true, doseText = "15", ratioText = "16", recipeDoseText = ""))
    assertFalse(canStartScaleless(hasTarget = true, doseText = "15", ratioText = "16", recipeDoseText = "80"))
  }

  @Test
  fun `without a recipe it needs a valid dose and ratio`() {
    assertTrue(canStartScaleless(hasTarget = false, doseText = "15", ratioText = "16"))
    assertTrue(canStartScaleless(hasTarget = false, doseText = " 18,5 ", ratioText = "16.7"))
    // Vacío, fuera de rango y con dos decimales: la dosis o el ratio, cualquiera de los dos, lo deshabilita.
    assertFalse(canStartScaleless(hasTarget = false, doseText = "", ratioText = "16"))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "15", ratioText = ""))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "80", ratioText = "16"))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "15", ratioText = "5"))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "15.55", ratioText = "16"))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "15", ratioText = "16.25"))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "abc", ratioText = "xyz"))
  }

  // --- Espresso (SPEC-015) ---

  @Test
  fun `espresso dose is 5 to 30 g with one decimal`() {
    assertEquals(5.0, parseEspressoDose("5")!!, 1e-9)
    assertEquals(30.0, parseEspressoDose("30,0")!!, 1e-9)
    assertEquals(18.5, parseEspressoDose("18.5")!!, 1e-9)
    assertNull(parseEspressoDose("4.9"))
    assertNull(parseEspressoDose("30.1"))
    assertNull(parseEspressoDose("18.55"))
    assertNull(parseEspressoDose(""))
  }

  @Test
  fun `espresso yield is optional or 5 to 150 g`() {
    assertEquals(5.0, parseEspressoYield("5")!!, 1e-9)
    assertEquals(150.0, parseEspressoYield("150")!!, 1e-9)
    assertEquals(36.5, parseEspressoYield("36,5")!!, 1e-9)
    assertNull(parseEspressoYield("4.9"))
    assertNull(parseEspressoYield("150.1"))
    assertNull(parseEspressoYield("36.55"))
    // Vacío vale en la entrada completa (el rendimiento es opcional) y no tiene rendimiento.
    val input = checkEspressoFree("18", "", "", "")
    assertEquals(EspressoFreeInput(18.0, null, null, null), input)
    assertNull(checkEspressoFree("18", "4", "", ""))
    assertEquals(36.0, checkEspressoFree("18", "36", "", "")!!.yieldG!!, 1e-9)
  }

  @Test
  fun `shot times are both or none, whole seconds, 5 ≤ min ≤ max ≤ 120`() {
    assertEquals(5, parseShotSeconds("5"))
    assertEquals(120, parseShotSeconds(" 120 "))
    assertNull(parseShotSeconds("4"))
    assertNull(parseShotSeconds("121"))
    assertNull(parseShotSeconds("25.5"))
    assertNull(parseShotSeconds(""))
    assertEquals(EspressoFreeInput(18.0, 36.0, 25, 30), checkEspressoFree("18", "36", "25", "30"))
    assertEquals(EspressoFreeInput(18.0, null, 30, 30), checkEspressoFree("18", "", "30", "30"))
    // Un solo tiempo, o el mínimo por encima del máximo, no valen.
    assertNull(checkEspressoFree("18", "36", "25", ""))
    assertNull(checkEspressoFree("18", "36", "", "30"))
    assertNull(checkEspressoFree("18", "36", "31", "30"))
    assertNull(checkEspressoFree("18", "36", "4", "30"))
    assertNull(checkEspressoFree("18", "36", "25", "121"))
    // La dosis tiene que valer siempre.
    assertNull(checkEspressoFree("31", "36", "25", "30"))
    assertTrue(isShotRangeValid("", ""))
    assertFalse(isShotRangeValid("25", ""))
  }

  @Test
  fun `the free espresso input starts with 18 g and nothing else`() {
    val input = EspressoFreeInput()
    assertEquals(18.0, input.doseG, 0.0)
    assertEquals(dev.josueamaya.pourline.brew.EspressoTarget(null, null, null), input.target)
  }

  @Test
  fun `scaleless espresso can start with a valid free input`() {
    assertTrue(canStartScaleless(hasTarget = false, doseText = "18", ratioText = "", espresso = true, yieldText = "36", timeMinText = "25", timeMaxText = "30"))
    assertTrue(canStartScaleless(hasTarget = false, doseText = "18", ratioText = "", espresso = true))
    // El ratio del filtrado no interviene, y la dosis de un espresso llega a 30 g, no a 60.
    assertFalse(canStartScaleless(hasTarget = false, doseText = "40", ratioText = "16", espresso = true))
    // Con una receta de espresso, su dosis escrita vale de 5 a 30 g.
    assertTrue(canStartScaleless(hasTarget = true, doseText = "", ratioText = "", recipeDoseText = "20", espresso = true))
    assertFalse(canStartScaleless(hasTarget = true, doseText = "", ratioText = "", recipeDoseText = "40", espresso = true))
  }

  @Test
  fun `scaleless espresso cannot start with an invalid free input`() {
    assertFalse(canStartScaleless(hasTarget = false, doseText = "", ratioText = "16", espresso = true))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "18", ratioText = "16", espresso = true, yieldText = "4"))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "18", ratioText = "16", espresso = true, timeMinText = "25"))
    assertFalse(canStartScaleless(hasTarget = false, doseText = "18", ratioText = "16", espresso = true, timeMinText = "40", timeMaxText = "30"))
  }
}
