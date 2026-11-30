package app.veltrix.simulation

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import java.math.BigDecimal
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

@Entity data class SavedLedger(@PrimaryKey val record: Int = 1, val body: String)
@Entity data class SavedMarket(@PrimaryKey val key: String, val date: Long, val body: String)

@Dao interface StorageDao {
    @Query("SELECT * FROM SavedLedger WHERE record=1") fun observe(): Flow<SavedLedger?>
    @Query("SELECT * FROM SavedLedger WHERE record=1") suspend fun load(): SavedLedger?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(row: SavedLedger)
    @Query("SELECT * FROM SavedMarket WHERE `key`=:key") suspend fun market(key: String): SavedMarket?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveMarket(row: SavedMarket)
}

@Database(entities = [SavedLedger::class, SavedMarket::class], version = 1, exportSchema = false)
abstract class WalletDatabase : RoomDatabase() {
    abstract fun dao(): StorageDao
}

data class Preferences(val theme: String = "midnight", val currency: String = "USD", val language: String = "system",
                       val icon: String = "Obsidian", val hidden: Boolean = false, val hideWidget: Boolean = true,
                       val lock: Boolean = false, val notifications: Boolean = true, val favorites: Set<String> = emptySet(),
                       val hideNotifications: Boolean = false)

private val Context.walletPreferences by preferencesDataStore("veltrix-preferences")
private val json = Json { ignoreUnknownKeys = true }

class WalletStore(private val context: Context) {
    private val db = Room.databaseBuilder(context, WalletDatabase::class.java, "veltrix.db").build()
    val dao = db.dao()
    val ledger = dao.observe().map { row -> row?.let { json.decodeFromString<Ledger>(it.body) } }
    val preferences = context.walletPreferences.data.map { values ->
        Preferences(theme = values[stringPreferencesKey("theme")] ?: "midnight",
            currency = values[stringPreferencesKey("currency")] ?: "USD",
            language = values[stringPreferencesKey("language")] ?: "system",
            icon = values[stringPreferencesKey("icon")] ?: "Obsidian",
            hidden = values[booleanPreferencesKey("hidden")] ?: false,
            hideWidget = values[booleanPreferencesKey("hideWidget")] ?: true,
            lock = values[booleanPreferencesKey("lock")] ?: false,
            notifications = values[booleanPreferencesKey("notifications")] ?: true,
            favorites = values[stringPreferencesKey("favorites")]?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty(),
            hideNotifications = values[booleanPreferencesKey("hideNotifications")] ?: false)
    }

    suspend fun set(key: String, value: String) {
        context.walletPreferences.edit { it[stringPreferencesKey(key)] = value }
    }

    suspend fun set(key: String, value: Boolean) {
        context.walletPreferences.edit { it[booleanPreferencesKey(key)] = value }
    }

    suspend fun toggleFavorite(asset: String) {
        val key = stringPreferencesKey("favorites")
        context.walletPreferences.edit { values ->
            val current = values[key]?.split(',')?.filter { it.isNotEmpty() }?.toSet().orEmpty()
            values[key] = (if (asset in current) current - asset else current + asset).sorted().joinToString(",")
        }
    }

    suspend fun initialize() = db.withTransaction {
        if (dao.load() == null) dao.save(SavedLedger(body = json.encodeToString(Ledger.fresh())))
    }

    suspend fun save(change: (Ledger) -> Ledger): Pair<Ledger, Ledger> = db.withTransaction {
        val old = json.decodeFromString<Ledger>(requireNotNull(dao.load()).body)
        val next = change(old)
        if (next != old) dao.save(SavedLedger(body = json.encodeToString(next)))
        old to next
    }

    suspend fun current(): Pair<Ledger?, Preferences> = ledger.first() to preferences.first()
}

@Serializable data class Quote(val asset: String, val price: Money, val change: Money? = null,
                               val cap: Money? = null, val volume: Money? = null, val at: Long = 0)

