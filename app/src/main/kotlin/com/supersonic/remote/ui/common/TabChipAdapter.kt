package com.supersonic.remote.ui.common

import android.view.LayoutInflater
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.supersonic.remote.R

data class TabChipItem(
    val id: String,
    val label: String,
)

class TabChipAdapter(
    private val onChipSelected: (Int, TabChipItem) -> Unit,
) : RecyclerView.Adapter<TabChipAdapter.VH>() {

    private var items: List<TabChipItem> = emptyList()
    private var selectedIndex: Int = 0

    fun submit(newItems: List<TabChipItem>, selected: Int) {
        items = newItems
        selectedIndex = selected.coerceIn(0, maxOf(0, newItems.size - 1))
        notifyDataSetChanged()
    }

    fun setSelected(index: Int) {
        if (index == selectedIndex) return
        val prev = selectedIndex
        selectedIndex = index
        notifyItemChanged(prev)
        notifyItemChanged(index)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_tab_chip, parent, false) as TextView
        return VH(view)
    }

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: VH, position: Int) {
        val item = items[position]
        val isSelected = position == selectedIndex
        val tv = holder.chip
        tv.text = item.label
        tv.setBackgroundResource(if (isSelected) R.drawable.bg_chip_selected else R.drawable.bg_chip)
        tv.setTextColor(
            ContextCompat.getColor(
                tv.context,
                if (isSelected) R.color.text_on_accent else R.color.text_primary,
            ),
        )
        tv.setOnClickListener {
            val adapterPos = holder.bindingAdapterPosition
            if (adapterPos != RecyclerView.NO_POSITION) {
                onChipSelected(adapterPos, items[adapterPos])
            }
        }
    }

    class VH(val chip: TextView) : RecyclerView.ViewHolder(chip)
}
