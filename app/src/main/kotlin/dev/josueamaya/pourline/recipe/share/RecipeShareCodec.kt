package dev.josueamaya.pourline.recipe.share

import dev.josueamaya.pourline.grinder.Grinder
import dev.josueamaya.pourline.recipe.Recipe
import dev.josueamaya.pourline.recipe.RecipeValidator
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URISyntaxException
import java.util.Base64
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * El formato del QR de una receta (SPEC-009 §3.1): `pourline://recipe?v=<versión>&d=<payload>`, con el payload binario
 * comprimido con `deflate` (raw, nivel 9) y escrito en `base64url` sin relleno. Es JVM puro.
 */
object RecipeShareCodec {
  const val VERSION = 1
  const val SCHEME = "pourline"
  const val HOST = "recipe"
  const val URI_PREFIX = "pourline://recipe"

  /**
   * Longitud máxima del URI del QR (D8, enmienda 1 de SPEC-009). Medida el 2026-11-18 en `emulator-5560` con el lector de
   * Play Services, sobre la tarjeta real de la receta de peor caso (20 pasos, nombre de 60 caracteres, molienda en 2 líneas;
   * QR con módulos de 6 px, caja alineada a píxeles pares), con URIs aleatorios y tres lecturas por muestra: tal cual,
   * reducida al 50 % y en JPEG 70, y reducida a 2048 px de lado mayor como la lee la importación
   * (`RecipeQrLegibilityTest.cardSweep`, 20 muestras por longitud):
   *
   * | Longitud | Versión | Tal cual | 50 % + JPEG 70 | Importación |
   * |---|---|---|---|---|
   * | 600 | 19 | 20/20 | 20/20 | 20/20 |
   * | 625 | 20 | 20/20 | 19/20 | 20/20 |
   * | 650 | 20 | 20/20 | 19/20 | 20/20 |
   * | 675 | 21 | 20/20 | 19/20 | 20/20 |
   * | 700 | 21 | 20/20 | 17/20 | 20/20 |
   *
   * De 300 a 550 (10 muestras) acierta todo. Los 700 caracteres del spec fallan al reducir y recomprimir, así que, por la
   * regla del plan (la mayor longitud con 20 de 20 en las tres lecturas, y todas las menores también), el tope es 600.
   */
  const val MAX_URI_LENGTH = 600

  /** Tope del payload ya inflado: un QR legítimo ocupa unos cientos de bytes. Evita una bomba de descompresión. */
  internal const val MAX_INFLATED_BYTES = 65_536

  /**
   * El URI de [recipe] y lo que hubo que quitar para que quepa en [MAX_URI_LENGTH]. [grinder] es el molino vivo de
   * `recipe.grind` (`null` si no hay o ya no existe). `null` si ni recortando cabe o si la receta no es válida; para
   * distinguirlo, [encodeResult].
   */
  fun encode(recipe: Recipe, grinder: Grinder?): EncodedRecipe? = (encodeResult(recipe, grinder) as? EncodeResult.Encoded)?.encoded

  /** Como [encode], pero dice si no hay URI porque la receta no es válida ([EncodeResult.Invalid]) o porque no cabe ([EncodeResult.TooLong]). */
  fun encodeResult(recipe: Recipe, grinder: Grinder?): EncodeResult = encodeResult(recipe, grinder, MAX_URI_LENGTH)

  internal fun encode(recipe: Recipe, grinder: Grinder?, maxLength: Int): EncodedRecipe? =
    (encodeResult(recipe, grinder, maxLength) as? EncodeResult.Encoded)?.encoded

  /**
   * Valida primero: una receta inválida y además larga es `Invalid`. Una receta de espresso nunca se codifica (SPEC-015
   * §3.5), así que también es `Invalid`.
   *
   * Después prueba [trimPlans] en orden y se queda con el primero que cabe.
   */
  internal fun encodeResult(recipe: Recipe, grinder: Grinder?, maxLength: Int): EncodeResult {
    val ordered = recipe.copy(stages = recipe.stages.sortedBy { it.startMs })
    if (ordered.isEspresso || RecipeValidator.validate(ordered).isNotEmpty()) return EncodeResult.Invalid
    for (plan in trimPlans(ordered)) {
      val payload = encodePayload(ordered, grinder, plan)
      val uri = uriFor(payload.bytes)
      if (uri.length <= maxLength) {
        return EncodeResult.Encoded(EncodedRecipe(uri, payload.trimmed, payload.droppedInstructions, payload.keptInstructions))
      }
    }
    return EncodeResult.TooLong
  }

  fun decode(text: String): DecodeResult {
    val uri = try {
      URI(text.trim())
    } catch (_: URISyntaxException) {
      return DecodeResult.NotPourline
    }
    if (!SCHEME.equals(uri.scheme, ignoreCase = true) || !HOST.equals(uri.host, ignoreCase = true)) return DecodeResult.NotPourline
    val params = (uri.rawQuery ?: "").split('&').mapNotNull {
      val i = it.indexOf('=')
      if (i < 0) null else it.substring(0, i) to it.substring(i + 1)
    }.toMap()
    val data = params["d"]?.takeIf { it.isNotEmpty() } ?: return DecodeResult.NotPourline
    val version = params["v"]?.toIntOrNull()?.takeIf { it >= 1 } ?: return DecodeResult.Corrupt
    if (version > VERSION) return DecodeResult.NewerVersion
    val compressed = try {
      Base64.getUrlDecoder().decode(data)
    } catch (_: IllegalArgumentException) {
      return DecodeResult.Corrupt
    }
    val payload = inflate(compressed) ?: return DecodeResult.Corrupt
    return decodePayload(payload)
  }

  /** El URI completo de un payload ya serializado: `deflate`, `base64url` y el prefijo con la versión. */
  internal fun uriFor(payload: ByteArray): String {
    val deflater = Deflater(Deflater.BEST_COMPRESSION, true)
    val compressed = try {
      deflater.setInput(payload)
      deflater.finish()
      val out = ByteArrayOutputStream()
      val buffer = ByteArray(256)
      while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
      out.toByteArray()
    } finally {
      deflater.end()
    }
    return "$URI_PREFIX?v=$VERSION&d=" + Base64.getUrlEncoder().withoutPadding().encodeToString(compressed)
  }

  /** El payload inflado, o `null` si el flujo está dañado, truncado o pasa de [MAX_INFLATED_BYTES]. */
  private fun inflate(compressed: ByteArray): ByteArray? {
    // Con `nowrap`, zlib pide un byte más al final del flujo.
    val inflater = Inflater(true)
    return try {
      inflater.setInput(compressed + byteArrayOf(0))
      val out = ByteArrayOutputStream()
      val buffer = ByteArray(1024)
      while (!inflater.finished()) {
        val read = inflater.inflate(buffer)
        if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
        out.write(buffer, 0, read)
        if (out.size() > MAX_INFLATED_BYTES) return null
      }
      out.toByteArray()
    } catch (_: DataFormatException) {
      null
    } finally {
      inflater.end()
    }
  }
}