class MarketApi(private val dao: StorageDao) {
    private val host = "https://api.coingecko.com/api/v3/"

    suspend fun savedQuotes(): List<Quote> = dao.market("spot")?.let { parseQuotes(it.body) }.orEmpty()

    suspend fun quotes(): List<Quote> {
        val ids = assets.joinToString(",") { it.id }
        val response = fetch("${host}coins/markets?vs_currency=usd&precision=full&ids=$ids")
        val quotes = parseQuotes(response)
        require(quotes.isNotEmpty())
        dao.saveMarket(SavedMarket("spot", System.currentTimeMillis(), response))
        return quotes
    }

    suspend fun history(asset: Asset, days: Int): List<Observation> {
        val key = "${asset.id}/$days"
        val now = System.currentTimeMillis()
        val cached = dao.market(key)
        val freshFor = if (days == 1) 180_000 else 1_800_000
        val response = if (cached != null && now - cached.date < freshFor) cached.body else {
            try {
                val body = fetch("${host}coins/${asset.id}/market_chart?vs_currency=usd&days=$days")
                require(parseHistory(body).size >= 2)
                dao.saveMarket(SavedMarket(key, now, body))
                body
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException || cached == null) throw failure
                cached.body
            }
        }
        return parseHistory(response)
    }

    suspend fun rates(): Map<String, BigDecimal> {
        val now = System.currentTimeMillis()
        val saved = dao.market("fx")
        val body = if (saved != null && now - saved.date < 7_200_000) saved.body else {
            try {
                fetch("https://api.frankfurter.dev/v2/rates?base=USD&quotes=EUR,RUB").also {
                    require(parseRates(it).isNotEmpty())
                    dao.saveMarket(SavedMarket("fx", now, it))
                }
            } catch (failure: Exception) {
                if (failure is kotlinx.coroutines.CancellationException || saved == null) throw failure
                saved.body
            }
        }
        return parseRates(body)
    }

    suspend fun savedRates(): Map<String, BigDecimal> = dao.market("fx")?.let { parseRates(it.body) }.orEmpty()

    private fun parseQuotes(body: String): List<Quote> = json.parseToJsonElement(body).jsonArray.mapNotNull { element ->
        val row = element.jsonObject
        val asset = row.text("id") ?: return@mapNotNull null
        val price = row.decimal("current_price")?.takeIf { it.signum() > 0 } ?: return@mapNotNull null
        val updated = row.text("last_updated")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0
        Quote(asset, price, row.decimal("price_change_percentage_24h"), row.decimal("market_cap"), row.decimal("total_volume"), updated)
    }

    private fun parseHistory(body: String): List<Observation> = json.parseToJsonElement(body).jsonObject["prices"]?.jsonArray.orEmpty()
        .mapNotNull { element ->
            val pair = element.jsonArray
            val time = pair.getOrNull(0)?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
            pair.getOrNull(1)?.jsonPrimitive?.contentOrNull?.toBigDecimalOrNull()?.takeIf { it.signum() > 0 }?.let { Observation(time, it) }
        }.distinctBy(Observation::time).sortedBy(Observation::time)

    private fun parseRates(body: String): Map<String, BigDecimal> = json.parseToJsonElement(body).jsonArray.mapNotNull { element ->
        val row = element.jsonObject
        val currency = row.text("quote") ?: return@mapNotNull null
        row.decimal("rate")?.takeIf { it.signum() > 0 }?.let { currency to it }
    }.toMap()

    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull
    private fun JsonObject.decimal(key: String) = text(key)?.toBigDecimalOrNull()

    private suspend fun fetch(url: String): String = withContext(Dispatchers.IO) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Accept", "application/json")
            check(connection.responseCode in 200..299) { "Market source unavailable" }
            connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally { connection.disconnect() }
    }
}

class VeltrixApplication : Application() {
    val storage by lazy { WalletStore(this) }
    val market by lazy { MarketApi(storage.dao) }
    val background = CoroutineScope(SupervisorJob() + Dispatchers.IO)
}
