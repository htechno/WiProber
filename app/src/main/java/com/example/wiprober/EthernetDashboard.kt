package com.example.wiprober

import android.content.Context
import android.graphics.Typeface
import android.text.format.Formatter
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.example.wiprober.databinding.ActivityEthernetBinding
import com.example.wiprober.databinding.ViewEthernetSectionBinding
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors
import java.text.NumberFormat

/** Rows stay in place during polling, so scrolling, selection and accessibility focus survive updates. */
internal class EthernetDashboard(private val binding: ActivityEthernetBinding) {
    private val context = binding.root.context
    private val text = EthernetText(context)
    private val traffic = TrafficTable(binding.counters.rows)

    fun render(state: EthernetScreen) = with(binding) {
        val report = state.report
        val net = state.selected?.takeIf { state.driver?.carrier != false }
        traffic.render(state.driver, state.trafficRates)
        counters.root.isVisible = traffic.hasData
        counters.title.show(context.getString(R.string.ethernet_stats))
        counters.stamp.show(state.driver?.name.orEmpty())

        diagram.render(state)
        chooseNetwork.isVisible = state.choices.size > 1 || (state.selected == null && state.choices.isNotEmpty())
        if (chooseNetwork.isVisible) chooseNetwork.show(state.selected?.let(text::network) ?: context.getString(R.string.ethernet_choose))
        summary.show(text.summary(state))
        refreshChecks.isEnabled = state.canProbe && report.completedAt != null
        if (state.canProbe && net != null) {
            val stamp = report.completedAt?.let(text::time) ?: context.getString(R.string.ethernet_running)
            services.show(R.string.ethernet_services, text.services(net, report), stamp)
        } else {
            services.show(R.string.ethernet_targets, text.targets(state.targets))
        }
        services.footer.show(context.getString(R.string.ethernet_interval))
        dns.show(R.string.ethernet_dns_title, net?.let { text.dns(it.path, report) }.orEmpty(),
            report.checks[EthernetCheck.DNS]?.checkedAt?.let(text::time).orEmpty())
        echo.show(R.string.ethernet_echo_title, text.echoes(report))
        config.show(R.string.ethernet_ip, net?.let(text::configuration).orEmpty())
        config.action.isVisible = !net?.path?.routes.isNullOrEmpty()
        link.show(R.string.ethernet_link, text.link(state))
        val selected = state.tcpOptions[state.tcpTarget]
        targets.show(selected)
        targets.contentDescription = context.getString(R.string.ethernet_tcp_target, selected)
        targets.isEnabled = !report.measuring
        measure.isEnabled = state.canProbe && !report.measuring
        measure.show(context.getString(if (report.measuring) R.string.ethernet_running else R.string.ethernet_measure))
        quality.bind(report.quality?.let(text::quality).orEmpty())
    }

    private fun ViewEthernetSectionBinding.show(label: Int, lines: List<EthernetLine>, timestamp: String = "") {
        root.isVisible = lines.isNotEmpty()
        title.show(context.getString(label))
        stamp.show(timestamp)
        rows.bind(lines)
    }

    private fun LinearLayout.bind(lines: List<EthernetLine>) {
        if (childCount > lines.size) removeViews(lines.size, childCount - lines.size)
        lines.forEachIndexed { index, line ->
            if (index == childCount) addView(DataRow(context))
            (getChildAt(index) as DataRow).bind(line)
        }
    }
}

private fun TextView.show(value: String) {
    isVisible = value.isNotEmpty()
    if (text.toString() != value) text = value
}

private fun Context.label(style: Int) = TextView(this).apply {
    setTextAppearance(style)
    setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurfaceVariant))
}

