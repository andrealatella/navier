package com.navier.app.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class Basemap(val label: String) { RELIEF("Rilievo"), SATELLITE("Satellite") }

data class Prefs(
    val loaded: Boolean = false,
    val onboarded: Boolean = false,
    val geminiKey: String = "",
    val geminiModel: String = Config.GEMINI_MODEL,
    val orsKey: String = "",
    val proactive: Boolean = false,
    val voice: Boolean = true,
    val voiceRate: Float = 1f,
    val liquidGlass: Boolean = true,
    val radarMinutes: Int = 60,
    val basemap: Basemap = Basemap.RELIEF,
    val showRadar: Boolean = true,
    val radarOpacity: Float = 0.8f,
    val showStrikes: Boolean = true,
    val showCells: Boolean = true,
    val showZones: Boolean = false,
    val background: Boolean = false,
    val steerAlone: Boolean = true,
    val beside: Boolean? = null,
    val overlayDeclined: Boolean = false,
    val overlaySmall: Boolean = false,
    val overlayX: Float = 0f,
    val overlayY: Float = 0.23f,
    val overlayWideX: Float = 0.62f,
    val overlayWideY: Float = 0f,
    val callsDay: String = "",
    val callsCount: Int = 0,
) {
    val radarFrames get() = radarMinutes / 5
}

private val Context.store by preferencesDataStore("navier")

class PrefsStore(private val context: Context, private val scope: CoroutineScope) {
    private object Keys {
        val onboarded = booleanPreferencesKey("onboarded")
        val geminiKey = stringPreferencesKey("gemini_key")
        val geminiModel = stringPreferencesKey("gemini_model")
        val orsKey = stringPreferencesKey("ors_key")
        val proactive = booleanPreferencesKey("proactive")
        val voice = booleanPreferencesKey("voice")
        val voiceRate = floatPreferencesKey("voice_rate")
        val liquidGlass = booleanPreferencesKey("liquid_glass")
        val radarMinutes = intPreferencesKey("radar_minutes")
        val basemap = stringPreferencesKey("basemap")
        val showRadar = booleanPreferencesKey("show_radar")
        val radarOpacity = floatPreferencesKey("radar_opacity")
        val showStrikes = booleanPreferencesKey("show_strikes")
        val showCells = booleanPreferencesKey("show_cells")
        val showZones = booleanPreferencesKey("show_zones")
        val background = booleanPreferencesKey("background")
        val steerAlone = booleanPreferencesKey("steer_alone")
        val beside = booleanPreferencesKey("beside")
        val overlayDeclined = booleanPreferencesKey("overlay_declined")
        val overlaySmall = booleanPreferencesKey("overlay_small")
        val overlayX = floatPreferencesKey("overlay_x")
        val overlayY = floatPreferencesKey("overlay_y")
        val overlayWideX = floatPreferencesKey("overlay_wide_x")
        val overlayWideY = floatPreferencesKey("overlay_wide_y")
        val callsDay = stringPreferencesKey("calls_day")
        val callsCount = intPreferencesKey("calls_count")
    }

    val state: StateFlow<Prefs> = context.store.data.map(::read).stateIn(scope, SharingStarted.Eagerly, Prefs())

    private fun read(p: Preferences): Prefs {
        val base = Prefs()
        return Prefs(
            loaded = true,
            onboarded = p[Keys.onboarded] ?: base.onboarded,
            geminiKey = Vault.open(p[Keys.geminiKey]),
            geminiModel = p[Keys.geminiModel]?.takeIf { it.isNotBlank() } ?: base.geminiModel,
            orsKey = Vault.open(p[Keys.orsKey]),
            proactive = p[Keys.proactive] ?: base.proactive,
            voice = p[Keys.voice] ?: base.voice,
            voiceRate = p[Keys.voiceRate] ?: base.voiceRate,
            liquidGlass = p[Keys.liquidGlass] ?: base.liquidGlass,
            radarMinutes = p[Keys.radarMinutes] ?: base.radarMinutes,
            basemap = Basemap.entries.firstOrNull { it.name == p[Keys.basemap] } ?: base.basemap,
            showRadar = p[Keys.showRadar] ?: base.showRadar,
            radarOpacity = p[Keys.radarOpacity] ?: base.radarOpacity,
            showStrikes = p[Keys.showStrikes] ?: base.showStrikes,
            showCells = p[Keys.showCells] ?: base.showCells,
            showZones = p[Keys.showZones] ?: base.showZones,
            background = p[Keys.background] ?: base.background,
            steerAlone = p[Keys.steerAlone] ?: base.steerAlone,
            beside = p[Keys.beside],
            overlayDeclined = p[Keys.overlayDeclined] ?: base.overlayDeclined,
            overlaySmall = p[Keys.overlaySmall] ?: base.overlaySmall,
            overlayX = p[Keys.overlayX] ?: base.overlayX,
            overlayY = p[Keys.overlayY] ?: base.overlayY,
            overlayWideX = p[Keys.overlayWideX] ?: base.overlayWideX,
            overlayWideY = p[Keys.overlayWideY] ?: base.overlayWideY,
            callsDay = p[Keys.callsDay] ?: base.callsDay,
            callsCount = p[Keys.callsCount] ?: base.callsCount,
        )
    }

    fun update(change: (Prefs) -> Prefs) {
        scope.launch {
            context.store.edit { p ->
                val before = read(p)
                val after = change(before)
                p[Keys.onboarded] = after.onboarded
                if (after.geminiKey != before.geminiKey) p[Keys.geminiKey] = Vault.seal(after.geminiKey)
                p[Keys.geminiModel] = after.geminiModel
                if (after.orsKey != before.orsKey) p[Keys.orsKey] = Vault.seal(after.orsKey)
                p[Keys.proactive] = after.proactive
                p[Keys.voice] = after.voice
                p[Keys.voiceRate] = after.voiceRate
                p[Keys.liquidGlass] = after.liquidGlass
                p[Keys.radarMinutes] = after.radarMinutes
                p[Keys.basemap] = after.basemap.name
                p[Keys.showRadar] = after.showRadar
                p[Keys.radarOpacity] = after.radarOpacity
                p[Keys.showStrikes] = after.showStrikes
                p[Keys.showCells] = after.showCells
                p[Keys.showZones] = after.showZones
                p[Keys.background] = after.background
                p[Keys.steerAlone] = after.steerAlone
                if (after.beside != null) p[Keys.beside] = after.beside else p.remove(Keys.beside)
                p[Keys.overlayDeclined] = after.overlayDeclined
                p[Keys.overlaySmall] = after.overlaySmall
                p[Keys.overlayX] = after.overlayX
                p[Keys.overlayY] = after.overlayY
                p[Keys.overlayWideX] = after.overlayWideX
                p[Keys.overlayWideY] = after.overlayWideY
                p[Keys.callsDay] = after.callsDay
                p[Keys.callsCount] = after.callsCount
            }
        }
    }
}

private object Vault {
    private const val ALIAS = "navier_keys"
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val IV_BYTES = 12

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build(),
            )
            generateKey()
        }
    }

    fun seal(text: String): String {
        if (text.isEmpty()) return ""
        val cipher = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return Base64.encodeToString(cipher.iv + cipher.doFinal(text.encodeToByteArray()), Base64.NO_WRAP)
    }

    fun open(sealed: String?): String {
        if (sealed.isNullOrEmpty()) return ""
        return try {
            val bytes = Base64.decode(sealed, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORM)
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, IV_BYTES))
            cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).decodeToString()
        } catch (_: GeneralSecurityException) {
            ""
        } catch (_: IllegalArgumentException) {
            ""
        }
    }
}
