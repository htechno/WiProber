package com.example.wiprober

import android.content.Context
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.google.android.material.R as MaterialR

internal fun EthernetStatus.label() = when (this) {
    EthernetStatus.WAIT -> R.string.ethernet_wait
    EthernetStatus.RUNNING -> R.string.ethernet_running
    EthernetStatus.PASS -> R.string.ethernet_pass
    EthernetStatus.LIMITED -> R.string.ethernet_limited
    EthernetStatus.FAILED -> R.string.ethernet_failed
    EthernetStatus.DENIED -> R.string.ethernet_denied
    EthernetStatus.UNKNOWN -> R.string.ethernet_unknown
}

internal fun EthernetStatus.symbol() = when (this) {
    EthernetStatus.PASS -> "✓"
    EthernetStatus.FAILED -> "×"
    EthernetStatus.DENIED, EthernetStatus.LIMITED -> "!"
    EthernetStatus.RUNNING -> "…"
    EthernetStatus.UNKNOWN -> "?"
    EthernetStatus.WAIT -> "–"
}

private fun View.tone(day: Int, night: Int) =
    if (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
        night else day

internal fun View.statusColor(status: EthernetStatus): Int = when (status) {
    EthernetStatus.PASS -> tone(0xff006857.toInt(), 0xff67e0c2.toInt())
    EthernetStatus.LIMITED -> tone(0xff884300.toInt(), 0xffffb574.toInt())
    EthernetStatus.FAILED, EthernetStatus.DENIED -> MaterialColors.getColor(this, MaterialR.attr.colorError)
    EthernetStatus.RUNNING -> tone(0xff1d56a0.toInt(), 0xffa3caff.toInt())
    else -> MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant)
}

internal fun View.dp(value: Int) = (value * resources.displayMetrics.density + 0.5f).toInt()

internal fun View.tintPanel(color: Int, radius: Int) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(ColorUtils.setAlphaComponent(color, 24))
}