private class DataRow(context: Context) : LinearLayout(context) {
    private val marker = context.label(MaterialR.style.TextAppearance_Material3_LabelLarge).apply {
        gravity = Gravity.CENTER
        setTypeface(typeface, Typeface.BOLD)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val name = context.label(MaterialR.style.TextAppearance_Material3_TitleSmall).apply {
        setTextColor(MaterialColors.getColor(this, MaterialR.attr.colorOnSurface))
    }
    private val result = context.label(MaterialR.style.TextAppearance_Material3_BodyMedium).apply {
        fontFeatureSettings = "tnum"
        setTextIsSelectable(true)
    }
    private val detail = context.label(MaterialR.style.TextAppearance_Material3_BodySmall).apply {
        setTextIsSelectable(true)
        setLineSpacing(dp(2).toFloat(), 1f)
    }
    private var previous: EthernetLine? = null

    init {
        setPadding(0, dp(11), 0, dp(11))
        val size = maxOf(dp(22), marker.lineHeight + dp(2))
        addView(marker, LayoutParams(size, size).apply { marginEnd = dp(10) })
        val body = LinearLayout(context).apply { orientation = VERTICAL }
        body.addView(object : LinearLayout(context) {
            init {
                addView(name, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
                addView(result, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            }
            override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
                val required = name.paint.measureText(name.text.toString()) + result.paint.measureText(result.text.toString()) + dp(18)
                val stack = '\n' in result.text || required > MeasureSpec.getSize(widthMeasureSpec)
                orientation = if (stack) VERTICAL else HORIZONTAL
                (result.layoutParams as LayoutParams).apply {
                    width = if (stack) LayoutParams.MATCH_PARENT else 0
                    weight = if (stack) 0f else 1f
                }
                result.gravity = if (stack) Gravity.START else Gravity.END
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        body.addView(detail, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
        addView(body, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
    }

    fun bind(line: EthernetLine) {
        if (previous == line) return
        previous = line
        name.text = line.title
        result.show(line.value)
        detail.show(line.detail)
        marker.isVisible = line.status != null
        val color = statusColor(line.status ?: EthernetStatus.UNKNOWN)
        result.setTextColor(color)
        line.status?.let {
            marker.text = it.symbol()
            marker.setTextColor(color)
            marker.background = tintPanel(color, 24)
            name.contentDescription = context.getString(R.string.ethernet_pair, line.title, context.getString(it.label()))
        } ?: run { name.contentDescription = null }
    }
}

private class TrafficTable(private val container: LinearLayout) {
    private val context = container.context
    private val format = NumberFormat.getIntegerInstance()
    private val metrics = mutableMapOf<Int, List<TextView>>()
    var hasData = false
        private set

    private fun metric(label: Int, rx: String?, tx: String?) {
        val cells = metrics.getOrPut(label) {
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(10), 0, dp(10))
            }
            container.addView(row)
            List(3) { column ->
                context.label(MaterialR.style.TextAppearance_Material3_BodyMedium).apply {
                    fontFeatureSettings = "tnum"
                    if (column == 0) setText(label) else {
                        gravity = Gravity.END
                        setTextColor(when {
                            label != R.string.ethernet_direction -> MaterialColors.getColor(this, MaterialR.attr.colorOnSurface)
                            column == 1 -> statusColor(EthernetStatus.PASS)
                            else -> statusColor(EthernetStatus.RUNNING)
                        })
                    }
                    row.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                }
            }
        }
        val visible = rx != null || tx != null
        (cells.first().parent as View).isVisible = visible
        if (!visible) return
        if (label != R.string.ethernet_direction) hasData = true
        cells[1].show(rx ?: context.getString(R.string.ethernet_dash))
        cells[2].show(tx ?: context.getString(R.string.ethernet_dash))
    }

    fun render(driver: EthernetDriver?, rates: Pair<Double?, Double?>) {
        hasData = false
        if (driver == null) return
        fun rate(value: Double?) = value?.let { context.getString(R.string.ethernet_rate_value, it) }
        fun traffic(value: Long?) = value?.let { Formatter.formatShortFileSize(context, it) }
        fun count(label: Int, data: Pair<Long?, Long?>) =
            metric(label, data.first?.let(format::format), data.second?.let(format::format))
        metric(R.string.ethernet_direction, context.getString(R.string.ethernet_rx), context.getString(R.string.ethernet_tx))
        metric(R.string.ethernet_rate, rate(rates.first), rate(rates.second))
        metric(R.string.ethernet_bytes, traffic(driver.bytes.first), traffic(driver.bytes.second))
        count(R.string.ethernet_packets, driver.packets)
        count(R.string.ethernet_errors, driver.errors)
        count(R.string.ethernet_drops, driver.drops)
        count(R.string.ethernet_crc, driver.crc to null)
    }
}
