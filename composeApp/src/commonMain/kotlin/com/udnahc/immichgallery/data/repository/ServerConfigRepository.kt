package com.udnahc.immichgallery.data.repository

import com.russhwolf.settings.Settings
import com.udnahc.immichgallery.domain.model.DEFAULT_GRID_COLUMN_COUNT
import com.udnahc.immichgallery.domain.model.DEFAULT_TARGET_ROW_HEIGHT
import com.udnahc.immichgallery.domain.model.MosaicTemplateFamily
import com.udnahc.immichgallery.domain.model.RowHeightScope
import com.udnahc.immichgallery.domain.model.SlideshowConfig
import com.udnahc.immichgallery.domain.model.SlideshowMotion
import com.udnahc.immichgallery.domain.model.SlideshowOrder
import com.udnahc.immichgallery.domain.model.SlideshowTransition
import com.udnahc.immichgallery.domain.model.SlideshowVideoPolicy
import com.udnahc.immichgallery.domain.model.ViewConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.koin.mp.KoinPlatformTools
import org.koin.mp.Lockable

class ServerConfigRepository(private val settings: Settings) {
    private val configLock = Lockable()
    private val _session = MutableStateFlow(
        ServerSessionConfiguration(
            serverUrl = settings.getString(SERVER_URL_KEY, ""),
            apiKey = settings.getString(API_KEY_KEY, "")
        )
    )
    private val _timelineGroupSize =
        MutableStateFlow(settings.getString(TIMELINE_GROUP_SIZE_KEY, "MONTH"))
    private val _viewConfig = MutableStateFlow(readViewConfig())
    private val _slideshowConfig = MutableStateFlow(readSlideshowConfig())

    fun getServerUrl(): String = _session.value.serverUrl
    fun getApiKey(): String = _session.value.apiKey

    internal fun currentSession(): ServerSessionConfiguration = _session.value

    internal fun replaceSession(
        serverUrl: String,
        apiKey: String
    ): (Throwable) -> Unit = KoinPlatformTools.synchronized(configLock) {
        val previous = _session.value
        val groupSize = _timelineGroupSize.value
        val viewConfig = _viewConfig.value
        val previousValues = (settings.keys - slideshowKeys).mapNotNull { key ->
            readSetting(key)?.let { key to it }
        }.toMap()
        fun restore(failure: Throwable, newerPreferences: Set<String> = emptySet()) {
            for (key in previousValues.keys + SERVER_URL_KEY + API_KEY_KEY) {
                if (key in newerPreferences) continue
                runCatching { writeSetting(key, previousValues[key]) }.onFailure(failure::addSuppressed)
            }
            _session.value = previous
            if (TIMELINE_GROUP_SIZE_KEY !in newerPreferences) _timelineGroupSize.value = groupSize
            if (VIEW_CONFIG_MOSAIC_ENABLED_KEY !in newerPreferences) _viewConfig.value = viewConfig
        }
        try {
            settings.putString(SERVER_URL_KEY, serverUrl)
            settings.putString(API_KEY_KEY, apiKey)
            (previousValues.keys - SERVER_URL_KEY - API_KEY_KEY).forEach(settings::remove)
        } catch (failure: Throwable) {
            restore(failure)
            throw failure
        }
        _timelineGroupSize.value = "MONTH"
        _viewConfig.value = ViewConfig()
        val replacement = ServerSessionConfiguration(serverUrl, apiKey)
        _session.value = replacement
        return@synchronized { failure ->
            KoinPlatformTools.synchronized(configLock) {
                if (_session.value == replacement) {
                    // Replacement removed every server preference. Keys now present were saved during loader installation.
                    val newerPreferences = try {
                        settings.keys - SERVER_URL_KEY - API_KEY_KEY
                    } catch (readFailure: Throwable) {
                        failure.addSuppressed(readFailure)
                        emptySet()
                    }
                    restore(failure, newerPreferences)
                }
            }
        }
    }