class EthernetDiagram(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val stacked = resources.configuration.let { it.fontScale >= 1.3f || it.screenWidthDp < 350 }
    private val neutral = statusColor(EthernetStatus.WAIT)
    private val up = statusColor(EthernetStatus.PASS)
    private val inactive = ColorUtils.setAlphaComponent(neutral, 65)
    private val adapter = Node(R.string.ethernet_adapter, R.drawable.ic_ethernet_adapter)
    private val jack = Node(R.string.ethernet_jack, R.drawable.ic_ethernet_jack)
    private val cloud = Node(R.string.ethernet_cloud, R.drawable.ic_ethernet_cloud)
    private val usbLine = View(context)
    private val linkLine = View(context)
    private val badges = listOf(R.string.ethernet_dhcp, R.string.ethernet_gateway,
        R.string.ethernet_ipv4, R.string.ethernet_ipv6, R.string.ethernet_dns, R.string.ethernet_https)
        .map { Badge(it) }

    private inner class Node(title: Int, icon: Int) : LinearLayout(context) {
        private val image = ImageView(context).apply {
            setImageResource(icon)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        private val subtitle = TextView(context).apply {
            setTextAppearance(MaterialR.style.TextAppearance_Material3_BodySmall)
            gravity = if (stacked) Gravity.START else Gravity.CENTER
        }
        private var tint: Int? = null

        init {
            orientation = if (stacked) HORIZONTAL else VERTICAL
            gravity = Gravity.CENTER_VERTICAL or if (stacked) Gravity.START else Gravity.CENTER_HORIZONTAL
            isScreenReaderFocusable = true
            addView(image, dp(40), dp(40))
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = if (stacked) Gravity.START else Gravity.CENTER_HORIZONTAL
                addView(TextView(context).apply {
                    setTextAppearance(MaterialR.style.TextAppearance_Material3_LabelLarge)
                    setText(title)
                    gravity = if (stacked) Gravity.START else Gravity.CENTER
                })
                addView(subtitle)
            }
            addView(labels, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                if (stacked) marginStart = dp(12) else topMargin = dp(4)
            })
        }

        fun show(color: Int, value: String) {
            if (tint != color) {
                image.setColorFilter(color)
                image.background = tintPanel(color, 12)
                subtitle.setTextColor(color)
                tint = color
            }
            if (subtitle.text != value) subtitle.text = value
        }
    }

    private inner class Badge(title: Int) : androidx.appcompat.widget.AppCompatTextView(context) {
        private val name = context.getString(title)
        private var current: EthernetStatus? = null
        init {
            gravity = Gravity.CENTER
            setTextAppearance(MaterialR.style.TextAppearance_Material3_LabelMedium)
            setPadding(dp(2), dp(6), dp(2), dp(6))
        }

        fun show(status: EthernetStatus) {
            if (current == status) return
            current = status
            val tint = statusColor(status)
            text = context.getString(R.string.ethernet_badge, status.symbol(), name)
            contentDescription = context.getString(R.string.ethernet_pair, name, context.getString(status.label()))
            setTextColor(tint)
            background = tintPanel(tint, 16)
        }
    }

    init {
        orientation = VERTICAL
        val row = LinearLayout(context).apply {
            orientation = if (stacked) VERTICAL else HORIZONTAL
        }
        addView(row)
        val phone = Node(R.string.ethernet_phone, R.drawable.ic_ethernet_phone)
        phone.show(MaterialColors.getColor(this, MaterialR.attr.colorPrimary), context.getString(R.string.ethernet_android))
        listOf(phone, adapter, jack).forEachIndexed { index, node ->
            if (index > 0) row.addView(if (index == 1) usbLine else linkLine,
                if (stacked) LayoutParams(dp(2), dp(10)).apply { marginStart = dp(19) }
                else LayoutParams(0, dp(2), 0.42f).apply { topMargin = dp(19) })
            row.addView(node, cell())
        }
        val services = LinearLayout(context).apply {
            orientation = if (stacked) VERTICAL else HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        addView(services, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        val groups = LinearLayout(context).apply { orientation = VERTICAL }
        services.addView(groups, if (stacked) cell() else LayoutParams(0, LayoutParams.WRAP_CONTENT, 2.7f))
        val compact = resources.configuration.let { it.screenWidthDp < 350 && it.fontScale > 1.6f }
        badges.chunked(if (compact) 1 else 2).forEach { pair ->
            val lane = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            groups.addView(lane)
            pair.forEach {
                lane.addView(it, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                    setMargins(dp(2), dp(3), dp(2), dp(3))
                })
            }
            if (!stacked) lane.addView(View(context).apply { setBackgroundColor(inactive) }, dp(14), dp(1))
        }
        services.addView(cloud, cell().apply { if (stacked) topMargin = dp(10) })
    }

    private fun cell() = if (stacked) LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        else LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)

    internal fun render(state: EthernetScreen) {
        val usb = state.hardware.devices.any { it.function == UsbFunction.ETHERNET }
        val present = usb || state.driver != null || state.choices.isNotEmpty()
        val link = state.driver?.carrier ?: (state.selected?.path?.addresses?.isNotEmpty() == true)
        val speed = state.driver?.speed
        val color = when {
            !link -> neutral
            speed == null -> up
            speed < 100 -> statusColor(EthernetStatus.LIMITED)
            speed < 1000 -> statusColor(EthernetStatus.RUNNING)
            speed < 2500 -> up
            else -> tone(0xff7138a9.toInt(), 0xffd5b4ff.toInt())
        }
        usbLine.setBackgroundColor(if (present) up else inactive)
        linkLine.setBackgroundColor(if (link) color else inactive)
        val dash = context.getString(R.string.ethernet_dash)
        adapter.show(if (present) up else neutral, state.selected?.path?.iface ?: state.driver?.name ?:
            if (usb) context.getString(R.string.ethernet_usb) else dash)
        jack.show(color, when {
            speed != null -> context.getString(R.string.ethernet_mbps, speed.toString())
            state.driver?.carrier == false -> context.getString(R.string.ethernet_link_down)
            state.driver?.carrier == true -> context.getString(R.string.ethernet_link_up)
            link -> context.getString(R.string.ethernet_ip_present)
            else -> dash
        })
        fun status(check: EthernetCheck) = state.report.checks[check]?.status ?: EthernetStatus.WAIT
        val https = status(EthernetCheck.HTTPS)
        val statuses = listOf(status(EthernetCheck.DHCP), state.report.gatewayStatus, status(EthernetCheck.IPV4),
            status(EthernetCheck.IPV6), status(EthernetCheck.DNS), https)
        badges.forEachIndexed { i, badge -> badge.show(statuses[i]) }
        val portal = state.canProbe && state.selected?.portal == true
        val numericOnly = https == EthernetStatus.FAILED &&
            (status(EthernetCheck.IPV4) == EthernetStatus.PASS || status(EthernetCheck.IPV6) == EthernetStatus.PASS)
        val value = when {
            portal -> R.string.ethernet_sign_in
            https == EthernetStatus.PASS -> R.string.ethernet_online
            numericOnly -> R.string.ethernet_tcp_only
            https == EthernetStatus.FAILED -> R.string.ethernet_web_failed
            else -> https.label()
        }
        cloud.show(statusColor(if (portal || numericOnly) EthernetStatus.LIMITED else https), context.getString(value))
    }
}
