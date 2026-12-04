package dev.josueamaya.pourline.brew

/**
 * Las constantes del shot de espresso (SPEC-015 §3.3). Son valores iniciales que se calibrarán con la DOT. Los pesos y
 * los flujos van en gramos y g/s, sea cual sea la unidad de la báscula.
 */
data class EspressoConfig(
  /** Lo que tiene que subir el peso sobre la línea base para abrir una posible primera gota. */
  val firstDropMinG: Double = 0.3,
  /** Tiempo que la subida tiene que mantenerse (y seguir subiendo) para confirmar las primeras gotas. */
  val firstDropConfirmMs: Long = 1_000,
  /** Flujo a partir del cual todavía cae café: el tiempo del shot llega hasta el último instante con flujo así. */
  val flowThresholdGps: Double = 0.3,
  /** Variación máxima del peso (estrictamente menor) para darlo por estable. */
  val stableToleranceG: Double = 0.2,
  /** Tiempo con el peso estable tras el que termina el shot (`FLOW_STOPPED`). */
  val stableWindowMs: Long = 3_000,
  /** Sin primeras gotas tras pulsar Iniciar, el shot se cancela. */
  val noDropTimeoutMs: Long = 60_000,
  val maxDurationMs: Long = 120_000,
  /** Cuánto por debajo de la línea base tiene que caer el peso para contar como taza retirada. */
  val cupRemovedMarginG: Double = 1.0,
  /** Tiempo que el peso tiene que seguir bajo ese margen para confirmar la taza retirada. */
  val cupRemovedConfirmMs: Long = 200,
  /**
   * Un salto mayor entre dos lecturas seguidas es la taza o una mano sobre ella, no café (un espresso no sube más de
   * ~0,4 g por lectura): ni abre las primeras gotas ni cuenta como rendimiento al retirar la taza.
   */
  val handlingStepG: Double = 1.0,
  // Añadidos por el plan de SPEC-015 (D13 y D16): también son umbrales y también se calibran.
  /** Por debajo de este peso (g) una lectura es inválida, como en `BrewConfig`. */
  val negativeWeightToleranceG: Double = 1.0,
  /** La línea base antes de las primeras gotas es el peso de hace esta cantidad de tiempo, para absorber la deriva. */
  val baselineLagMs: Long = 1_000,
  /** Cuánto se mira hacia atrás para encontrar la última lectura tranquila antes de que se retire la taza. */
  val cupLookbackMs: Long = 2_000,
  /** Tiempo máximo entre el ACK de una tara en mitad del shot y el salto a cero de las lecturas, en cualquier orden. */
  val tareMatchMs: Long = 1_000,
) {
  companion object {
    /** Versión de las constantes con las que se detecta el shot; se sube al cambiar un umbral que afecte al resumen. */
    const val VERSION = 1
  }
}
