package id.my.blankpoof.purrint

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import id.my.blankpoof.purrint.databinding.ActivityMainBinding
import id.my.blankpoof.purrint.history.HistoryActivity
import id.my.blankpoof.purrint.history.HistoryEntry
import id.my.blankpoof.purrint.history.PrintHistory
import id.my.blankpoof.purrint.print.ImageRaster
import id.my.blankpoof.purrint.print.PaperWidth
import id.my.blankpoof.purrint.print.PrintJob
import id.my.blankpoof.purrint.print.PrintOutcome
import id.my.blankpoof.purrint.print.PrinterConnection
import id.my.blankpoof.purrint.print.PrinterPreferences
import id.my.blankpoof.purrint.print.PrinterService
import id.my.blankpoof.purrint.print.PrinterTestPage
import id.my.blankpoof.purrint.print.QrCode
import id.my.blankpoof.purrint.print.TextAlign
import id.my.blankpoof.purrint.print.TextSize
import id.my.blankpoof.purrint.print.TextStyle
import id.my.blankpoof.purrint.print.UsbPrinters
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Holds the picked image across rotation. The decoded source is kept, not only the one-bit result,
 * so the width and dither can be changed without re-reading the file.
 */
class MainViewModel : ViewModel() {
    var source: Bitmap? = null
    var prepared: Bitmap? = null
    var rotationDegrees: Int = 0
    var preparedQr: Bitmap? = null
    var printerExpanded: Boolean? = null
}

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: PrinterPreferences
    private lateinit var printer: PrinterService
    private val state: MainViewModel by viewModels()

    private var previewJob: Job? = null
    private var qrPreviewJob: Job? = null
    private var busy = false

    /** What to do once Bluetooth permission comes back granted. */
    private var afterPermission: (() -> Unit)? = null

    private lateinit var history: PrintHistory

    private val pickFromHistory = registerForActivityResult(HistoryActivity.PickEntry()) { id ->
        id?.let(history::find)?.let(::restore)
    }

    private val pickImage =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            uri?.let(::loadImage)
        }

    private val requestBluetooth =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
            val action = afterPermission
            afterPermission = null
            if (grants.values.all { it }) {
                refreshPrinter()
                action?.invoke()
            } else {
                toast("Bluetooth permission is required to print")
            }
        }

    private val usbPermissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshPrinter()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime()
            )
            view.updatePadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        prefs = PrinterPreferences(this)
        printer = PrinterService(this, prefs)
        history = PrintHistory(this)

        binding.toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.actionHistory) pickFromHistory.launch(Unit)
            true
        }

        bindPrinterCard()
        bindImageCard()
        bindTextCard()
        bindQrCard()
        bindPrintBar()

        if (state.source != null) renderPreview()
        if (!binding.editQr.text.isNullOrBlank()) renderQrPreview()
        if (savedInstanceState == null) handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShare(intent)
        // A USB attach needs nothing more: being asked the permission question is the whole benefit.
        refreshPrinter()
    }

    override fun onStart() {
        super.onStart()
        ContextCompat.registerReceiver(
            this,
            usbPermissionReceiver,
            IntentFilter(UsbPrinters.ACTION_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onResume() {
        super.onResume()
        // Bluetooth may have been switched on, or a cable plugged in, while the app was away.
        refreshPrinter()
    }

    override fun onStop() {
        unregisterReceiver(usbPermissionReceiver)
        super.onStop()
    }

    // ---------------------------------------------------------------- printer

    private fun bindPrinterCard() {
        if (state.printerExpanded == null) {
            state.printerExpanded = !prefs.hasPrinter
        }
        binding.buttonTogglePrinter.setOnClickListener {
            setPrinterExpanded(!(state.printerExpanded ?: true))
        }
        applyPrinterExpanded()

        binding.toggleConnection.check(
            when (prefs.connection) {
                PrinterConnection.BLUETOOTH -> binding.buttonBluetooth.id
                PrinterConnection.USB -> binding.buttonUsb.id
            }
        )
        binding.toggleConnection.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            prefs.connection =
                if (id == binding.buttonUsb.id) PrinterConnection.USB else PrinterConnection.BLUETOOTH
            refreshPrinter()
        }

        binding.togglePaper.check(
            when (prefs.paperWidth) {
                PaperWidth.MM_58 -> binding.buttonPaper58.id
                PaperWidth.MM_80 -> binding.buttonPaper80.id
            }
        )
        binding.togglePaper.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            prefs.paperWidth =
                if (id == binding.buttonPaper80.id) PaperWidth.MM_80 else PaperWidth.MM_58
            refreshColumns()
            refreshPrinter()
            renderPreview()
            renderQrPreview()
        }

        binding.buttonColumnsDown.setOnClickListener {
            prefs.columns -= 1
            refreshColumns()
            refreshPrinter()
        }
        binding.buttonColumnsUp.setOnClickListener {
            prefs.columns += 1
            refreshColumns()
            refreshPrinter()
        }

        binding.buttonChoosePrinter.setOnClickListener { withPrinterPermission(::choosePrinter) }
        binding.buttonTestConnection.setOnClickListener {
            withPrinterPermission {
                runJob("Connecting…", "Printer reachable") { printer.testConnection() }
            }
        }
        binding.buttonTestPage.setOnClickListener {
            withPrinterPermission {
                val body = PrinterTestPage.body(
                    prefs.paperWidth,
                    prefs.columns,
                    DateFormat.getDateTimeInstance().format(Date()),
                )
                runJob("Printing test page…", "Test page printed") {
                    printer.print(PrintJob(image = null, text = body))
                }
            }
        }
    }

    /** Runs [action] once the live connection's runtime permission is granted, asking if need be. */
    private fun withPrinterPermission(action: () -> Unit) {
        val connection = prefs.connection
        if (PrinterService.hasPermission(this, connection)) {
            action()
        } else {
            afterPermission = action
            requestBluetooth.launch(PrinterService.requiredPermissions(connection))
        }
    }

    private fun choosePrinter() = when (prefs.connection) {
        PrinterConnection.BLUETOOTH -> chooseBluetoothPrinter()
        PrinterConnection.USB -> chooseUsbPrinter()
    }

    @SuppressLint("MissingPermission") // Checked by withPrinterPermission before this is reachable.
    private fun chooseBluetoothPrinter() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        if (adapter == null) return toast("This device has no Bluetooth")
        if (!adapter.isEnabled) return toast("Turn Bluetooth on first")

        val devices = adapter.bondedDevices.orEmpty().sortedBy { it.name ?: it.address }
        if (devices.isEmpty()) {
            MaterialAlertDialogBuilder(this)
                .setTitle("No paired printers")
                .setMessage(
                    "Pair the printer in Android's Bluetooth settings first " +
                        "(the PIN is usually 0000 or 1234), then come back."
                )
                .setPositiveButton("Open settings") { _, _ ->
                    startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                }
                .setNegativeButton("Cancel", null)
                .show()
            return
        }

        val labels = devices.map { "${it.name ?: "Unknown device"}\n${it.address}" }.toTypedArray()
        val checked = devices.indexOfFirst { it.address == prefs.printerAddress }
        MaterialAlertDialogBuilder(this)
            .setTitle("Bluetooth printer")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                prefs.printerAddress = devices[which].address
                refreshPrinter()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun chooseUsbPrinter() {
        val manager = UsbPrinters.manager(this)
            ?: return toast("This device cannot connect USB accessories")
        val devices = UsbPrinters.attached(manager)
        if (devices.isEmpty()) {
            return toast("No USB printer found. Plug it in with an OTG cable.")
        }

        val labels = devices.map { "${UsbPrinters.label(it)}\n${UsbPrinters.identify(it)}" }
            .toTypedArray()
        val checked = devices.indexOfFirst { UsbPrinters.identify(it) == prefs.usbPrinterId }
        MaterialAlertDialogBuilder(this)
            .setTitle("USB printer")
            .setSingleChoiceItems(labels, checked) { dialog, which ->
                val device = devices[which]
                prefs.usbPrinterId = UsbPrinters.identify(device)
                if (!manager.hasPermission(device)) {
                    UsbPrinters.requestPermission(this, manager, device)
                }
                refreshPrinter()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @SuppressLint("MissingPermission") // Guarded by hasPermission, and runCatching besides.
    private fun refreshPrinter() {
        val (name, status) = when (prefs.connection) {
            PrinterConnection.BLUETOOTH -> {
                val address = prefs.printerAddress
                val adapter = getSystemService(BluetoothManager::class.java)?.adapter
                val deviceName = address?.takeIf {
                    PrinterService.hasPermission(this, PrinterConnection.BLUETOOTH)
                }?.let { a ->
                    runCatching { adapter?.bondedDevices?.firstOrNull { it.address == a }?.name }
                        .getOrNull()
                }
                when {
                    address == null -> "No printer chosen" to "Pair it in Bluetooth settings, then Choose printer"
                    adapter == null -> address to "This device has no Bluetooth"
                    !adapter.isEnabled -> (deviceName ?: address) to "Bluetooth is off"
                    else -> (deviceName ?: address) to address
                }
            }

            PrinterConnection.USB -> {
                val id = prefs.usbPrinterId
                val manager = UsbPrinters.manager(this)
                val device = manager?.let { UsbPrinters.find(it, id) }
                when {
                    id == null -> "No printer chosen" to "Plug it in with an OTG cable, then Choose printer"
                    manager == null -> id to "This device cannot connect USB accessories"
                    device == null -> id to "Not plugged in"
                    !manager.hasPermission(device) -> UsbPrinters.label(device) to "No access yet - tap Choose printer to allow it"
                    else -> UsbPrinters.label(device) to id
                }
            }
        }
        binding.textPrinterName.text = name
        binding.textPrinterStatus.text = status
        binding.textPrinterSummary.text = "$name · ${prefs.paperWidth.label} · ${prefs.columns} cols"
    }

    private fun setPrinterExpanded(expanded: Boolean) {
        state.printerExpanded = expanded
        applyPrinterExpanded()
    }

    private fun applyPrinterExpanded() {
        val expanded = state.printerExpanded ?: true
        binding.groupPrinterDetails.isVisible = expanded
        binding.textPrinterSummary.isVisible = !expanded
        binding.buttonTogglePrinter.text = if (expanded) "Done" else "Change"
    }

    // ---------------------------------------------------------------- image

    private fun bindImageCard() {
        binding.buttonPickImage.setOnClickListener {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        binding.buttonRotateImage.setOnClickListener {
            state.rotationDegrees = (state.rotationDegrees + 90) % 360
            renderPreview()
        }
        binding.buttonClearImage.setOnClickListener {
            previewJob?.cancel()
            state.source = null
            state.prepared = null
            state.rotationDegrees = 0
            binding.sliderImageDarkness.value = 0f
            renderPreview()
        }
        binding.sliderImageWidth.addOnChangeListener { _, _, fromUser ->
            if (fromUser) renderPreview()
        }
        binding.sliderImageDarkness.addOnChangeListener { _, _, fromUser ->
            if (fromUser) renderPreview()
        }
        binding.switchDither.setOnCheckedChangeListener { _, _ -> renderPreview() }
    }

    private fun loadImage(uri: Uri) {
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { runCatching { decode(uri) }.getOrNull() }
            if (bitmap == null) {
                toast("Could not open that image")
                return@launch
            }
            state.source = bitmap
            state.rotationDegrees = 0
            renderPreview()
        }
    }

    /**
     * Decodes into a software bitmap - hardware bitmaps cannot be read with `getPixels` - and caps the
     * width, since no roll is wider than 576 dots and a 50-megapixel photo would only cost memory.
     */
    private fun decode(uri: Uri): Bitmap {
        val source = ImageDecoder.createSource(contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val width = info.size.width
            if (width > MAX_SOURCE_WIDTH) {
                val height = (info.size.height.toLong() * MAX_SOURCE_WIDTH / width).toInt()
                decoder.setTargetSize(MAX_SOURCE_WIDTH, height.coerceAtLeast(1))
            }
        }
    }

    /** Re-rasterises the image for the current paper, width, tone, rotation and dither. */
    private fun renderPreview() {
        previewJob?.cancel()
        val source = state.source
        binding.imagePreview.isVisible = source != null
        binding.groupImageOptions.isVisible = source != null
        binding.buttonRotateImage.isVisible = source != null
        binding.buttonClearImage.isVisible = source != null
        binding.buttonPickImage.text = if (source == null) "Pick image" else "Change image"
        if (source == null) {
            binding.imagePreview.setImageDrawable(null)
            return
        }

        val paper = prefs.paperWidth
        val percent = binding.sliderImageWidth.value.toInt()
        val dots = ImageRaster.widthFor(paper, percent)
        val darkness = binding.sliderImageDarkness.value.toInt()
        val rotation = state.rotationDegrees
        val dither = binding.switchDither.isChecked
        binding.textImageWidth.text = "Width: $percent% ($dots dots)"
        binding.textImageDarkness.text = when {
            darkness > 0 -> "Tone: Darker (+$darkness)"
            darkness < 0 -> "Tone: Lighter ($darkness)"
            else -> "Tone: Normal"
        }

        previewJob = lifecycleScope.launch {
            val (prepared, strip) = withContext(Dispatchers.Default) {
                val mono = ImageRaster.prepare(source, dots, dither, darkness, rotation)
                mono to ImageRaster.onPaper(mono, paper)
            }
            state.prepared = prepared
            binding.imagePreview.setImageBitmap(strip)

            val bytes = (prepared.width + 7) / 8 * prepared.height
            val seconds = ceil(bytes.toDouble() / PrinterService.IMAGE_BYTES_PER_SECOND).toInt()
            val rotNote = if (rotation != 0) " · ${rotation}°" else ""
            binding.textImageEstimate.text =
                "${prepared.width} × ${prepared.height} dots$rotNote, about $seconds s to send"
        }
    }

    // ---------------------------------------------------------------- text

    private fun bindTextCard() {
        binding.toggleAlign.check(binding.buttonAlignLeft.id)
        binding.toggleSize.check(binding.buttonSizeNormal.id)
        binding.toggleSize.addOnButtonCheckedListener { _, _, checked ->
            if (checked) refreshColumns()
        }
        refreshColumns()
    }

    private fun textStyle() = TextStyle(
        align = when (binding.toggleAlign.checkedButtonId) {
            binding.buttonAlignCenter.id -> TextAlign.CENTER
            binding.buttonAlignRight.id -> TextAlign.RIGHT
            else -> TextAlign.LEFT
        },
        bold = binding.switchBold.isChecked,
        size = when (binding.toggleSize.checkedButtonId) {
            binding.buttonSizeTall.id -> TextSize.TALL
            binding.buttonSizeWide.id -> TextSize.WIDE
            binding.buttonSizeLarge.id -> TextSize.LARGE
            else -> TextSize.NORMAL
        },
    )

    /** Characters per line, because the printer wraps silently and mid-word. */
    private fun refreshColumns() {
        val normal = prefs.columns
        binding.textColumnsValue.text = normal.toString()
        binding.buttonColumnsDown.isEnabled = normal > PrinterPreferences.MIN_COLUMNS
        binding.buttonColumnsUp.isEnabled = normal < prefs.paperWidth.columns

        val columns = textStyle().size.columnsOf(normal)
        binding.textColumns.text = "$columns characters per line"
    }

    // ---------------------------------------------------------------- qr code

    private fun bindQrCard() {
        binding.toggleQrSize.check(binding.buttonQrMedium.id)
        binding.editQr.doAfterTextChanged { renderQrPreview() }
        binding.toggleQrSize.addOnButtonCheckedListener { _, _, checked ->
            if (checked) renderQrPreview()
        }
    }

    private fun qrWidthPercent(): Int = when (binding.toggleQrSize.checkedButtonId) {
        binding.buttonQrSmall.id -> 50
        binding.buttonQrLarge.id -> 90
        else -> 70
    }

    private fun renderQrPreview() {
        qrPreviewJob?.cancel()
        val content = binding.editQr.text?.toString().orEmpty().trim()
        binding.imageQrPreview.isVisible = content.isNotEmpty()
        binding.toggleQrSize.isVisible = content.isNotEmpty()
        if (content.isEmpty()) {
            state.preparedQr = null
            binding.imageQrPreview.setImageDrawable(null)
            return
        }

        val paper = prefs.paperWidth
        val maxDots = ImageRaster.widthFor(paper, qrWidthPercent())
        qrPreviewJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.Default) {
                runCatching {
                    val qr = QrCode.render(content, maxDots)
                    qr to ImageRaster.onPaper(qr, paper)
                }.getOrNull()
            }
            if (result == null) {
                state.preparedQr = null
                binding.imageQrPreview.setImageDrawable(null)
                return@launch
            }
            val (qr, strip) = result
            state.preparedQr = qr
            binding.imageQrPreview.setImageBitmap(strip)
        }
    }

    // ---------------------------------------------------------------- print

    private fun bindPrintBar() {
        binding.toggleCopies.check(binding.buttonCopies1.id)
        binding.buttonFeed.setOnClickListener { feedPaper() }
        binding.buttonPrint.setOnClickListener { printContent() }
    }

    private fun selectedCopies(): Int = when (binding.toggleCopies.checkedButtonId) {
        binding.buttonCopies2.id -> 2
        binding.buttonCopies3.id -> 3
        else -> 1
    }

    private fun feedPaper() {
        if (!prefs.hasPrinter) {
            setPrinterExpanded(true)
            return toast("Choose a printer first")
        }
        withPrinterPermission {
            runJob("Feeding paper…", "Paper fed") { printer.feedPaper() }
        }
    }

    private fun printContent() {
        val text = binding.editText.text?.toString().orEmpty().trimEnd()
        val qrText = binding.editQr.text?.toString().orEmpty().trim()
        if (text.isEmpty() && state.source == null && qrText.isEmpty()) {
            return toast("Add text, an image, or a QR code first")
        }
        if (!prefs.hasPrinter) {
            setPrinterExpanded(true)
            return toast("Choose a printer first")
        }

        withPrinterPermission {
            val style = textStyle()
            val cut = binding.switchCut.isChecked
            val copies = selectedCopies()
            val source = state.source
            val widthPercent = binding.sliderImageWidth.value.toInt()
            val darkness = binding.sliderImageDarkness.value.toInt()
            val rotation = state.rotationDegrees
            val dither = binding.switchDither.isChecked
            val workingLabel = if (copies > 1) "Printing $copies copies…" else "Printing…"
            val doneLabel = if (copies > 1) "Printed $copies copies" else "Printed"
            runJob(workingLabel, doneLabel) {
                // Previews may still be rasterising after a last-moment slider or text change.
                previewJob?.join()
                qrPreviewJob?.join()
                val outcome = printer.print(
                    PrintJob(
                        image = state.prepared,
                        text = text,
                        style = style,
                        qr = state.preparedQr,
                        copies = copies,
                        cut = cut,
                    )
                )
                if (outcome is PrintOutcome.Success) {
                    // Saved only once it is known to have printed. The image write is off the main
                    // thread; a failure to save must not turn a good print into an error.
                    withContext(Dispatchers.IO) {
                        runCatching {
                            history.add(
                                text = text,
                                style = style,
                                cut = cut,
                                image = source,
                                imageWidthPercent = widthPercent,
                                dither = dither,
                                imageDarkness = darkness,
                                imageRotation = rotation,
                                qrText = qrText,
                            )
                        }
                    }
                }
                outcome
            }
        }
    }

    /** Puts a past print back on the screen exactly as it was sent, ready to print again. */
    private fun restore(entry: HistoryEntry) {
        binding.editText.setText(entry.text)
        binding.editText.setSelection(entry.text.length)
        binding.toggleAlign.check(
            when (entry.style.align) {
                TextAlign.LEFT -> binding.buttonAlignLeft.id
                TextAlign.CENTER -> binding.buttonAlignCenter.id
                TextAlign.RIGHT -> binding.buttonAlignRight.id
            }
        )
        binding.toggleSize.check(
            when (entry.style.size) {
                TextSize.NORMAL -> binding.buttonSizeNormal.id
                TextSize.TALL -> binding.buttonSizeTall.id
                TextSize.WIDE -> binding.buttonSizeWide.id
                TextSize.LARGE -> binding.buttonSizeLarge.id
            }
        )
        binding.switchBold.isChecked = entry.style.bold
        binding.switchCut.isChecked = entry.cut

        // Snapped onto the sliders' own steps: a value between them makes Slider throw.
        val slider = binding.sliderImageWidth
        val steps = ((entry.imageWidthPercent - slider.valueFrom) / slider.stepSize).roundToInt()
        slider.value = (slider.valueFrom + steps * slider.stepSize).coerceIn(slider.valueFrom, slider.valueTo)

        val darkSlider = binding.sliderImageDarkness
        val darkSteps = ((entry.imageDarkness - darkSlider.valueFrom) / darkSlider.stepSize).roundToInt()
        darkSlider.value = (darkSlider.valueFrom + darkSteps * darkSlider.stepSize)
            .coerceIn(darkSlider.valueFrom, darkSlider.valueTo)

        binding.switchDither.isChecked = entry.dither
        state.rotationDegrees = entry.imageRotation
        binding.editQr.setText(entry.qrText)

        previewJob?.cancel()
        if (entry.image == null) {
            state.source = null
            state.prepared = null
            renderPreview()
            return
        }
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) { runCatching { history.loadImage(entry) }.getOrNull() }
            if (bitmap == null) toast("The saved image could not be found")
            state.source = bitmap
            state.prepared = null
            renderPreview()
        }
    }

    private fun runJob(working: String, done: String, job: suspend () -> PrintOutcome) {
        if (busy) return
        setBusy(true, working)
        lifecycleScope.launch {
            val outcome = job()
            setBusy(false, outcome.problem ?: done)
            if (outcome is PrintOutcome.MissingPermission ||
                outcome is PrintOutcome.Unavailable ||
                outcome is PrintOutcome.NoPrinterSelected
            ) {
                setPrinterExpanded(true)
                refreshPrinter()
            }
        }
    }

    private fun setBusy(value: Boolean, message: String) {
        busy = value
        binding.progressPrint.isVisible = value
        binding.textPrintStatus.isVisible = true
        binding.textPrintStatus.text = message
        binding.buttonPrint.isEnabled = !value
        binding.buttonFeed.isEnabled = !value
        binding.buttonTestConnection.isEnabled = !value
        binding.buttonTestPage.isEnabled = !value
    }

    // ---------------------------------------------------------------- sharing

    /** "Share -> Purrint" from another app: text fills the box, an image is loaded. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val type = intent.type.orEmpty()
        when {
            type.startsWith("image/") ->
                IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    ?.let(::loadImage)

            type == "text/plain" ->
                intent.getStringExtra(Intent.EXTRA_TEXT)?.let { binding.editText.setText(it) }
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private companion object {
        /** Twice the widest roll, so the final step of [ImageRaster.prepare] still averages. */
        const val MAX_SOURCE_WIDTH = 1152
    }
}