    private fun readSetting(key: String): Any? {
        return when (SERVER_SETTING_DESCRIPTORS.firstOrNull { it.key == key }?.type) {
            ServerSettingValueType.STRING -> settings.getStringOrNull(key)
            ServerSettingValueType.INT -> settings.getIntOrNull(key)
            ServerSettingValueType.FLOAT -> settings.getFloatOrNull(key)
            ServerSettingValueType.BOOLEAN -> settings.getBooleanOrNull(key)
            // Legacy keys have no descriptor. Some Settings backends throw on a type mismatch.
            null -> listOf<(String) -> Any?>(
                settings::getStringOrNull, settings::getBooleanOrNull, settings::getIntOrNull,
                settings::getLongOrNull, settings::getFloatOrNull, settings::getDoubleOrNull
            ).firstNotNullOfOrNull { read ->
                try {
                    read(key)
                } catch (_: ClassCastException) {
                    null
                }
            }
        }
    }

    private fun writeSetting(key: String, value: Any?) {
        when (value) {
            is String -> settings.putString(key, value)
            is Int -> settings.putInt(key, value)
            is Float -> settings.putFloat(key, value)
            is Boolean -> settings.putBoolean(key, value)
            is Long -> settings.putLong(key, value)
            is Double -> settings.putDouble(key, value)
            null -> settings.remove(key)
        }
    }

    fun isLoggedIn(): Boolean = getServerUrl().isNotBlank() && getApiKey().isNotBlank()
    fun getGridColumns(): Int = settings.getInt(GRID_COLUMNS_KEY, DEFAULT_GRID_COLUMN_COUNT)
    fun setGridColumns(columns: Int) = KoinPlatformTools.synchronized(configLock) {
        settings.putInt(GRID_COLUMNS_KEY, columns)
    }

    fun getTimelineGroupSize(): String = _timelineGroupSize.value
    fun observeTimelineGroupSize(): StateFlow<String> = _timelineGroupSize.asStateFlow()
    fun setTimelineGroupSize(size: String) = KoinPlatformTools.synchronized(configLock) {
        settings.putString(TIMELINE_GROUP_SIZE_KEY, size)
        _timelineGroupSize.value = size
    }

    fun getViewConfig(): ViewConfig = _viewConfig.value
    fun observeViewConfig(): StateFlow<ViewConfig> = _viewConfig.asStateFlow()
    fun setViewConfig(config: ViewConfig) = KoinPlatformTools.synchronized(configLock) {
        val normalized = config.normalized
        val updates = mapOf<String, Any>(
            VIEW_CONFIG_MOSAIC_ENABLED_KEY to normalized.mosaicEnabled,
            VIEW_CONFIG_CACHE_MOSAIC_RESULTS_KEY to normalized.cacheMosaicResults,
            VIEW_CONFIG_DISABLE_MOSAIC_ZOOM_KEY to normalized.disableZoomWhenMosaicEnabled,
            VIEW_CONFIG_MOSAIC_COLUMN_COUNT_KEY to normalized.mosaicColumnCount,
            VIEW_CONFIG_MOSAIC_FAMILIES_KEY to normalized.mosaicFamilies.joinToString(",") { it.persistedId }
        )
        val previous = updates.keys.associateWith(::readSetting)
        try {
            updates.forEach { (key, value) -> writeSetting(key, value) }
        } catch (failure: Throwable) {
            previous.forEach { (key, value) ->
                runCatching { writeSetting(key, value) }.onFailure(failure::addSuppressed)
            }
            throw failure
        }
        _viewConfig.value = normalized
    }

    fun getTargetRowHeight(scope: RowHeightScope): Float {
        val fallback = if (scope == RowHeightScope.TIMELINE) {
            settings.getFloat(LEGACY_TIMELINE_TARGET_ROW_HEIGHT_KEY, DEFAULT_TARGET_ROW_HEIGHT)
        } else {
            DEFAULT_TARGET_ROW_HEIGHT
        }
        return settings.getFloat(targetRowHeightKey(scope), fallback)
    }

