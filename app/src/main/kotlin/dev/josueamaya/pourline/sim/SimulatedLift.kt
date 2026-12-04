package dev.josueamaya.pourline.sim

/**
 * Lo que baja el peso al levantar el gotero en la simulación: el gotero con su filtro más el café mojado, que
 * retiene unas tres veces la dosis. Sin dosis solo se quita el gotero.
 */
fun simulatedLiftGrams(dripperG: Double, doseG: Double?): Double = dripperG + 3 * (doseG ?: 0.0)
