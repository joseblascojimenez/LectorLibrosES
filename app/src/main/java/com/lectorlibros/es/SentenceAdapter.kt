package com.lectorlibros.es

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView

class SentenceAdapter(
    private val onSentenceClick: (Int) -> Unit
) : RecyclerView.Adapter<SentenceAdapter.SentenceViewHolder>() {

    private var items: List<String> = emptyList()
    private var activeIndex: Int = -1

    fun submitList(newItems: List<String>, currentIndex: Int) {
        items = newItems
        activeIndex = currentIndex
        notifyDataSetChanged()
    }

    fun updateActiveIndex(newIndex: Int) {
        if (newIndex == activeIndex) return
        val oldIndex = activeIndex
        activeIndex = newIndex
        if (oldIndex in items.indices) notifyItemChanged(oldIndex)
        if (newIndex in items.indices) notifyItemChanged(newIndex)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): SentenceViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_sentence, parent, false)
        return SentenceViewHolder(view)
    }

    override fun onBindViewHolder(holder: SentenceViewHolder, position: Int) {
        holder.bind(items[position], position == activeIndex)
        holder.itemView.setOnClickListener { onSentenceClick(position) }
    }

    override fun getItemCount(): Int = items.size

    class SentenceViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val container: LinearLayout = itemView.findViewById(R.id.sentenceContainer)
        private val tvSentence: TextView = itemView.findViewById(R.id.tvSentence)

        fun bind(text: String, isActive: Boolean) {
            tvSentence.text = text
            val ctx = itemView.context
            if (isActive) {
                container.setBackgroundColor(ContextCompat.getColor(ctx, R.color.accent_soft))
                tvSentence.setTextColor(ContextCompat.getColor(ctx, R.color.text_primary))
            } else {
                container.setBackgroundColor(ContextCompat.getColor(ctx, android.R.color.transparent))
                tvSentence.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
            }
        }
    }
}