    fun getSlideshowConfig(): SlideshowConfig = _slideshowConfig.value
    fun observeSlideshowConfig(): StateFlow<SlideshowConfig> = _slideshowConfig.asStateFlow()
    fun setSlideshowConfig(config: SlideshowConfig) = KoinPlatformTools.synchronized(configLock) {
        val normalized = config.normalized
        settings.putString(SLIDESHOW_ORDER_KEY, normalized.order.name)
        settings.putInt(SLIDESHOW_DURATION_KEY, normalized.durationSeconds)
        settings.putString(SLIDESHOW_MOTION_KEY, normalized.motion.name)
        settings.putString(SLIDESHOW_TRANSITION_KEY, normalized.transition.name)
        settings.putString(SLIDESHOW_VIDEO_POLICY_KEY, normalized.videoPolicy.name)
        settings.putBoolean(SLIDESHOW_MUTED_KEY, normalized.muted)
        val limit = normalized.videoLimitSeconds
        if (limit == null) settings.remove(SLIDESHOW_VIDEO_LIMIT_KEY)
        else settings.putInt(SLIDESHOW_VIDEO_LIMIT_KEY, limit)
        settings.putBoolean(SLIDESHOW_CAPTIONS_KEY, normalized.captions)
        settings.putBoolean(SLIDESHOW_FULLSCREEN_KEY, normalized.fullscreen)
        _slideshowConfig.value = normalized
    }

    fun hasTargetRowHeight(scope: RowHeightScope): Boolean =
        settings.hasKey(targetRowHeightKey(scope)) ||
                (scope == RowHeightScope.TIMELINE && settings.hasKey(
                    LEGACY_TIMELINE_TARGET_ROW_HEIGHT_KEY
                ))

    fun setTargetRowHeight(
        scope: RowHeightScope,
        height: Float
    ) = KoinPlatformTools.synchronized(configLock) {
        settings.putFloat(targetRowHeightKey(scope), height)
    }

    fun clear(): (Throwable) -> Unit = KoinPlatformTools.synchronized(configLock) {
        val previous = _session.value
        val groupSize = _timelineGroupSize.value
        val viewConfig = _viewConfig.value
        val previousValues = (settings.keys - slideshowKeys).associateWith(::readSetting)
        fun restore(failure: Throwable, newerPreferences: Set<String> = emptySet()) {
            for ((key, value) in previousValues) {
                if (key in newerPreferences) continue
                runCatching { writeSetting(key, value) }.onFailure(failure::addSuppressed)
            }
            _session.value = previous
            if (TIMELINE_GROUP_SIZE_KEY !in newerPreferences) _timelineGroupSize.value = groupSize
            if (VIEW_CONFIG_MOSAIC_ENABLED_KEY !in newerPreferences) _viewConfig.value = viewConfig
        }
        try {
            previousValues.keys.forEach(settings::remove)
        } catch (failure: Throwable) {
            restore(failure)
            throw failure
        }
        val cleared = ServerSessionConfiguration()
        _session.value = cleared
        _timelineGroupSize.value = "MONTH"
        _viewConfig.value = ViewConfig()
        return@synchronized { failure ->
            KoinPlatformTools.synchronized(configLock) {
                if (_session.value == cleared) {
                    // Any server preference now present was written after clear.
                    val newerPreferences = try {
                        settings.keys
                    } catch (readFailure: Throwable) {
                        failure.addSuppressed(readFailure)
                        emptySet()
                    }
                    restore(failure, newerPreferences)
                }
            }
        }
    }

    private fun readSlideshowConfig(): SlideshowConfig {
        val defaults = SlideshowConfig()
        return SlideshowConfig(
            order = SlideshowOrder.entries.firstOrNull {
                it.name == settings.getString(SLIDESHOW_ORDER_KEY, "")
            } ?: defaults.order,
            durationSeconds = settings.getInt(SLIDESHOW_DURATION_KEY, defaults.durationSeconds),
            motion = SlideshowMotion.entries.firstOrNull {
                it.name == settings.getString(SLIDESHOW_MOTION_KEY, "")
            } ?: defaults.motion,
            transition = SlideshowTransition.entries.firstOrNull {
                it.name == settings.getString(SLIDESHOW_TRANSITION_KEY, "")
            } ?: defaults.transition,
            videoPolicy = SlideshowVideoPolicy.entries.firstOrNull {
                it.name == settings.getString(SLIDESHOW_VIDEO_POLICY_KEY, "")
            } ?: defaults.videoPolicy,
            muted = settings.getBoolean(SLIDESHOW_MUTED_KEY, defaults.muted),
            videoLimitSeconds = settings.getIntOrNull(SLIDESHOW_VIDEO_LIMIT_KEY),
            captions = settings.getBoolean(SLIDESHOW_CAPTIONS_KEY, defaults.captions),
            fullscreen = settings.getBoolean(SLIDESHOW_FULLSCREEN_KEY, defaults.fullscreen)
        ).normalized
    }

