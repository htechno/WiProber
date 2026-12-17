package com.example.wiprober

import android.net.InetAddresses
import android.os.Bundle
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.wiprober.databinding.ActivityEthernetBinding
import com.example.wiprober.databinding.DialogEthernetTargetsBinding
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import java.net.Inet4Address

class EthernetActivity : AppCompatActivity() {
    private lateinit var binding: ActivityEthernetBinding
    private val model: EthernetViewModel by viewModels()
    private val text = EthernetText(this)
    private lateinit var dashboard: EthernetDashboard
    private var editor: DialogEthernetTargetsBinding? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEthernetBinding.inflate(layoutInflater)
        setContentView(binding.root)
        dashboard = EthernetDashboard(binding)
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        binding.back.setOnClickListener { finish() }
        binding.chooseNetwork.setOnClickListener {
            val options = model.state.value.choices
            MaterialAlertDialogBuilder(this).setTitle(R.string.ethernet_choose)
                .setItems(options.map(text::network).toTypedArray()) { _, i -> model.choose(options[i].path.handle) }
                .show()
        }
        binding.editTargets.setOnClickListener { edit(model.state.value.targets) }
        binding.refreshChecks.setOnClickListener { model.refreshChecks() }
        binding.config.action.apply {
            setText(R.string.ethernet_routes)
            setOnClickListener {
                val routes = model.state.value.selected?.path?.routes ?: return@setOnClickListener
                MaterialAlertDialogBuilder(this@EthernetActivity)
                    .setTitle(R.string.ethernet_routes)
                    .setMessage(routes.joinToString("\n\n"))
                    .setPositiveButton(android.R.string.ok, null).show()
            }
        }
        binding.targets.setOnClickListener {
            val state = model.state.value
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ethernet_choose_target)
                .setSingleChoiceItems(state.tcpOptions.toTypedArray(), state.tcpTarget) { dialog, index ->
                    model.selectTcpTarget(index)
                    dialog.dismiss()
                }.show()
        }
        binding.measure.setOnClickListener { model.measure() }
        savedInstanceState?.getStringArray("editor")?.let { edit(EthernetTargets(it[0], it[1], it[2])) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { model.state.collect(dashboard::render) }
        }
    }

    override fun onStart() {
        super.onStart()
        model.start()
    }

    override fun onStop() {
        if (!isChangingConfigurations) model.stop()
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        editor?.let { outState.putStringArray("editor", arrayOf(it.host.text.toString(),
            it.ipv4.text.toString(), it.ipv6.text.toString())) }
        super.onSaveInstanceState(outState)
    }

    private fun edit(targets: EthernetTargets) {
        val fields = DialogEthernetTargetsBinding.inflate(layoutInflater)
        editor = fields
        fun fill(value: EthernetTargets) {
            fields.host.setText(value.host)
            fields.ipv4.setText(value.ipv4)
            fields.ipv6.setText(value.ipv6)
        }
        fill(targets)
        val dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.ethernet_edit)
            .setView(fields.root)
            .setNegativeButton(R.string.action_cancel, null)
            .setPositiveButton(android.R.string.ok, null)
            .setOnDismissListener { editor = null }
            .show()
        fields.resetTargets.setOnClickListener { fill(EthernetTargets()) }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val host = fields.host.text.toString().trim()
            val v4 = fields.ipv4.text.toString().trim()
            val v6 = fields.ipv6.text.toString().trim()
            val invalid = when {
                !EthernetTargets.validHost(host) || InetAddresses.isNumericAddress(host) -> fields.host
                !validLiteral(v4, true) -> fields.ipv4
                !validLiteral(v6, false) -> fields.ipv6
                else -> null
            }
            if (invalid != null) {
                invalid.requestFocus()
                invalid.error = getString(R.string.ethernet_invalid)
            } else {
                model.apply(EthernetTargets(host, v4, v6))
                dialog.dismiss()
            }
        }
    }

    private fun validLiteral(value: String, v4: Boolean): Boolean {
        if ('%' in value || !InetAddresses.isNumericAddress(value)) return false
        val address = InetAddresses.parseNumericAddress(value)
        return (address is Inet4Address) == v4 && !address.isLoopbackAddress &&
            !address.isMulticastAddress && !address.isAnyLocalAddress && !address.isLinkLocalAddress
    }
}
