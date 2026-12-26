package com.supersonic.ha.model

enum class DashboardSource {
    LOVELACE,
    AREAS,
}

data class HaDashboard(
    val source: DashboardSource,
    val tabs: List<HaDashboardTab>,
) {
    val isEmpty: Boolean
        get() = tabs.all { tab ->
            tab.items.none { it is HaDashboardItem.EntityTile || it is HaDashboardItem.ClimateCard }
        }
}

data class HaDashboardTab(
    val id: String,
    val title: String,
    val icon: String? = null,
    val items: List<HaDashboardItem> = emptyList(),
)

sealed class HaDashboardItem {
    abstract val stableId: String

    data class SectionHeader(
        val title: String,
        override val stableId: String = "hdr:$title",
    ) : HaDashboardItem()

    data class EntityTile(
        val entityId: String,
        val customName: String? = null,
        val customIcon: String? = null,
        val spanFullWidth: Boolean = false,
        override val stableId: String = "tile:$entityId",
    ) : HaDashboardItem()

    data class ClimateCard(
        val entityId: String,
        val customName: String? = null,
        override val stableId: String = "climate:$entityId",
    ) : HaDashboardItem()
}