    private fun readViewConfig(): ViewConfig {
        val savedFamilies = settings
            .getString(VIEW_CONFIG_MOSAIC_FAMILIES_KEY, "")
            .split(",")
            .mapNotNull { id -> MosaicTemplateFamily.fromPersistedId(id.trim()) }
            .toSet()
        return ViewConfig(
            mosaicEnabled = settings.getBoolean(
                VIEW_CONFIG_MOSAIC_ENABLED_KEY,
                ViewConfig().mosaicEnabled
            ),
            mosaicFamilies = savedFamilies.ifEmpty { MosaicTemplateFamily.defaultSet() },
            cacheMosaicResults = settings.getBoolean(
                VIEW_CONFIG_CACHE_MOSAIC_RESULTS_KEY,
                ViewConfig().cacheMosaicResults
            ),
            disableZoomWhenMosaicEnabled = settings.getBoolean(
                VIEW_CONFIG_DISABLE_MOSAIC_ZOOM_KEY,
                ViewConfig().disableZoomWhenMosaicEnabled
            ),
            mosaicColumnCount = settings.getInt(
                VIEW_CONFIG_MOSAIC_COLUMN_COUNT_KEY,
                ViewConfig().mosaicColumnCount
            )
        )
    }

    private fun targetRowHeightKey(scope: RowHeightScope): String =
        when (scope) {
            RowHeightScope.TIMELINE -> TIMELINE_TARGET_ROW_HEIGHT_KEY
            RowHeightScope.ALBUM_DETAIL -> ALBUM_TARGET_ROW_HEIGHT_KEY
            RowHeightScope.PERSON_DETAIL -> PERSON_TARGET_ROW_HEIGHT_KEY
            RowHeightScope.SEARCH -> SEARCH_TARGET_ROW_HEIGHT_KEY
            RowHeightScope.FAVORITES -> FAVORITES_TARGET_ROW_HEIGHT_KEY
        }

}

internal data class ServerSessionConfiguration(
    val serverUrl: String = "",
    val apiKey: String = ""
)

internal enum class ServerSettingValueType {
    STRING,
    INT,
    FLOAT,
    BOOLEAN
}

internal data class ServerSettingDescriptor(
    val key: String,
    val type: ServerSettingValueType
)

internal const val SERVER_URL_KEY = "server_url"
internal const val API_KEY_KEY = "api_key"
internal const val GRID_COLUMNS_KEY = "grid_columns"
internal const val TIMELINE_GROUP_SIZE_KEY = "timeline_group_size"
internal const val LEGACY_TIMELINE_TARGET_ROW_HEIGHT_KEY = "target_row_height"
internal const val TIMELINE_TARGET_ROW_HEIGHT_KEY = "timeline_target_row_height"
internal const val ALBUM_TARGET_ROW_HEIGHT_KEY = "album_detail_target_row_height"
internal const val PERSON_TARGET_ROW_HEIGHT_KEY = "person_detail_target_row_height"
internal const val SEARCH_TARGET_ROW_HEIGHT_KEY = "search_target_row_height"
internal const val FAVORITES_TARGET_ROW_HEIGHT_KEY = "favorites_target_row_height"
internal const val VIEW_CONFIG_MOSAIC_ENABLED_KEY = "view_config_mosaic_enabled"
internal const val VIEW_CONFIG_MOSAIC_FAMILIES_KEY = "view_config_mosaic_families"
internal const val VIEW_CONFIG_CACHE_MOSAIC_RESULTS_KEY = "view_config_cache_mosaic_results"
internal const val VIEW_CONFIG_DISABLE_MOSAIC_ZOOM_KEY = "view_config_disable_mosaic_zoom"
internal const val VIEW_CONFIG_MOSAIC_COLUMN_COUNT_KEY = "view_config_mosaic_column_count"
internal const val SLIDESHOW_ORDER_KEY = "slideshow_order"
internal const val SLIDESHOW_DURATION_KEY = "slideshow_duration_seconds"
internal const val SLIDESHOW_MOTION_KEY = "slideshow_motion"
internal const val SLIDESHOW_TRANSITION_KEY = "slideshow_transition"
internal const val SLIDESHOW_VIDEO_POLICY_KEY = "slideshow_video_policy"
internal const val SLIDESHOW_MUTED_KEY = "slideshow_muted"
internal const val SLIDESHOW_VIDEO_LIMIT_KEY = "slideshow_video_limit_seconds"
internal const val SLIDESHOW_CAPTIONS_KEY = "slideshow_captions"
internal const val SLIDESHOW_FULLSCREEN_KEY = "slideshow_fullscreen"

