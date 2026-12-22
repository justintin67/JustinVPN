package com.example.ui.screens

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.example.R
import com.journeyapps.barcodescanner.CaptureActivity
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.Size
import com.journeyapps.barcodescanner.ViewfinderView

class SubscriptionQrActivity : CaptureActivity() {
    override fun initializeContent(): DecoratedBarcodeView {
        setContentView(R.layout.subscription_qr_scanner)
        val scanner = findViewById<DecoratedBarcodeView>(R.id.subscription_scanner)
        val frameSize = minOf((resources.displayMetrics.widthPixels * 0.75).toInt(), dp(360))
        scanner.barcodeView.framingRectSize = Size(frameSize, frameSize)

        val controls = findViewById<View>(R.id.subscription_scanner_controls)
        ViewCompat.setOnApplyWindowInsetsListener(controls) { view, insets ->
            val system = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(system.left + dp(16), system.top + dp(12), system.right + dp(16), system.bottom)
            insets
        }
        findViewById<View>(R.id.subscription_scanner_close).setOnClickListener { finish() }
        val torch = findViewById<View>(R.id.subscription_scanner_torch)
        torch.visibility = if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FLASH)) View.VISIBLE else View.GONE
        torch.setOnClickListener {
            torch.isSelected = !torch.isSelected
            if (torch.isSelected) scanner.setTorchOn() else scanner.setTorchOff()
            torch.alpha = if (torch.isSelected) 1f else 0.78f
            torch.contentDescription = getString(if (torch.isSelected) R.string.jv_scanner_torch_off else R.string.jv_scanner_torch_on)
        }
        return scanner
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}

/** Draws the border around the same region the QR decoder receives. */
class SubscriptionQrFrame(context: Context, attrs: AttributeSet) : ViewfinderView(context, attrs) {
    private val mask = Path().apply { fillType = Path.FillType.EVEN_ODD }
    private val rect = RectF()
    private val density = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        refreshSizes()
        val frame = framingRect
        if (frame == null) {
            val edge = minOf(width * 0.75f, 360 * density, height * 0.78f)
            rect.set((width - edge) / 2f, (height - edge) / 2f, (width + edge) / 2f, (height + edge) / 2f)
        } else {
            rect.set(frame)
        }
        val radius = 18 * density
        mask.reset()
        mask.addRect(0f, 0f, width.toFloat(), height.toFloat(), Path.Direction.CW)
        mask.addRoundRect(rect, radius, radius, Path.Direction.CW)
        paint.style = Paint.Style.FILL
        paint.color = 0xE7000000.toInt()
        canvas.drawPath(mask, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3.5f * density
        paint.color = Color.argb(222, 238, 238, 244)
        canvas.drawRoundRect(rect, radius, radius, paint)
    }
}
