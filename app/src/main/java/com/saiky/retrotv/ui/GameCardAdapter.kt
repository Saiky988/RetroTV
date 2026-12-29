package com.saiky.retrotv.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.saiky.retrotv.data.GameItem
import com.saiky.retrotv.databinding.ItemGameCardBinding

class GameCardAdapter(
    private val onPlayClick: (GameItem) -> Unit,
    private val onLongPress: (GameItem) -> Unit,
) : ListAdapter<GameItem, GameCardAdapter.GameViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GameViewHolder {
        val binding = ItemGameCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return GameViewHolder(binding)
    }

    override fun onBindViewHolder(holder: GameViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class GameViewHolder(
        private val binding: ItemGameCardBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: GameItem) {
            binding.tvGameTitle.text = item.title
            binding.tvInitials.text = item.initials()
            binding.tvSystemBadge.text = item.system.shortLabel
            binding.tvPlayersBadge.text = if (item.players >= 2) "1–2P" else "1P"
            binding.tvUserBadge.visibility = if (item.isUserAdded) View.VISIBLE else View.GONE

            val metaParts = buildList {
                add(item.system.displayName.substringBefore(" ("))
                add(item.displaySize())
                if (item.lastPlayedAt > 0L) add("Đã chơi")
            }
            binding.tvGameMeta.text = metaParts.joinToString(" • ")

            val artBg = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(
                    item.system.gradientStartHex.toInt(),
                    item.system.gradientEndHex.toInt(),
                ),
            ).apply {
                cornerRadius = 18f
            }
            binding.artworkContainer.background = artBg

            val badgeBg = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 10f
                setColor(item.system.accentColorHex.toInt())
            }
            binding.tvSystemBadge.background = badgeBg
            binding.tvInitials.setTextColor(Color.WHITE)

            binding.cardRoot.setOnClickListener { onPlayClick(item) }
            binding.cardRoot.setOnLongClickListener {
                onLongPress(item)
                true
            }
            binding.cardRoot.setOnFocusChangeListener { view, hasFocus ->
                val targetScale = if (hasFocus) 1.055f else 1.0f
                view.animate()
                    .scaleX(targetScale)
                    .scaleY(targetScale)
                    .setDuration(120L)
                    .start()
                view.elevation = if (hasFocus) 16f else 2f
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<GameItem>() {
            override fun areItemsTheSame(oldItem: GameItem, newItem: GameItem): Boolean {
                return oldItem.id == newItem.id
            }

            override fun areContentsTheSame(oldItem: GameItem, newItem: GameItem): Boolean {
                return oldItem == newItem
            }
        }
    }
}
