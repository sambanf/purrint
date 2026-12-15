package id.my.blankpoof.purrint.history

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContract
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import id.my.blankpoof.purrint.R
import id.my.blankpoof.purrint.databinding.ActivityHistoryBinding
import id.my.blankpoof.purrint.databinding.ItemHistoryBinding
import id.my.blankpoof.purrint.print.TextAlign
import id.my.blankpoof.purrint.print.TextSize
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The list of past prints. Picking one hands it back to the print screen to restore. */
class HistoryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHistoryBinding
    private lateinit var history: PrintHistory
    private val adapter = HistoryAdapter(
        onPick = { entry ->
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_ID, entry.id))
            finish()
        },
        onDelete = { entry ->
            history.remove(entry)
            refresh()
        },
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityHistoryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        history = PrintHistory(this)

        binding.toolbar.setNavigationOnClickListener { finish() }
        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.actionClearHistory) confirmClear()
            true
        }
        binding.listHistory.adapter = adapter
        refresh()
    }

    /** Thumbnails are decoded off the main thread before the list is shown, all at once. */
    private fun refresh() {
        lifecycleScope.launch {
            val size = resources.getDimensionPixelSize(R.dimen.history_thumbnail)
            val (entries, thumbnails) = withContext(Dispatchers.IO) {
                val entries = history.all()
                entries to entries.associate { it.id to history.thumbnail(it, size) }
            }
            adapter.submit(entries, thumbnails)
            binding.textEmpty.isVisible = entries.isEmpty()
            binding.toolbar.menu.findItem(R.id.actionClearHistory)?.isEnabled = entries.isNotEmpty()
        }
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Clear history?")
            .setMessage("Every saved print will be removed. This cannot be undone.")
            .setPositiveButton("Clear") { _, _ ->
                history.clear()
                refresh()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Opens the history and returns the picked entry's id, or null if the user backed out. */
    class PickEntry : ActivityResultContract<Unit, String?>() {
        override fun createIntent(context: Context, input: Unit) =
            Intent(context, HistoryActivity::class.java)

        override fun parseResult(resultCode: Int, intent: Intent?): String? =
            intent?.getStringExtra(EXTRA_ID)?.takeIf { resultCode == Activity.RESULT_OK }
    }

    private companion object {
        const val EXTRA_ID = "id"
    }
}

private class HistoryAdapter(
    private val onPick: (HistoryEntry) -> Unit,
    private val onDelete: (HistoryEntry) -> Unit,
) : RecyclerView.Adapter<HistoryAdapter.Holder>() {

    private var entries: List<HistoryEntry> = emptyList()
    private var thumbnails: Map<String, Bitmap?> = emptyMap()

    @android.annotation.SuppressLint("NotifyDataSetChanged") // At most 50 short rows.
    fun submit(entries: List<HistoryEntry>, thumbnails: Map<String, Bitmap?>) {
        this.entries = entries
        this.thumbnails = thumbnails
        notifyDataSetChanged()
    }

    override fun getItemCount() = entries.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = Holder(
        ItemHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val entry = entries[position]
        with(holder.binding) {
            val thumbnail = thumbnails[entry.id]
            imageThumbnail.isVisible = thumbnail != null
            imageThumbnail.setImageBitmap(thumbnail)

            val displayText = entry.text.ifEmpty { entry.qrText }
            textEntry.isVisible = displayText.isNotEmpty()
            textEntry.text = displayText
            textSummary.text = summary(entry)
            textPrintedAt.text = DateUtils.getRelativeDateTimeString(
                root.context,
                entry.printedAt,
                DateUtils.MINUTE_IN_MILLIS,
                DateUtils.WEEK_IN_MILLIS,
                0,
            )
            root.setOnClickListener { onPick(entry) }
            buttonDelete.setOnClickListener { onDelete(entry) }
        }
    }

    /** "Center · Large · Bold · Image 80%, dithered · Cut" - only what differs from plain. */
    private fun summary(entry: HistoryEntry): String = buildList {
        if (entry.text.isNotEmpty()) {
            if (entry.style.align != TextAlign.LEFT) add(entry.style.align.label())
            if (entry.style.size != TextSize.NORMAL) add(entry.style.size.label())
            if (entry.style.bold) add("Bold")
        }
        if (entry.image != null) {
            val extras = buildList {
                if (entry.dither) add("dithered")
                if (entry.imageRotation != 0) add("${entry.imageRotation}°")
                if (entry.imageDarkness != 0) add(if (entry.imageDarkness > 0) "darker" else "lighter")
            }
            val suffix = if (extras.isEmpty()) "" else ", ${extras.joinToString(", ")}"
            add("Image ${entry.imageWidthPercent}%$suffix")
        }
        if (entry.qrText.isNotEmpty()) add("QR")
        if (entry.cut) add("Cut")
    }.ifEmpty { listOf("Plain text") }.joinToString(" · ")

    private fun Enum<*>.label() = name.lowercase().replaceFirstChar { it.uppercase() }

    class Holder(val binding: ItemHistoryBinding) : RecyclerView.ViewHolder(binding.root)
}
