package dev.josueamaya.pourline.brew

/**
 * El objetivo de un espresso (SPEC-015): el rendimiento en gramos y el rango de tiempo del shot en segundos. Los tres son
 * opcionales; el rango tiene los dos extremos o ninguno.
 */
data class EspressoTarget(val yieldG: Double?, val timeMinS: Int?, val timeMaxS: Int?)
