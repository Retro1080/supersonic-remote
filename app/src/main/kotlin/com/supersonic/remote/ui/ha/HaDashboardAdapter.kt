package com.supersonic.remote.ui.ha

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.supersonic.ha.model.HaDashboardItem
import com.supersonic.ha.model.HaEntity
import com.supersonic.ha.model.HaPercentageSpec
import com.supersonic.remote.R
import com.supersonic.remote.ui.icons.MdiIconRegistry
import kotlin.math.abs
import kotlin.math.roundToInt

data class HaRowModel(
    val item: HaDashboardItem,
    val entity: HaEntity?,
)

class HaDashboardAdapter(
    private val mdiIcons: MdiIconRegistry,
    private val onTileClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
    private val onTileLongClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
    private val onTilePercentageChange: (HaEntity, HaPercentageSpec, Int) -> Unit,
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
                onTilePercentageChange,
            )
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is TileVH) {
            holder.cancelPendingTouch()
        }
        super.onViewRecycled(holder)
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

        private val density = view.resources.displayMetrics.density
        private val progressDrawable = TileProgressDrawable(
            cornerRadiusPx = 8f * density,
            strokeWidthPx = 1f * density,
        )
        private val touchSlop = ViewConfiguration.get(view.context).scaledTouchSlop
        private val longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong()
        private val handler = Handler(Looper.getMainLooper())

        private var boundItem: HaDashboardItem.EntityTile? = null
        private var boundEntity: HaEntity? = null
        private var boundSpec: HaPercentageSpec? = null
        private var currentAccentColor: Int = Color.TRANSPARENT
        private var currentBaseColor: Int = Color.TRANSPARENT
        private var currentFillColor: Int = Color.TRANSPARENT
        private var currentStrokeColor: Int = Color.TRANSPARENT

        private var isDragging = false
        private var didLongPress = false
        private var startX = 0f
        private var startY = 0f
        private var startPercent = 0
        private var currentDragPercent = 0
        private var lastSentPercent = -1
        private var lastSendMs = 0L

        private var pendingLongPress: Runnable? = null

        init {
            icon.typeface = mdiIcons.typeface
        }

        fun cancelPendingTouch() {
            pendingLongPress?.let { handler.removeCallbacks(it) }
            pendingLongPress = null
            isDragging = false
            didLongPress = false
        }

        @SuppressLint("ClickableViewAccessibility")
        fun bind(
            item: HaDashboardItem.EntityTile,
            entity: HaEntity?,
            onClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
            onLongClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
            onPercentageChange: (HaEntity, HaPercentageSpec, Int) -> Unit,
        ) {
            val ctx = root.context
            if (entity == null) {
                cancelPendingTouch()
                boundItem = item
                boundEntity = null
                boundSpec = null
                icon.text = mdiIcons.glyphFor(item.customIcon, item.entityId.substringBefore('.'), false)
                icon.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                name.text = item.customName ?: item.entityId.substringAfter('.').replace('_', ' ')
                state.text = "Loading…"
                root.setBackgroundResource(R.drawable.bg_card_tile)
                root.alpha = 0.65f
                root.setOnTouchListener(null)
                root.setOnClickListener(null)
                root.setOnLongClickListener(null)
                return
            }

            // If we're actively dragging this same entity, keep the finger's live value on screen.
            val sameEntity = boundEntity?.entityId == entity.entityId
            boundItem = item
            boundEntity = entity
            val spec = HaPercentageSpec.from(entity)
            boundSpec = spec

            val isOn = entity.isOn
            val isLight = entity.domain == "light"
            val isMedia = entity.domain == "media_player"

            icon.text = mdiIcons.glyphFor(item.customIcon ?: entity.icon, entity.domain, isOn)
            name.text = item.customName ?: entity.friendlyName

            if (entity.isUnavailable) {
                cancelPendingTouch()
                state.text = entity.formattedState()
                root.alpha = 0.5f
                root.setBackgroundResource(R.drawable.bg_card_tile)
                icon.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                root.setOnTouchListener(null)
                root.setOnClickListener { onClick(item, entity) }
                root.setOnLongClickListener {
                    onLongClick(item, entity)
                    true
                }
                return
            }

            val accentColor = when {
                isLight -> {
                    val rgb = entity.rgbColor
                    if (rgb != null && isOn) {
                        Color.rgb(rgb.first, rgb.second, rgb.third)
                    } else {
                        ContextCompat.getColor(ctx, R.color.accent_light)
                    }
                }
                isMedia -> ContextCompat.getColor(ctx, R.color.accent_ma)
                else -> ContextCompat.getColor(ctx, R.color.accent_ha)
            }

            if (spec != null) {
                val baseColor = ContextCompat.getColor(ctx, R.color.bg_card)
                val activeFillColor = TileProgressDrawable.withAlpha(accentColor, if (isLight) 72 else 66)
                val inactiveStroke = ContextCompat.getColor(ctx, R.color.border_subtle)
                val activeStroke = when {
                    isLight -> if (entity.rgbColor != null && isOn) {
                        accentColor
                    } else {
                        ContextCompat.getColor(ctx, R.color.border_light_active)
                    }
                    isMedia -> ContextCompat.getColor(ctx, R.color.border_ma_active)
                    else -> ContextCompat.getColor(ctx, R.color.border_ha_active)
                }

                val displayPct = if (isDragging && sameEntity) currentDragPercent else spec.percent
                val strokeColor = if (displayPct > 0 || isOn || (isDragging && sameEntity)) {
                    activeStroke
                } else {
                    inactiveStroke
                }

                currentAccentColor = accentColor
                currentBaseColor = baseColor
                currentFillColor = activeFillColor
                currentStrokeColor = strokeColor

                root.alpha = 1f
                state.text = if (isDragging && sameEntity) {
                    spec.formatLabel(displayPct)
                } else if (isMedia) {
                    spec.formatLabel(displayPct)
                } else {
                    entity.formattedState()
                }
                icon.setTextColor(
                    if (displayPct > 0 || isOn) accentColor
                    else ContextCompat.getColor(ctx, R.color.text_secondary),
                )

                progressDrawable.configure(
                    baseColor = baseColor,
                    fillColor = activeFillColor,
                    strokeColor = strokeColor,
                    percent = displayPct,
                    dragging = isDragging && sameEntity,
                )
                if (root.background !== progressDrawable) {
                    root.background = progressDrawable
                }

                root.setOnClickListener(null)
                root.setOnLongClickListener(null)
                root.setOnTouchListener { v, event ->
                    handlePercentageTouch(
                        v = v,
                        event = event,
                        onClick = onClick,
                        onLongClick = onLongClick,
                        onPercentageChange = onPercentageChange,
                    )
                }
            } else {
                cancelPendingTouch()
                root.alpha = 1f
                state.text = entity.formattedState()
                if (isOn) {
                    if (isLight) {
                        root.setBackgroundResource(R.drawable.bg_card_light_active)
                    } else {
                        root.setBackgroundResource(R.drawable.bg_card_ha_active)
                    }
                    icon.setTextColor(accentColor)
                } else {
                    root.setBackgroundResource(R.drawable.bg_card_tile)
                    icon.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                }
                root.setOnTouchListener(null)
                root.setOnClickListener { onClick(item, entity) }
                root.setOnLongClickListener {
                    onLongClick(item, entity)
                    true
                }
            }
        }

        private fun handlePercentageTouch(
            v: View,
            event: MotionEvent,
            onClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
            onLongClick: (HaDashboardItem.EntityTile, HaEntity) -> Unit,
            onPercentageChange: (HaEntity, HaPercentageSpec, Int) -> Unit,
        ): Boolean {
            val item = boundItem ?: return false
            val entity = boundEntity ?: return false
            val spec = boundSpec ?: return false

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    startPercent = spec.percent
                    currentDragPercent = spec.percent
                    lastSentPercent = -1
                    lastSendMs = 0L
                    isDragging = false
                    didLongPress = false

                    pendingLongPress?.let { handler.removeCallbacks(it) }
                    val lp = Runnable {
                        if (!isDragging) {
                            didLongPress = true
                            onLongClick(item, entity)
                        }
                    }
                    pendingLongPress = lp
                    handler.postDelayed(lp, longPressTimeoutMs)
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - startX
                    val dy = event.y - startY

                    if (!isDragging) {
                        if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
                            isDragging = true
                            pendingLongPress?.let { handler.removeCallbacks(it) }
                            pendingLongPress = null
                            v.parent?.requestDisallowInterceptTouchEvent(true)
                        } else if (abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                            pendingLongPress?.let { handler.removeCallbacks(it) }
                            pendingLongPress = null
                            return false
                        } else {
                            return true
                        }
                    }

                    val width = v.width.coerceAtLeast(1)
                    val deltaPct = (dx / width.toFloat()) * 100f
                    val nextPct = (startPercent + deltaPct).roundToInt().coerceIn(0, 100)
                    currentDragPercent = nextPct

                    // Immediate visual feedback on tile fill & label.
                    state.text = spec.formatLabel(nextPct)
                    icon.setTextColor(
                        if (nextPct > 0) currentAccentColor
                        else ContextCompat.getColor(v.context, R.color.text_secondary),
                    )
                    progressDrawable.configure(
                        baseColor = currentBaseColor,
                        fillColor = currentFillColor,
                        strokeColor = if (nextPct > 0) currentAccentColor else currentStrokeColor,
                        percent = nextPct,
                        dragging = true,
                    )

                    val now = SystemClock.elapsedRealtime()
                    if (nextPct != lastSentPercent &&
                        (lastSentPercent == -1 || (now - lastSendMs >= DRAG_THROTTLE_MS && abs(nextPct - lastSentPercent) >= 2))
                    ) {
                        lastSentPercent = nextPct
                        lastSendMs = now
                        onPercentageChange(entity, spec, nextPct)
                    }
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    pendingLongPress?.let { handler.removeCallbacks(it) }
                    pendingLongPress = null

                    if (isDragging) {
                        val finalPct = currentDragPercent
                        isDragging = false
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        progressDrawable.configure(
                            baseColor = currentBaseColor,
                            fillColor = currentFillColor,
                            strokeColor = if (finalPct > 0) currentStrokeColor else ContextCompat.getColor(v.context, R.color.border_subtle),
                            percent = finalPct,
                            dragging = false,
                        )
                        if (finalPct != lastSentPercent) {
                            lastSentPercent = finalPct
                            onPercentageChange(entity, spec, finalPct)
                        }
                    } else if (!didLongPress) {
                        onClick(item, entity)
                    }
                    didLongPress = false
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    pendingLongPress?.let { handler.removeCallbacks(it) }
                    pendingLongPress = null
                    if (isDragging) {
                        val finalPct = currentDragPercent
                        isDragging = false
                        v.parent?.requestDisallowInterceptTouchEvent(false)
                        progressDrawable.configure(
                            baseColor = currentBaseColor,
                            fillColor = currentFillColor,
                            strokeColor = currentStrokeColor,
                            percent = finalPct,
                            dragging = false,
                        )
                    }
                    didLongPress = false
                    return true
                }
            }
            return false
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
        private const val DRAG_THROTTLE_MS = 180L
    }
}
