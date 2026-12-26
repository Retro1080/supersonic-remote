package com.supersonic.ha

import com.supersonic.ha.model.DashboardSource
import com.supersonic.ha.model.HaArea
import com.supersonic.ha.model.HaDashboard
import com.supersonic.ha.model.HaDashboardItem
import com.supersonic.ha.model.HaDashboardTab
import com.supersonic.ha.model.HaDevice
import com.supersonic.ha.model.HaEntity
import com.supersonic.ha.model.HaEntityRegistryDisplayEntry
import com.supersonic.ha.model.HaEntityRegistryDisplayResponse

object AreaDashboardBuilder {
    val ACTIONABLE_DOMAINS = listOf(
        "climate",
        "light",
        "switch",
        "fan",
        "cover",
        "lock",
        "scene",
        "script",
        "button",
        "input_boolean",
        "vacuum",
        "alarm_control_panel",
        "media_player",
    )

    val SENSOR_DOMAINS = listOf("sensor", "binary_sensor")

    val SUPPORTED_DOMAINS: Set<String> = (ACTIONABLE_DOMAINS + SENSOR_DOMAINS).toSet()

    private val EXCLUDED_CATEGORIES = setOf("diagnostic", "config")

    fun build(
        areas: List<HaArea>,
        devices: List<HaDevice>,
        registry: HaEntityRegistryDisplayResponse?,
        entities: Map<String, HaEntity>,
        favoriteEntityIds: Set<String>,
    ): HaDashboard {
        val deviceAreaById = devices.associate { it.id to it.areaId }
        val regById = registry?.entities?.associateBy { it.entityId }.orEmpty()
        val categories = registry?.entityCategories.orEmpty()

        val areaMap = areas.associateBy { it.areaId }
        val areaBuckets = linkedMapOf<String, MutableList<HaEntity>>()
        val unassignedActionable = mutableListOf<HaEntity>()

        for (entity in entities.values) {
            if (entity.domain !in SUPPORTED_DOMAINS) continue
            val reg = regById[entity.entityId]
            if (reg != null) {
                if (reg.hidden) continue
                val catName = reg.entityCategory?.let { categories[it] }
                if (catName in EXCLUDED_CATEGORIES && entity.entityId !in favoriteEntityIds) continue
            }
            val resolvedAreaId = reg?.areaId?.takeIf { it.isNotBlank() }
                ?: reg?.deviceId?.let { deviceAreaById[it] }?.takeIf { it.isNotBlank() }

            if (resolvedAreaId != null && resolvedAreaId in areaMap) {
                areaBuckets.getOrPut(resolvedAreaId) { mutableListOf() }.add(entity)
            } else if (entity.domain in ACTIONABLE_DOMAINS) {
                unassignedActionable.add(entity)
            }
        }

        val tabs = mutableListOf<HaDashboardTab>()

        if (favoriteEntityIds.isNotEmpty()) {
            val favEntities = favoriteEntityIds.mapNotNull { entities[it] }
            if (favEntities.isNotEmpty()) {
                tabs.add(
                    HaDashboardTab(
                        id = "favorites",
                        title = "Favorites",
                        icon = "mdi:star",
                        items = toItems("favorites", favEntities, regById),
                    ),
                )
            }
        }

        val sortedAreas = areas
            .filter { !areaBuckets[it.areaId].isNullOrEmpty() }
            .sortedBy { it.name.lowercase() }

        for (area in sortedAreas) {
            val bucket = areaBuckets[area.areaId].orEmpty()
            tabs.add(
                HaDashboardTab(
                    id = area.areaId,
                    title = area.name,
                    icon = area.icon ?: "mdi:home-outline",
                    items = toItems(area.areaId, bucket, regById),
                ),
            )
        }

        if (unassignedActionable.isNotEmpty()) {
            tabs.add(
                HaDashboardTab(
                    id = "other",
                    title = "Other",
                    icon = "mdi:dots-grid",
                    items = toItems("other", unassignedActionable, regById),
                ),
            )
        }

        if (tabs.isEmpty()) {
            tabs.add(HaDashboardTab(id = "empty", title = "Home", icon = "mdi:home"))
        }

        return HaDashboard(source = DashboardSource.AREAS, tabs = tabs)
    }

    private fun toItems(
        tabId: String,
        rawEntities: List<HaEntity>,
        regById: Map<String, HaEntityRegistryDisplayEntry>,
    ): List<HaDashboardItem> {
        val actionable = rawEntities
            .filter { it.domain in ACTIONABLE_DOMAINS }
            .sortedWith(
                compareBy<HaEntity> { ACTIONABLE_DOMAINS.indexOf(it.domain) }
                    .thenBy { (regById[it.entityId]?.name ?: it.friendlyName).lowercase() },
            )
        val sensors = rawEntities
            .filter { it.domain in SENSOR_DOMAINS }
            .sortedBy { (regById[it.entityId]?.name ?: it.friendlyName).lowercase() }

        val items = mutableListOf<HaDashboardItem>()
        for (e in actionable) {
            val customName = regById[e.entityId]?.name
            val customIcon = regById[e.entityId]?.icon
            if (e.domain == "climate") {
                items.add(HaDashboardItem.ClimateCard(e.entityId, customName, "climate:${tabId}_${e.entityId}"))
            } else {
                items.add(
                    HaDashboardItem.EntityTile(
                        entityId = e.entityId,
                        customName = customName,
                        customIcon = customIcon,
                        spanFullWidth = e.domain == "media_player",
                        stableId = "tile:${tabId}_${e.entityId}",
                    ),
                )
            }
        }
        if (sensors.isNotEmpty()) {
            items.add(HaDashboardItem.SectionHeader("Sensors", "hdr:${tabId}_sensors"))
            for (s in sensors) {
                items.add(
                    HaDashboardItem.EntityTile(
                        entityId = s.entityId,
                        customName = regById[s.entityId]?.name,
                        customIcon = regById[s.entityId]?.icon,
                        stableId = "tile:${tabId}_${s.entityId}",
                    ),
                )
            }
        }
        return items
    }
}
