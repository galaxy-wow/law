package com.minglu.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.google.gson.Gson
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Entity(tableName = "cases")
data class RowData(@PrimaryKey val id: String, val rev: Long, val body: ByteArray)

@Entity(
    tableName = "operations",
    primaryKeys = ["caseId", "token"],
    foreignKeys =
        [
            ForeignKey(
                entity = RowData::class,
                parentColumns = ["id"],
                childColumns = ["caseId"],
                onDelete = ForeignKey.CASCADE,
            )
        ],
)
data class Operation(val caseId: String, val token: String)

@Dao
interface Cases {
    @Query("SELECT * FROM cases") fun observe(): Flow<List<RowData>>

    @Query("SELECT * FROM cases") suspend fun all(): List<RowData>

    @Query("SELECT * FROM cases WHERE id=:id") suspend fun get(id: String): RowData?

    @Query("SELECT EXISTS(SELECT 1 FROM operations WHERE caseId=:id AND token=:token)")
    suspend fun seen(id: String, token: String): Boolean

    @Insert suspend fun insert(r: RowData)

    @Update suspend fun update(r: RowData)

    @Insert suspend fun op(entry: Operation)

    @Delete suspend fun delete(r: RowData)
}

val migration =
    object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS operations (caseId TEXT NOT NULL, token TEXT NOT NULL, PRIMARY KEY(caseId,token), FOREIGN KEY(caseId) REFERENCES cases(id) ON UPDATE NO ACTION ON DELETE CASCADE)"
            )
        }
    }

@Database(entities = [RowData::class, Operation::class], version = 2)
abstract class LocalDB : RoomDatabase() {
    abstract fun cases(): Cases
}

private class Vault {
    private val key by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey("minglu.v1", null) as? SecretKey
            ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
                init(
                    KeyGenParameterSpec.Builder(
                            "minglu.v1",
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes("GCM")
                        .setEncryptionPaddings("NoPadding")
                        .setKeySize(256)
                        .build()
                )
                generateKey()
            }
    }

    fun seal(id: String, data: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key)
            updateAAD(id.toByteArray())
            iv + doFinal(data)
        }

    fun open(id: String, data: ByteArray) =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
            updateAAD(id.toByteArray())
            doFinal(data, 12, data.size - 12)
        }
}

class CaseRepository(
    context: Context,
    val db: LocalDB =
        Room.databaseBuilder(context, LocalDB::class.java, "local.db")
            .addMigrations(migration)
            .build(),
    val dir: File = File(context.noBackupFilesDir, "pages"),
) {
    private val guard = Mutex()
    private val dao = db.cases()
    private val vault = Vault()
    private val gson = Gson()

    private fun decode(row: RowData) =
        gson.fromJson(vault.open(row.id, row.body).decodeToString(), Record::class.java).also {
            check(it.id == row.id && it.revision == row.rev)
        }

    private fun encode(r: Record) =
        RowData(r.id, r.revision, vault.seal(r.id, gson.toJson(r).toByteArray()))

    val records =
        dao.observe()
            .map { rows -> rows.map(::decode).sortedByDescending { it.changed } }
            .flowOn(Dispatchers.IO)

    suspend fun clean() =
        withContext(Dispatchers.IO) {
            guard.withLock {
                val keep = dao.all().flatMap { decode(it).materials }.map { it.file }.toSet()
                dir.listFiles()?.filterNot { it.name in keep }?.forEach { it.delete() }
            }
        }

    suspend fun page(r: Record, m: Mat) =
        withContext(Dispatchers.IO) {
            check(m.file.isNotEmpty() && decode(dao.get(r.id)!!).material(m.id).file == m.file)
            vault.open(r.id + m.id, File(dir, m.file).readBytes())
        }

    suspend fun create(r: Record) =
        db.withTransaction { if (dao.get(r.id) == null) dao.insert(encode(r)) }

    suspend fun remove(r: Record) =
        guard.withLock {
            db.withTransaction {
                val row = dao.get(r.id) ?: return@withTransaction
                check(row.rev == r.revision) { "STALE_PREVIEW" }
                dao.delete(row)
            }
            withContext(Dispatchers.IO) {
                r.materials.filter { it.file.isNotBlank() }.forEach { File(dir, it.file).delete() }
            }
        }

    suspend fun commit(
        base: Record,
        tokens: List<String> = listOf(uid()),
        life: Boolean = false,
        image: Pair<Mat, ByteArray>? = null,
        update: (Record) -> Record,
    ) =
        withContext(Dispatchers.IO) {
            guard.withLock {
                var staged: File? = null
                var removed = emptyList<String>()
                try {
                    db.withTransaction {
                        val row = dao.get(base.id) ?: error("事件已删除")
                        require(tokens.isNotEmpty())
                        val fresh =
                            tokens
                                .distinct()
                                .map { digest(it.toByteArray()) }
                                .filterNot { dao.seen(base.id, it) }
                        if (fresh.isEmpty()) return@withTransaction
                        check(row.rev == base.revision) { "STALE_PREVIEW" }
                        val old = decode(row)
                        val next = update(old).copy(revision = row.rev + 1, changed = now())
                        require(
                            next.id == old.id &&
                                next.materials.map { it.id }.distinct().size == next.materials.size
                        )
                        if (life)
                            require(
                                next ==
                                    old.copy(
                                        life = next.life,
                                        revision = next.revision,
                                        changed = next.changed,
                                    )
                            )
                        else require(old.active && next.life == old.life)
                        val data = encode(next)
                        require(data.body.size < 1750000) { "事件文字较多，请拆分材料" }
                        image?.let { (m, bytes) ->
                            require(
                                next.material(m.id) == m && m.file.matches(Regex("[a-f0-9-]{36}"))
                            )
                            dir.mkdirs()
                            val f = File(dir, m.file)
                            check(f.createNewFile())
                            staged = f
                            f.outputStream().use {
                                it.write(vault.seal(old.id + m.id, bytes))
                                it.fd.sync()
                            }
                        }
                        removed =
                            old.materials
                                .map { it.file }
                                .filter {
                                    it.isNotBlank() && next.materials.none { m -> m.file == it }
                                }
                        dao.update(data)
                        fresh.forEach { dao.op(Operation(old.id, it)) }
                    }
                } catch (e: Exception) {
                    withContext(NonCancellable) {
                        if (
                            staged != null &&
                                dao.get(base.id)?.let(::decode)?.materials?.none {
                                    it.file == staged?.name
                                } == true
                        )
                            staged?.delete()
                    }
                    throw e
                }
                removed.forEach { File(dir, it).delete() }
            }
        }
}
