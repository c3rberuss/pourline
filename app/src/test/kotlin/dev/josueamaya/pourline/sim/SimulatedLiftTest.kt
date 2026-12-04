package dev.josueamaya.pourline.sim

import dev.josueamaya.pourline.protocol.ScaleMessage
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** Levantar el gotero en la simulada (SPEC-014 §3.7). Va en tiempo real: conectar tarda unos 700 ms. */
class SimulatedLiftTest {

  private val connection = SimulatedScaleConnection()
  private val lastWeight = AtomicReference<Double?>(null)
  private val scope = CoroutineScope(Job() + Dispatchers.Default)

  @After
  fun tearDown() {
    connection.disconnect()
    scope.cancel()
  }

  private fun connect() = runBlocking {
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      connection.messages.collect { if (it is ScaleMessage.Weight) lastWeight.set(it.weight) }
    }
    withTimeout(TIMEOUT_MS) { connection.connect() }
  }

  /** Espera a que lleguen pesos nuevos (a 10 Hz) y devuelve el último. */
  private fun settledWeight(): Double = runBlocking {
    lastWeight.set(null)
    withTimeout(TIMEOUT_MS) { while (lastWeight.get() == null) delay(10) }
    delay(300)
    lastWeight.get()!!
  }

  @Test
  fun `lifting the dripper lowers the net weight by the given grams and it stays there`() {
    connect()
    runBlocking { connection.addWeight(300.0) }
    assertEquals(300.0, settledWeight(), WEIGHT_TOLERANCE_G)

    runBlocking { connection.liftDripper(180.0) }
    assertEquals(120.0, settledWeight(), WEIGHT_TOLERANCE_G)
    assertEquals(120.0, settledWeight(), WEIGHT_TOLERANCE_G)
  }

  @Test
  fun `the simulated lift is the dripper plus three times the dose`() {
    assertEquals(357.0, simulatedLiftGrams(312.0, 15.0), 1e-9)
  }

  @Test
  fun `without a dose the simulated lift is only the dripper`() {
    assertEquals(312.0, simulatedLiftGrams(312.0, null), 1e-9)
  }

  private companion object {
    const val TIMEOUT_MS = 10_000L
    const val WEIGHT_TOLERANCE_G = 0.3
  }
}
