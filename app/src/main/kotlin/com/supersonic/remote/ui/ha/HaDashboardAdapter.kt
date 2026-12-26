package com.supersonic.remote.ui.ha

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.supersonic.ha.model.HaDashboardItem
import com.supersonic.ha.model.HaEntity
import com.supersonic.remote.R
import com.supersonic.remote.ui.icons.MdiIconRegistry

data class HaRowModel(
    val item: HaDashboardItem,
    val entity: HaEntity?,
)

class HaDashboardAdapter(
    private val mdiIcons: MdiIconRegistry,
    private val onTileClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
    private val onTileLongClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
    private val onClimateStep: (HaEntity, Double) -> Unit,
    private val onClimateClick: (HaEntity) -> Unit,
) : ListAdapter<HaRowModel, RecyclerView.ViewHolder>(Diff) {

    override fun getItemViewType(position: Int): Int = when (getItem(position).item) {
        is HaDashboardItem.SectionHeader -> TYPE_SECTION
        is HaDashboardItem.ClimateCard -> TYPE_CLIMATE
        is HaDashboardItem.EntityTile -> TYPE_TILE
    }

    fun getSpanSize(position: Int): Int {
        if (position < 0 || position >= itemCount) return 1
        return when (val item = getItem(position).item) {
            is HaDashboardItem.SectionHeader -> 2
            is HaDashboardItem.ClimateCard -> 2
            is HaDashboardItem.EntityTile -> if (item.spanFullWidth) 2 else 1
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_SECTION -> SectionVH(inflater.inflate(R.layout.item_ha_section, parent, false))
            TYPE_CLIMATE -> ClimateVH(inflater.inflate(R.layout.item_ha_climate, parent, false), mdiIcons)
            else -> TileVH(inflater.inflate(R.layout.item_ha_tile, parent, false), mdiIcons)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val row = getItem(position)
        when (holder) {
            is SectionVH -> holder.bind(row.item as HaDashboardItem.SectionHeader)
            is ClimateVH -> holder.bind(
                row.item as HaDashboardItem.ClimateCard,
                row.entity,
                onClimateStep,
                onClimateClick,
            )
            is TileVH -> holder.bind(
                row.item as HaDashboardItem.EntityTile,
                row.entity,
                onTileClick,
                onTileLongClick,
            )
        }
    }

    class SectionVH(view: View) : RecyclerView.ViewHolder(view) {
        private val title: TextView = view.findViewById(R.id.sectionTitle)
        fun bind(item: HaDashboardItem.SectionHeader) {
            title.text = item.title
        }
    }

    class TileVH(view: View, private val mdiIcons: MdiIconRegistry) : RecyclerView.ViewHolder(view) {
        private val root: LinearLayout = view.findViewById(R.id.tileRoot)
        private val icon: TextView = view.findViewById(R.id.tileIcon)
        private val name: TextView = view.findViewById(R.id.tileName)
        private val state: TextView = view.findViewById(R.id.tileState)

        init {
            icon.typeface = mdiIcons.typeface
        }

        fun bind(
            item: HaDashboardItem.EntityTile,
            entity: HaEntity?,
            onClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
            onLongClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
        ) {
            val ctx = root.context
            if (entity == null) {
                icon.text = mdiIcons.glyphFor(item.customIcon, item.entityId.substringBefore('.'), false)
                icon.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                name.text = item.customName ?: item.entityId.substringAfter('.').replace('_', ' ')
                state.text = "Loading…"
                root.setBackgroundResource(R.drawable.bg_card_tile)
                root.alpha = 0.65f
                root.setOnClickListener(null)
                root.setOnLongClickListener(null)
                return
            }

            val isOn = entity.isOn
            val isLight = entity.domain == "light"
            icon.text = mdiIcons.glyphFor(item.customIcon ?: entity.icon, entity.domain, isOn)
            name.text = item.customName ?: entity.friendlyName
            state.text = entity.formattedState()

            if (entity.isUnavailable) {
                root.alpha = 0.5f
                root.setBackgroundResource(R.drawable.bg_card_tile)
                icon.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
            } else if (isOn) {
                root.alpha = 1f
                if (isLight) {
                    root.setBackgroundResource(R.drawable.bg_card_light_active)
                    val rgb = entity.rgbColor
                    val tint = if (rgb != null) {
                        Color.rgb(rgb.first, rgb.second, rgb.third)
                    } else {
                        ContextCompat.getColor(ctx, R.color.accent_light)
                    }
                    icon.setTextColor(tint)
                } else {
                    root.setBackgroundResource(R.drawable.bg_card_ha_active)
                    icon.setTextColor(ContextCompat.getColor(ctx, R.color.accent_ha))
                }
            } else {
                root.alpha = 1f
                root.setBackgroundResource(R.drawable.bg_card_tile)
                icon.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }

            root.setOnClickListener { onClick(item, entity) }
            root.setOnLongClickListener {
                onLongClick(item, entity)
                true
            }
        }
    }

    class ClimateVH(view: View, private val mdiIcons: MdiIconRegistry) : RecyclerView.ViewHolder(view) {
        private val root: LinearLayout = view.findViewById(R.id.climateRoot)
        private val icon: TextView = view.findViewById(R.id.climateIcon)
        private val name: TextView = view.findViewById(R.id.climateName)
        private val subtitle: TextView = view.findViewById(R.id.climateSubtitle)
        private val target: TextView = view.findViewById(R.id.climateTarget)
        private val minus: TextView = view.findViewById(R.id.climateMinus)
        private val plus: TextView = view.findViewById(R.id.climatePlus)

        init {
            icon.typeface = mdiIcons.typeface
        }

        fun bind(
            item: HaDashboardItem.ClimateCard,
            entity: HaEntity?,
            onStep: (HaEntity, Double) -> Unit,
            onClick: (HaEntity) -> Unit,
        ) {
            val ctx = root.context
            icon.text = mdiIcons.glyphFor(entity?.icon, "climate", entity?.isOn == true)
            if (entity == null) {
                name.text = item.customName ?: item.entityId
                subtitle.text = "Loading…"
                target.text = "--"
                minus.setOnClickListener(null)
                plus.setOnClickListener(null)
                root.setOnClickListener(null)
                return
            }

            name.text = item.customName ?: entity.friendlyName
            val cur = entity.currentTemperature?.let { "Now ${HaEntity.formatTemp(it)}" }.orEmpty()
            val mode = entity.state.replace('_', ' ').replaceFirstChar { it.titlecase() }
            subtitle.text = if (cur.isNotEmpty()) "$mode · $cur" else mode
            target.text = entity.targetTemperature?.let { HaEntity.formatTemp(it) } ?: "--"

            val colorRes = when (entity.state) {
                "heat" -> R.color.accent_heat
                "cool" -> R.color.accent_cool
                "heat_cool", "auto" -> R.color.accent_ha
                else -> R.color.text_secondary
            }
            icon.setTextColor(ContextCompat.getColor(ctx, colorRes))
            root.setBackgroundResource(if (entity.isOn) R.drawable.bg_card_ha_active else R.drawable.bg_card_tile)

            minus.setOnClickListener { onStep(entity, -entity.targetTempStep) }
            plus.setOnClickListener { onStep(entity, entity.targetTempStep) }
            root.setOnClickListener { onClick(entity) }
        }
    }

    private object Diff : DiffUtil.ItemCallback<HaRowModel>() {
        override fun areItemsTheSame(oldItem: HaRowModel, newItem: HaRowModel): Boolean =
            oldItem.item.stableId == newItem.item.stableId

        override fun areContentsTheSame(oldItem: HaRowModel, newItem: HaRowModel): Boolean =
            oldItem == newItem
    }

    companion object {
        private const val TYPE_SECTION = 0
        private const val TYPE_TILE = 1
        private const val TYPE_CLIMATE = 2
    }
}
