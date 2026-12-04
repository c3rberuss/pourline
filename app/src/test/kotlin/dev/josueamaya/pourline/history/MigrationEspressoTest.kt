package dev.josueamaya.pourline.history

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * La migración del espresso (SPEC-015), probada en la JVM: se graba el SQL que ejecuta y se aplica a las columnas del
 * esquema exportado de la versión anterior; deben salir exactamente las del esquema de la versión nueva. Es lo que
 * `runMigrationsAndValidate` comprobaría para estas columnas, sin emulador (D4).
 */
class MigrationEspressoTest {

  private val schemaDir = File("schemas/dev.josueamaya.pourline.history.HistoryDatabase")

  /** Las sentencias que ejecuta `MIGRATION_ESPRESSO.migrate`, en orden. */
  private fun recordedSql(): List<String> {
    val sql = mutableListOf<String>()
    val db = Proxy.newProxyInstance(
      javaClass.classLoader,
      arrayOf(SupportSQLiteDatabase::class.java),
    ) { _, method, args ->
      if (method.name == "execSQL") sql += args!![0] as String
      null
    } as SupportSQLiteDatabase
    MIGRATION_ESPRESSO.migrate(db)
    return sql
  }

  private data class Column(val affinity: String, val notNull: Boolean)

  /** Las columnas de cada tabla del esquema exportado de [version]. */
  private fun columnsOf(version: Int): Map<String, Map<String, Column>> {
    val root = Json.parseToJsonElement(File(schemaDir, "$version.json").readText()).jsonObject
    val entities: JsonArray = root.getValue("database").jsonObject.getValue("entities").jsonArray
    return entities.associate { entity ->
      val obj: JsonObject = entity.jsonObject
      obj.getValue("tableName").jsonPrimitive.content to obj.getValue("fields").jsonArray.associate { field ->
        val f = field.jsonObject
        f.getValue("columnName").jsonPrimitive.content to
          // Room omite `notNull` cuando la columna acepta `NULL`.
          Column(f.getValue("affinity").jsonPrimitive.content, f["notNull"]?.jsonPrimitive?.boolean ?: false)
      }
    }
  }

  @Test
  fun `the migration adds the eight espresso columns without defaults`() {
    val sql = recordedSql()

    assertEquals(8, sql.size)
    assertEquals(
      listOf(
        "ALTER TABLE `brews` ADD COLUMN `firstDropMs` INTEGER",
        "ALTER TABLE `brews` ADD COLUMN `preinfusionS` INTEGER",
        "ALTER TABLE `brews` ADD COLUMN `targetYieldG` REAL",
        "ALTER TABLE `brews` ADD COLUMN `targetTimeMinS` INTEGER",
        "ALTER TABLE `brews` ADD COLUMN `targetTimeMaxS` INTEGER",
        "ALTER TABLE `recipes` ADD COLUMN `yieldG` REAL",
        "ALTER TABLE `recipes` ADD COLUMN `shotTimeMinS` INTEGER",
        "ALTER TABLE `recipes` ADD COLUMN `shotTimeMaxS` INTEGER",
      ),
      sql,
    )
    assertTrue(sql.none { "DEFAULT" in it || "NOT NULL" in it })
  }

  @Test
  fun `applying the migration to the old schema gives the exported new schema`() {
    val old = columnsOf(ESPRESSO_FROM_VERSION).mapValues { it.value.toMutableMap() }.toMutableMap()
    val alter = Regex("ALTER TABLE `(\\w+)` ADD COLUMN `(\\w+)` (\\w+)")
    for (statement in recordedSql()) {
      val (table, column, type) = alter.matchEntire(statement)!!.destructured
      val columns = old.getValue(table)
      assertFalse("$table.$column already exists", column in columns)
      columns[column] = Column(type, notNull = false)
    }

    val new = columnsOf(ESPRESSO_FROM_VERSION + 1)
    assertEquals(new.keys, old.keys)
    for ((table, columns) in new) assertEquals("columns of $table", columns, old.getValue(table))
  }

  @Test
  fun `the migration goes up one version, within the current database version`() {
    assertEquals(ESPRESSO_FROM_VERSION, MIGRATION_ESPRESSO.startVersion)
    assertEquals(ESPRESSO_FROM_VERSION + 1, MIGRATION_ESPRESSO.endVersion)
    // SPEC-014 añade después la 9 → 10 (`MIGRATION_9_10`).
    assertTrue(MIGRATION_ESPRESSO.endVersion <= HistoryDatabase.VERSION)
    assertEquals(8, ESPRESSO_COLUMNS.size)
  }
}
