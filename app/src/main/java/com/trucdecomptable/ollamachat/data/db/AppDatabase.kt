package com.trucdecomptable.ollamachat.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.trucdecomptable.ollamachat.security.DatabaseEncryption
import com.trucdecomptable.ollamachat.security.DatabaseKey
import com.trucdecomptable.ollamachat.util.DiagnosticLog
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [Conversation::class, Message::class, Memory::class],
    version = 4,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun memoryDao(): MemoryDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        /** v1 -> v2: assistant message stats column + long-term memory table. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN stats TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS memories (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "content TEXT NOT NULL, " +
                        "createdAt INTEGER NOT NULL, " +
                        "updatedAt INTEGER NOT NULL)"
                )
            }
        }

        /**
         * v2 -> v3: images move to files, messages can be hidden from the model
         * context, tool traces are labelled, reasoning is kept, and the history
         * gets an index matching its sort order.
         */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE messages ADD COLUMN imagePath TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN thinking TEXT")
                db.execSQL("ALTER TABLE messages ADD COLUMN toolName TEXT")
                db.execSQL(
                    "ALTER TABLE messages ADD COLUMN excludedFromContext INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_messages_conversationId_createdAt " +
                        "ON messages (conversationId, createdAt)"
                )
            }
        }

        /** v3 -> v4: conversations can expire on their own. */
        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE conversations ADD COLUMN ephemeralMinutes INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        val MIGRATIONS = arrayOf(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4)

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: build(context.applicationContext).also { instance = it }
            }

        /**
         * Thrown when the encrypted database cannot be opened. The app shows it
         * instead of opening a plaintext file behind the user's back.
         */
        class UnavailableException(message: String, cause: Throwable? = null) :
            IllegalStateException(message, cause)

        /**
         * The database is encrypted at rest: a PIN that only guards the screen
         * leaves every conversation readable to anything that can reach app
         * storage.
         *
         * There used to be a plaintext fallback here — "the app still has to
         * open" — which turned a missing SQLCipher library or a broken Keystore
         * into every conversation sitting in clear, with only a line in a log
         * the user had to go looking for. It is now a refusal: an app that
         * cannot keep its promise must say so, not quietly break it.
         */
        private fun build(context: Context): AppDatabase {
            try {
                System.loadLibrary("sqlcipher")
                val passphrase = DatabaseKey.get(context)
                DatabaseEncryption.ensureEncrypted(context, passphrase)

                // ensureEncrypted deletes the plaintext file only after the
                // encrypted copy was verified. Both files present means the
                // conversion failed: opening the encrypted name would create an
                // empty database and make the conversations look lost.
                val encryptedFile = context.getDatabasePath(DatabaseEncryption.ENCRYPTED_NAME)
                val plainFile = context.getDatabasePath(DatabaseEncryption.PLAIN_NAME)
                if (!encryptedFile.exists() && plainFile.exists()) {
                    throw UnavailableException(
                        "conversion de la base en clair vers SQLCipher impossible; " +
                            "la base existante est conservée"
                    )
                }

                return Room.databaseBuilder(context, AppDatabase::class.java, DatabaseEncryption.ENCRYPTED_NAME)
                    .openHelperFactory(SupportOpenHelperFactory(passphrase))
                    .addMigrations(*MIGRATIONS)
                    .build()
            } catch (e: UnavailableException) {
                DiagnosticLog.record("db/open", e)
                throw e
            } catch (e: Throwable) {
                DiagnosticLog.record("db/open", e)
                throw UnavailableException("base chiffrée inaccessible : ${e.message}", e)
            }
        }
    }
}
