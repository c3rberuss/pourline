package dev.josueamaya.pourline.history

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * La versión desde la que parte la migración del espresso (SPEC-015). Renumerar esta migración, si otra rama sube antes
 * la versión de la base de datos, es cambiar este número, borrar el esquema `.json` generado de más y volver a compilar
 * para que Room genere el nuevo; `MigrationEspressoTest` lee los esquemas `ESPRESSO_FROM_VERSION` y `+ 1`.
 */
internal const val ESPRESSO_FROM_VERSION = 8

/** Las columnas que añade la migración: tabla, columna y tipo SQL. Todas aceptan `NULL` y no llevan `DEFAULT`. */
internal val ESPRESSO_COLUMNS: List<Triple<String, String, String>> = listOf(
  Triple("brews", "firstDropMs", "INTEGER"),
  Triple("brews", "preinfusionS", "INTEGER"),
  Triple("brews", "targetYieldG", "REAL"),
  Triple("brews", "targetTimeMinS", "INTEGER"),
  Triple("brews", "targetTimeMaxS", "INTEGER"),
  Triple("recipes", "yieldG", "REAL"),
  Triple("recipes", "shotTimeMinS", "INTEGER"),
  Triple("recipes", "shotTimeMaxS", "INTEGER"),
)

/**
 * Migración del espresso (SPEC-015, D3): cinco columnas en `brews` y tres en `recipes`. Las filas que ya existen quedan
 * con `NULL`. Las columnas no llevan `DEFAULT` para que el esquema coincida con el que Room genera de las entidades.
 */
val MIGRATION_ESPRESSO: Migration = object : Migration(ESPRESSO_FROM_VERSION, ESPRESSO_FROM_VERSION + 1) {
  override fun migrate(db: SupportSQLiteDatabase) {
    ESPRESSO_COLUMNS.forEach { (table, column, type) ->
      db.execSQL("ALTER TABLE `$table` ADD COLUMN `$column` $type")
    }
  }
}
