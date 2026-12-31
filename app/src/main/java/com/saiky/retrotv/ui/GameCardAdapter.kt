package com.saiky.retrotv.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.saiky.retrotv.data.GameItem
import com.saiky.retrotv.data.GameRepository
import com.saiky.retrotv.databinding.ItemDockCardBinding
import com.saiky.retrotv.databinding.ItemGridCardBinding

class GameDockAdapter(
    private val repository: GameRepository,
    private val onFocusGame: (GameItem) -> Unit,
    private val onPlayClick: (GameItem) -> Unit,
    private val onLongPress: (GameItem) -> Unit,
) : ListAdapter<GameItem, GameDockAdapter.DockViewHolder>(GAME_DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DockViewHolder {
        val binding = ItemDockCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return DockViewHolder(binding)
    }

    override fun onBindViewHolder(holder: DockViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class DockViewHolder(
        private val binding: ItemDockCardBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: GameItem) {
            binding.artwork.bind(item, repository.findUserCoverFile(item.id))
            binding.tvFavMark.visibility = if (item.isFavorite) View.VISIBLE else View.GONE

            binding.cardRoot.setOnClickListener { onPlayClick(item) }
            binding.cardRoot.setOnLongClickListener {
                onLongPress(item)
                true
            }
            binding.cardRoot.setOnFocusChangeListener { view, hasFocus ->
                val scale = if (hasFocus) 1.06f else 1.0f
                val transY = if (hasFocus) -6f else 0f
                view.animate()
                    .scaleX(scale)
                    .scaleY(scale)
                    .translationY(transY)
                    .setDuration(140L)
                    .start()
                // Lift the direct RecyclerView child so the focused card renders above neighbors
                binding.root.translationZ = if (hasFocus) 24f else 0f
                view.elevation = if (hasFocus) 20f else 2f
                if (hasFocus) onFocusGame(item)
            }
        }
    }
}

class GameGridAdapter(
    private val repository: GameRepository,
    private val onFocusGame: (GameItem) -> Unit,
    private val onPlayClick: (GameItem) -> Unit,
    private val onLongPress: (GameItem) -> Unit,
) : ListAdapter<GameItem, GameGridAdapter.GridViewHolder>(GAME_DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GridViewHolder {
        val binding = ItemGridCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false,
        )
        return GridViewHolder(binding)
    }

    override fun onBindViewHolder(holder: GridViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class GridViewHolder(
        private val binding: ItemGridCardBinding,
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: GameItem) {
            binding.artwork.bind(item, repository.findUserCoverFile(item.id))
            binding.tvFavMark.visibility = if (item.isFavorite) View.VISIBLE else View.GONE
            binding.tvGridTitle.text = item.title
            binding.tvGridMeta.text = "${item.system.shortLabel}  ·  ${item.displaySize()}"

            binding.cardRoot.setOnClickListener { onPlayClick(item) }
            binding.cardRoot.setOnLongClickListener {
                onLongPress(item)
                true
            }
            binding.cardRoot.setOnFocusChangeListener { view, hasFocus ->
                val scale = if (hasFocus) 1.05f else 1.0f
                view.animate()
                    .scaleX(scale)
                    .scaleY(scale)
                    .setDuration(130L)
                    .start()
                binding.root.translationZ = if (hasFocus) 20f else 0f
                view.elevation = if (hasFocus) 16f else 2f
                if (hasFocus) onFocusGame(item)
            }
        }
    }
}

private val GAME_DIFF = object : DiffUtil.ItemCallback<GameItem>() {
    override fun areItemsTheSame(oldItem: GameItem, newItem: GameItem): Boolean {
        return oldItem.id == newItem.id
    }

    override fun areContentsTheSame(oldItem: GameItem, newItem: GameItem): Boolean {
        return oldItem == newItem
    }
}