internal val SLIDESHOW_SETTING_DESCRIPTORS = listOf(
    ServerSettingDescriptor(SLIDESHOW_ORDER_KEY, ServerSettingValueType.STRING),
    ServerSettingDescriptor(SLIDESHOW_DURATION_KEY, ServerSettingValueType.INT),
    ServerSettingDescriptor(SLIDESHOW_MOTION_KEY, ServerSettingValueType.STRING),
    ServerSettingDescriptor(SLIDESHOW_TRANSITION_KEY, ServerSettingValueType.STRING),
    ServerSettingDescriptor(SLIDESHOW_VIDEO_POLICY_KEY, ServerSettingValueType.STRING),
    ServerSettingDescriptor(SLIDESHOW_MUTED_KEY, ServerSettingValueType.BOOLEAN),
    ServerSettingDescriptor(SLIDESHOW_VIDEO_LIMIT_KEY, ServerSettingValueType.INT),
    ServerSettingDescriptor(SLIDESHOW_CAPTIONS_KEY, ServerSettingValueType.BOOLEAN),
    ServerSettingDescriptor(SLIDESHOW_FULLSCREEN_KEY, ServerSettingValueType.BOOLEAN)
)

internal val SERVER_SETTING_DESCRIPTORS = listOf(
    ServerSettingDescriptor(SERVER_URL_KEY, ServerSettingValueType.STRING),
    ServerSettingDescriptor(API_KEY_KEY, ServerSettingValueType.STRING),
    ServerSettingDescriptor(GRID_COLUMNS_KEY, ServerSettingValueType.INT),
    ServerSettingDescriptor(TIMELINE_GROUP_SIZE_KEY, ServerSettingValueType.STRING),
    ServerSettingDescriptor(LEGACY_TIMELINE_TARGET_ROW_HEIGHT_KEY, ServerSettingValueType.FLOAT),
    ServerSettingDescriptor(TIMELINE_TARGET_ROW_HEIGHT_KEY, ServerSettingValueType.FLOAT),
    ServerSettingDescriptor(ALBUM_TARGET_ROW_HEIGHT_KEY, ServerSettingValueType.FLOAT),
    ServerSettingDescriptor(PERSON_TARGET_ROW_HEIGHT_KEY, ServerSettingValueType.FLOAT),
    ServerSettingDescriptor(SEARCH_TARGET_ROW_HEIGHT_KEY, ServerSettingValueType.FLOAT),
    ServerSettingDescriptor(FAVORITES_TARGET_ROW_HEIGHT_KEY, ServerSettingValueType.FLOAT),
    ServerSettingDescriptor(VIEW_CONFIG_MOSAIC_ENABLED_KEY, ServerSettingValueType.BOOLEAN),
    ServerSettingDescriptor(VIEW_CONFIG_MOSAIC_FAMILIES_KEY, ServerSettingValueType.STRING),
    ServerSettingDescriptor(VIEW_CONFIG_CACHE_MOSAIC_RESULTS_KEY, ServerSettingValueType.BOOLEAN),
    ServerSettingDescriptor(VIEW_CONFIG_DISABLE_MOSAIC_ZOOM_KEY, ServerSettingValueType.BOOLEAN),
    ServerSettingDescriptor(VIEW_CONFIG_MOSAIC_COLUMN_COUNT_KEY, ServerSettingValueType.INT)
) + SLIDESHOW_SETTING_DESCRIPTORS

private val slideshowKeys = SLIDESHOW_SETTING_DESCRIPTORS.map { it.key }.toSet()
