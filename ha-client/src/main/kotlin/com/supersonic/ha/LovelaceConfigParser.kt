package com.supersonic.ha

import com.supersonic.ha.model.DashboardSource
import com.supersonic.ha.model.HaDashboard
import com.supersonic.ha.model.HaDashboardItem
import com.supersonic.ha.model.HaDashboardTab
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

object LovelaceConfigParser {
    fun parse(configJson: JsonObject): HaDashboard? {
        val views = configJson["views"] as? JsonArray ?: return null
        val tabs = mutableListOf<HaDashboardTab>()

        views.forEachIndexed { viewIndex, viewEl ->
            val view = viewEl as? JsonObject ?: return@forEachIndexed
            val title = view.str("title")
                ?: view.str("path")?.replaceFirstChar { it.titlecase() }
                ?: "View ${viewIndex + 1}"
            val id = view.str("path") ?: "view_$viewIndex"
            val icon = view.str("icon")
            val items = mutableListOf<HaDashboardItem>()
            var seq = 0

            val sections = view["sections"] as? JsonArray
            if (sections != null) {
                for (secEl in sections) {
                    val sec = secEl as? JsonObject ?: continue
                    val secTitle = sec.str("title")
                    if (!secTitle.isNullOrBlank()) {
                        items.add(HaDashboardItem.SectionHeader(secTitle, "hdr:${id}_${seq++}"))
                    }
                    val cards = sec["cards"] as? JsonArray ?: continue
                    for (cardEl in cards) {
                        val card = cardEl as? JsonObject ?: continue
                        parseCard(card, id, items) { seq++ }
                    }
                }
            }

            val cards = view["cards"] as? JsonArray
            if (cards != null) {
                for (cardEl in cards) {
                    val card = cardEl as? JsonObject ?: continue
                    parseCard(card, id, items) { seq++ }
                }
            }

            if (items.isNotEmpty()) {
                tabs.add(HaDashboardTab(id = id, title = title, icon = icon, items = items))
            }
        }

        if (tabs.isEmpty()) return null
        val dashboard = HaDashboard(source = DashboardSource.LOVELACE, tabs = tabs)
        return if (dashboard.isEmpty) null else dashboard
    }

    fun referencedEntityIds(dashboard: HaDashboard): Set<String> {
        val out = linkedSetOf<String>()
        for (tab in dashboard.tabs) {
            for (item in tab.items) {
                when (item) {
                    is HaDashboardItem.EntityTile -> out.add(item.entityId)
                    is HaDashboardItem.ClimateCard -> out.add(item.entityId)
                    is HaDashboardItem.SectionHeader -> Unit
                }
            }
        }
        return out
    }

    private fun parseCard(
        card: JsonObject,
        tabId: String,
        out: MutableList<HaDashboardItem>,
        nextSeq: () -> Int,
    ) {
        val type = card.str("type")?.lowercase().orEmpty()
        when (type) {
            "heading" -> {
                val heading = card.str("heading")
                if (!heading.isNullOrBlank()) {
                    out.add(HaDashboardItem.SectionHeader(heading, "hdr:${tabId}_${nextSeq()}"))
                }
            }
            "grid", "vertical-stack", "horizontal-stack" -> {
                val title = card.str("title")
                if (!title.isNullOrBlank()) {
                    out.add(HaDashboardItem.SectionHeader(title, "hdr:${tabId}_${nextSeq()}"))
                }
                val children = card["cards"] as? JsonArray ?: return
                for (child in children) {
                    val childObj = child as? JsonObject ?: continue
                    parseCard(childObj, tabId, out, nextSeq)
                }
            }
            "conditional" -> {
                val inner = card["card"] as? JsonObject ?: return
                parseCard(inner, tabId, out, nextSeq)
            }
            "thermostat" -> {
                val entityId = card.str("entity") ?: return
                out.add(
                    HaDashboardItem.ClimateCard(
                        entityId = entityId,
                        customName = card.str("name"),
                        stableId = "climate:${tabId}_${nextSeq()}_$entityId",
                    ),
                )
            }
            "entities", "glance" -> {
                val title = card.str("title")
                if (!title.isNullOrBlank()) {
                    out.add(HaDashboardItem.SectionHeader(title, "hdr:${tabId}_${nextSeq()}"))
                }
                val entities = card["entities"] as? JsonArray ?: return
                for (entryEl in entities) {
                    when (entryEl) {
                        is JsonPrimitive -> {
                            val entityId = entryEl.contentOrNull ?: continue
                            if (entityId.contains('.')) {
                                out.add(
                                    HaDashboardItem.EntityTile(
                                        entityId = entityId,
                                        stableId = "tile:${tabId}_${nextSeq()}_$entityId",
                                    ),
                                )
                            }
                        }
                        is JsonObject -> {
                            val entityId = entryEl.str("entity") ?: continue
                            if (entityId.contains('.')) {
                                out.add(
                                    HaDashboardItem.EntityTile(
                                        entityId = entityId,
                                        customName = entryEl.str("name"),
                                        customIcon = entryEl.str("icon"),
                                        stableId = "tile:${tabId}_${nextSeq()}_$entityId",
                                    ),
                                )
                            }
                        }
                        else -> Unit
                    }
                }
            }
            "media-control" -> {
                val entityId = card.str("entity") ?: return
                out.add(
                    HaDashboardItem.EntityTile(
                        entityId = entityId,
                        customName = card.str("name"),
                        customIcon = card.str("icon"),
                        spanFullWidth = true,
                        stableId = "tile:${tabId}_${nextSeq()}_$entityId",
                    ),
                )
            }
            "tile", "button", "light", "entity", "sensor" -> {
                val entityId = card.str("entity") ?: return
                out.add(
                    HaDashboardItem.EntityTile(
                        entityId = entityId,
                        customName = card.str("name"),
                        customIcon = card.str("icon"),
                        spanFullWidth = false,
                        stableId = "tile:${tabId}_${nextSeq()}_$entityId",
                    ),
                )
            }
            else -> {
                // Unknown/custom card: gracefully keep it if it declares a valid entity ID.
                val entityId = card.str("entity") ?: return
                if (entityId.contains('.')) {
                    out.add(
                        HaDashboardItem.EntityTile(
                            entityId = entityId,
                            customName = card.str("name"),
                            customIcon = card.str("icon"),
                            stableId = "tile:${tabId}_${nextSeq()}_$entityId",
                        ),
                    )
                }
            }
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
}
