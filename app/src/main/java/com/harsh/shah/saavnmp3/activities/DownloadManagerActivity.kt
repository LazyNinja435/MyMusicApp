package com.harsh.shah.saavnmp3.activities

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.harsh.shah.saavnmp3.adapters.ActivityDownloadManagerListAdapter
import com.harsh.shah.saavnmp3.databinding.ActivityDownloadManagerBinding
import com.harsh.shah.saavnmp3.utils.MiniPlayerHelper
import com.harsh.shah.saavnmp3.utils.MusicPlayerManager
import com.harsh.shah.saavnmp3.utils.QueueTrack
import com.harsh.shah.saavnmp3.utils.ThemeManager
import com.harsh.shah.saavnmp3.utils.TrackDownloader
import kotlinx.coroutines.launch

class DownloadManagerActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        val binding = ActivityDownloadManagerBinding.inflate(layoutInflater)
        setContentView(binding.root)
        MiniPlayerHelper.initMiniPlayer(this)

        val widthDp = resources.configuration.screenWidthDp
        val spanCount = if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE || widthDp >= 600) {
            maxOf(2, widthDp / 320)
        } else {
            1
        }
        val adapter = ActivityDownloadManagerListAdapter(lifecycleScope)
        binding.recyclerView.layoutManager = GridLayoutManager(this, spanCount)
        binding.recyclerView.adapter = adapter
        binding.recyclerView.setHasFixedSize(true)

        binding.btnPlayAllDownloads.setOnClickListener {
            val loaded = adapter.getLoadedTracks()
            val queueTracks = loaded.mapNotNull { track ->
                val id = track.trackUID?.takeIf { it.isNotBlank() }
                    ?: track.file?.absolutePath
                    ?: return@mapNotNull null
                QueueTrack(id = id, title = track.title, artist = track.artist)
            }
            if (queueTracks.isEmpty()) {
                Toast.makeText(this, "No downloaded tracks available", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            MusicPlayerManager.playFromQueue(queueTracks)
            startActivity(
                Intent(this, MusicOverviewActivity::class.java)
                    .putExtra("id", queueTracks.first().id)
                    .putExtra("from_mini_player", true)
            )
        }

        lifecycleScope.launch {
            TrackDownloader.downloadedTrackBatches(applicationContext).collect { batch ->
                adapter.append(batch)
                if (adapter.itemCount > 0) binding.downloadsProgress.isVisible = false
            }
            binding.downloadsProgress.isVisible = false
            binding.downloadsEmpty.isVisible = adapter.itemCount == 0
        }
        adapter.registerAdapterDataObserver(object : androidx.recyclerview.widget.RecyclerView.AdapterDataObserver() {
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
                binding.downloadsEmpty.isVisible = adapter.itemCount == 0 && !binding.downloadsProgress.isVisible
            }

            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                binding.downloadsEmpty.isVisible = false
            }
        })
    }

    override fun onResume() {
        super.onResume()
        MiniPlayerHelper.onActivityResume(this)
    }

    override fun onPause() {
        super.onPause()
        MiniPlayerHelper.onActivityPause(this)
    }

    fun backPress(view: View?) {
        finish()
    }
}
