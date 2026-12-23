package com.eddyizm.tempus.ui.login

import android.content.Intent
import android.os.Bundle
import android.security.KeyChain
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.URLUtil
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.content.edit
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.util.UnstableApi
import com.eddyizm.tempus.App
import com.eddyizm.tempus.R
import com.eddyizm.tempus.databinding.FragmentLoginServerBinding
import com.eddyizm.tempus.interfaces.SystemCallback
import com.eddyizm.tempus.model.Server
import com.eddyizm.tempus.model.ServerContext
import com.eddyizm.tempus.repository.PlaylistRepository
import com.eddyizm.tempus.repository.SystemRepository
import com.eddyizm.tempus.subsonic.jellyfin.JellyfinAuthenticator
import com.eddyizm.tempus.subsonic.jellyfin.JellyfinCredential
import com.eddyizm.tempus.subsonic.jellyfin.ServerType
import com.eddyizm.tempus.subsonic.utils.CacheUtil
import com.eddyizm.tempus.ui.activity.MainActivity
import com.eddyizm.tempus.util.CustomHeaders
import com.eddyizm.tempus.util.ServerHeaders
import com.eddyizm.tempus.viewmodel.ServerViewModel
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.UUID
import java.util.concurrent.TimeUnit

private const val ARG_SINGLE_PAGE_MODE = "single_page_mode"
private const val STATE_SERVER_ID = "selected_server_id"

class LoginServerFragment : Fragment() {
    private var singlePageMode: Boolean = false

    private var _binding: FragmentLoginServerBinding? = null // memory-leak safe
    private val binding // only valid between onCreateView and onDestroyView.
        get() = _binding!!
    private lateinit var serverViewModel: ServerViewModel
    private lateinit var serverList: List<Server>
    private var selectedServerPosition: Int = 0
    private var isInitialSyncDone = false
    private var restoredServerId: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            singlePageMode = it.getBoolean(ARG_SINGLE_PAGE_MODE)
        }
        restoredServerId = savedInstanceState?.getString(STATE_SERVER_ID)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentLoginServerBinding.inflate(inflater, container, false)

        init()

        return binding.root
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val serverId = if (::serverList.isInitialized) serverList.getOrNull(selectedServerPosition)?.serverId else restoredServerId
        outState.putString(STATE_SERVER_ID, serverId)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null // release from memory
    }

    fun init() {
        setupServerDropdownSelector()
        initTestButton()
        initCreateOrUpdateButton()
        initDeleteButton()
        initOldLoginButton()
        initLocalUrlSwitch()
        initClientCertSwitch()
        initCustomHeadersSwitch()
        initServerTypeSelector()
        initAdvancedSection()
    }

    // Drift: local address, certificate, headers and plain password are rarely needed: folded away
    private fun initAdvancedSection() {
        binding.advancedHeader.setOnClickListener { setAdvancedOpen(binding.advancedContainer.visibility != View.VISIBLE) }
    }

    private fun setAdvancedOpen(open: Boolean) {
        val binding = _binding ?: return
        binding.advancedContainer.visibility = if (open) View.VISIBLE else View.GONE
        binding.advancedChevron.animate().rotation(if (open) 270f else 90f).setDuration(150).start()
    }

    /** Drift: Save, then Test and (for a saved server) Delete; the saved-servers menu only when there are some. */
    private fun updateActions() {
        val binding = _binding ?: return
        // a server picked from the menu starts clean: no errors left from the previous one
        listOf(binding.serverPublicUrlField, binding.serverUserField, binding.serverPasswordField, binding.serverNameField,
            binding.serverLocalUrlField, binding.serverHeadersField).forEach { it.error = null }
        val editing = selectedServerPosition != 0
        binding.deleteButton.visibility = if (editing) View.VISIBLE else View.GONE
        binding.editorTitle.setText(if (editing) R.string.drift_editor_title_edit else R.string.drift_editor_title)
        binding.serversListContainer.visibility =
            if (::serverList.isInitialized && serverList.size > 1) View.VISIBLE else View.GONE
    }

    // Drift: Subsonic/Navidrome, Jellyfin or Emby
    private fun selectedServerType(): String = when (binding.serverTypeGroup.checkedButtonId) {
        R.id.server_type_jellyfin -> ServerType.JELLYFIN
        R.id.server_type_emby -> ServerType.EMBY
        else -> ServerType.SUBSONIC
    }

    private fun setServerType(type: String?) {
        binding.serverTypeGroup.check(
            when (type) {
                ServerType.JELLYFIN -> R.id.server_type_jellyfin
                ServerType.EMBY -> R.id.server_type_emby
                else -> R.id.server_type_subsonic
            }
        )
        applyServerTypeUi()
    }

    private fun initServerTypeSelector() {
        binding.serverTypeGroup.addOnButtonCheckedListener { _, _, isChecked ->
            if (isChecked) applyServerTypeUi()
        }
        applyServerTypeUi()
    }

    /** Drift: no plain password for Jellyfin/Emby; when editing, an empty password keeps the session. */
    private fun applyServerTypeUi() {
        val binding = _binding ?: return
        val mediaBrowser = ServerType.isMediaBrowser(selectedServerType())
        binding.serverPlaintextPassowrd.visibility = if (mediaBrowser) View.GONE else View.VISIBLE
        val keepsSession = mediaBrowser && hasStoredSession(selectedServerType())
        binding.serverPasswordField.hint = getString(
            if (keepsSession) R.string.drift_server_pass_keep else R.string.la_server_field_server_pass
        )
    }

    private fun hasStoredSession(type: String): Boolean {
        if (selectedServerPosition == 0 || !::serverList.isInitialized) return false
        val stored = JellyfinCredential.parse(serverList[selectedServerPosition].password) ?: return false
        return stored.kind == type
    }

    @OptIn(UnstableApi::class)
    fun setupServerDropdownSelector() {
        serverViewModel = ViewModelProvider(this)[ServerViewModel::class.java]
        initServerListSync()
        initServerListSelector()
    }

    /**
     * Keeps the dropdown list up-to-date with changes on the database
     */
    fun initServerListSync() {

        val defaultServer = Server(
            serverId = "Unselected",
            serverName = getString(R.string.la_server_dropdown_add_new),
            username = "",
            password = "",
            address = "",
            localAddress = "",
            timestamp = 0,
            isLowSecurity = false,
            clientCert = "",
            customHeaders = ""
        )

        serverViewModel.allServers.observe(viewLifecycleOwner) { servers ->
            serverList = listOf(defaultServer) + (servers?.map { server ->
                Server(
                    serverId = server.serverId,
                    serverName = server.serverName,
                    username = server.username,
                    password = server.password,
                    address = server.address,
                    localAddress = server.localAddress,
                    timestamp = server.timestamp,
                    isLowSecurity = server.isLowSecurity,
                    clientCert = server.clientCert,
                    customHeaders = server.customHeaders,
                    serverType = server.serverType
                )
            } ?: emptyList())
            val adapter = ArrayAdapter(
                requireContext(),
                R.layout.item_login_server2,
                serverList.map { it.serverName }.toTypedArray()
            )
            adapter.setDropDownViewResource(R.layout.item_login_server2)
            binding.serversList.setAdapter(adapter)
            // Don't start dropdown with blank item, use the first dummy item
            if (!isInitialSyncDone && serverList.isNotEmpty()) {
                if (restoredServerId != null) restoreSelection()
                binding.serversList.setText(serverList[selectedServerPosition].serverName, false)
                isInitialSyncDone = true
            }
            updateActions()
        }
    }

    /** Drift: after a rotation the fields come back by themselves, the server being edited does not. */
    private fun restoreSelection() {
        selectedServerPosition = serverList.indexOfFirst { it.serverId == restoredServerId }.coerceAtLeast(0)
        applyServerTypeUi()
        val local = binding.serverLocalUrlSwitch.isChecked
        val cert = binding.serverCertSwitch.isChecked
        val headers = binding.serverHeadersSwitch.isChecked
        binding.serverLocalUrlFieldContainer.visibility = if (local) View.VISIBLE else View.GONE
        binding.serverCertFieldContainer.visibility = if (cert) View.VISIBLE else View.GONE
        binding.serverHeadersFieldContainer.visibility = if (headers) View.VISIBLE else View.GONE
        setAdvancedOpen(local || cert || headers || binding.serverPlaintextPassowrd.isChecked)
    }

    /**
     * React to server selection and trigger a custom action
     */
    fun initServerListSelector() {
        binding.serversList.setOnItemClickListener { _, _, position, _ ->
            selectedServerPosition = position
            if (position == 0) {
                onFirstServerSelected()
            } else {
                onNonFirstServerSelected(position)
            }
        }
    }

    private fun onFirstServerSelected() {
        updateActions()
        setAdvancedOpen(false)
        binding.serverNameField.setText("")
        binding.serverUserField.setText("")
        binding.serverPasswordField.setText("")
        binding.serverPublicUrlField.setText("")
        binding.serverPlaintextPassowrd.isChecked = false
        binding.serverLocalUrlSwitch.isChecked = false
        binding.serverLocalUrlFieldContainer.visibility = View.GONE
        binding.serverLocalUrlField.setText("")
        binding.serverCertSwitch.isChecked = false
        binding.serverCertFieldContainer.visibility = View.GONE
        binding.serverCertField.setText("")
        binding.serverHeadersSwitch.isChecked = false
        binding.serverHeadersFieldContainer.visibility = View.GONE
        binding.serverHeadersField.setText("")
        setServerType(ServerType.SUBSONIC)
    }

    private fun onNonFirstServerSelected(position: Int) {
        updateActions()
        binding.serverNameField.setText(serverList[position].serverName)
        binding.serverUserField.setText(serverList[position].username)
        binding.serverPublicUrlField.setText(serverList[position].address)
        // Drift: for Jellyfin/Emby the saved "password" is the session: not shown
        val storedPassword = serverList[position].password
        binding.serverPasswordField.setText(if (JellyfinCredential.isCredential(storedPassword)) "" else storedPassword)
        setServerType(serverList[position].serverType)

        /* Optional field */
        val localAddress: String? = serverList[position].localAddress
        if (!localAddress.isNullOrEmpty()) {
            binding.serverLocalUrlSwitch.isChecked = true
            binding.serverLocalUrlFieldContainer.visibility = View.VISIBLE
            binding.serverLocalUrlField.setText(localAddress)
        } else {
            binding.serverLocalUrlSwitch.isChecked = false
            binding.serverLocalUrlFieldContainer.visibility = View.GONE
            binding.serverLocalUrlField.setText("") // migrate old null to string
        }

        /* Optional field */
        val clientCert: String? = serverList[position].clientCert
        if (!clientCert.isNullOrEmpty()) {
            binding.serverCertSwitch.isChecked = true
            binding.serverCertFieldContainer.visibility = View.VISIBLE
            binding.serverCertField.setText(clientCert)
        } else {
            binding.serverCertSwitch.isChecked = false
            binding.serverCertFieldContainer.visibility = View.GONE
            binding.serverCertField.setText("") // migrate old null to string
        }

        /* Optional field */
        val customHeaders: String? = serverList[position].customHeaders
        if (!customHeaders.isNullOrBlank()) {
            binding.serverHeadersSwitch.isChecked = true
            binding.serverHeadersFieldContainer.visibility = View.VISIBLE
            binding.serverHeadersField.setText(customHeaders)
        } else {
            binding.serverHeadersSwitch.isChecked = false
            binding.serverHeadersFieldContainer.visibility = View.GONE
            binding.serverHeadersField.setText("")
        }
        // a saved server that uses any advanced option shows them right away
        setAdvancedOpen(binding.serverLocalUrlSwitch.isChecked || binding.serverCertSwitch.isChecked
            || binding.serverHeadersSwitch.isChecked || serverList[position].isLowSecurity)
        binding.serverPlaintextPassowrd.isChecked = serverList[position].isLowSecurity
    }

    private fun updateSelectedServer(position: Int) {
        if (position == 0) {
            onFirstServerSelected()
            selectedServerPosition = 0 // particularly for the delete button
        } else {
            onNonFirstServerSelected(position)
        }
        binding.serversList.setText(serverList[position].serverName, false)
        binding.serversList.performCompletion()
    }

    @OptIn(UnstableApi::class)
    fun initTestButton() {
        binding.testButton.setOnLongClickListener {
            updateLegacySharedPreferences()
            PlaylistRepository().refreshAllPlaylists()
            requireActivity().finish()
            val tempus = Intent(context, MainActivity::class.java)
            startActivity(tempus)
            return@setOnLongClickListener true
        }
        binding.testButton.setOnClickListener {
            testConnection()
        }
    }

    fun initDeleteButton() {
        binding.deleteButton.setOnClickListener {
            serverViewModel.deleteServer(serverList[selectedServerPosition])
            updateSelectedServer(0)
            Toast.makeText(
                context,
                getString(R.string.la_server_toast_deleted),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    @OptIn(UnstableApi::class)
    fun initOldLoginButton() {
        binding.goToLoginButton.setOnClickListener {
            requireActivity().finish()
            val tempus = Intent(requireActivity(), MainActivity::class.java).apply {
                putExtra("LOGIN_ACTIVITY_INTENT", "open_legacy_login_fragment")
            }
            startActivity(tempus)
        }
    }

    fun initLocalUrlSwitch() {
        binding.serverLocalUrlSwitch.setOnClickListener {
            if (binding.serverLocalUrlSwitch.isChecked) {
                binding.serverLocalUrlFieldContainer.visibility = View.VISIBLE
                // elvis operator because old configs save null
                binding.serverLocalUrlField.setText(serverList[selectedServerPosition].localAddress ?: "")
            } else {
                binding.serverLocalUrlFieldContainer.visibility = View.GONE
                binding.serverLocalUrlField.setText("")
            }

        }
    }

    fun initClientCertSwitch() {
        // Drift: Android lets the app use a certificate only after it is picked in the system window: typing its name is not enough
        binding.serverCertField.setOnClickListener {
            KeyChain.choosePrivateKeyAlias(requireActivity(), { alias ->
                if (alias != null) activity?.runOnUiThread { _binding?.serverCertField?.setText(alias) }
            }, null, null, null, null)
        }
        binding.serverCertSwitch.setOnClickListener {
            if (binding.serverCertSwitch.isChecked) {
                binding.serverCertFieldContainer.visibility = View.VISIBLE
                // elvis operator because old configs save null
                binding.serverCertField.setText(serverList[selectedServerPosition].clientCert ?: "")
            } else {
                binding.serverCertFieldContainer.visibility = View.GONE
                binding.serverCertField.setText("")
            }
        }
    }

    fun initCustomHeadersSwitch() {
        binding.serverHeadersSwitch.setOnClickListener {
            if (binding.serverHeadersSwitch.isChecked) {
                binding.serverHeadersFieldContainer.visibility = View.VISIBLE
                binding.serverHeadersField.setText(serverList[selectedServerPosition].customHeaders ?: "")
            } else {
                // Turning the switch off removes the headers when the server is saved
                binding.serverHeadersFieldContainer.visibility = View.GONE
                binding.serverHeadersField.setText("")
            }
        }
    }

    fun updateLegacySharedPreferences() {

        val s: Server = serverList[selectedServerPosition]

        val serverId: String = s.serverId
        val server: String = s.address
        val user: String = s.username
        val password: String = s.password
        val address: String = s.address
        val localAddress: String = s.localAddress ?: s.address
        val clientCert: String = s.clientCert ?: ""
        val customHeaders: String = s.customHeaders ?: ""

        App.getInstance().preferences.edit { putString("server_id", serverId) }
        App.getInstance().preferences.edit { putString("server", server) }
        App.getInstance().preferences.edit { putString("user", user) }
        App.getInstance().preferences.edit { putString("password", password) }
        App.getInstance().preferences.edit { putString("in_use_server_address", address) }
        App.getInstance().preferences.edit { putString("local_address", localAddress) }
        App.getInstance().preferences.edit { putString("client_cert", clientCert) }
        App.getInstance().preferences.edit { putString("custom_headers", customHeaders) }

        App.getSubsonicClientInstance(true)

    }

    fun initCreateOrUpdateButton() {

        binding.createOrUpdateButton.setOnClickListener {

            // Drift: the name is optional, the server's address stands in for it
            if (binding.serverNameField.text.isNullOrBlank()) {
                val host = binding.serverPublicUrlField.text.toString().trim().toHttpUrlOrNull()?.host
                if (host != null) binding.serverNameField.setText(host)
            }
            if (!inputSanitization()) return@setOnClickListener

            var serverId: String
            if (selectedServerPosition == 0) { // New server: a count would repeat an id after a delete, and the insert replaces
                serverId = UUID.randomUUID().toString()
            } else { // Known server, we use its original primary key (whatever it is set to)
                serverId = serverList[selectedServerPosition].serverId
            }

            val serverType = selectedServerType()
            val newServer = Server(
                serverId = serverId,
                serverName = binding.serverNameField.text.toString(),
                username = binding.serverUserField.text.toString(),
                password = binding.serverPasswordField.text.toString(),
                address = binding.serverPublicUrlField.text.toString().trim(),
                localAddress = binding.serverLocalUrlField.text.toString().trim(),
                timestamp = System.currentTimeMillis(),
                isLowSecurity = binding.serverPlaintextPassowrd.isChecked && serverType == ServerType.SUBSONIC,
                clientCert = binding.serverCertField.text.toString(),
                customHeaders = binding.serverHeadersField.text.toString().trim().ifEmpty { null },
                serverType = serverType
            )

            if (ServerType.isMediaBrowser(serverType)) {
                saveMediaBrowserServer(newServer)
                return@setOnClickListener
            }

            saveServer(newServer)
        }
    }

    /**
     * Drift: for Jellyfin/Emby log in right away and store the session instead of the password.
     * When editing, with an empty password and the same user, the saved session is kept.
     */
    private fun saveMediaBrowserServer(server: Server) {
        val previous = if (selectedServerPosition == 0) null else serverList[selectedServerPosition]
        val stored = previous?.let { JellyfinCredential.parse(it.password) }
        if (server.password.isEmpty() && stored != null && stored.kind == server.serverType
            && previous.username == server.username) {
            saveServer(server.copy(password = stored.encode()))
            return
        }

        binding.createOrUpdateButton.isEnabled = false
        Toast.makeText(context, getString(R.string.drift_server_authenticating), Toast.LENGTH_SHORT).show()
        val appContext = requireContext().applicationContext
        Thread {
            val result = runCatching {
                JellyfinAuthenticator.authenticate(server.address, server.serverType, server.username,
                    server.password, buildAuthClient(server))
            }
            activity?.runOnUiThread {
                _binding?.createOrUpdateButton?.isEnabled = true
                result.onSuccess { credential ->
                    // Drift: a new login revokes the previous token of the same device:
                    // if this is the server in use, the active session switches to the new one right away
                    if (com.eddyizm.tempus.util.Preferences.getServerId() == server.serverId) {
                        com.eddyizm.tempus.util.Preferences.setPassword(credential.encode())
                        App.refreshSubsonicClient()
                    }
                    if (_binding != null) saveServer(server.copy(password = credential.encode()))
                }.onFailure { e ->
                    Toast.makeText(appContext, appContext.getString(R.string.drift_server_auth_failed,
                        (e as? com.eddyizm.tempus.subsonic.jellyfin.JellyfinAuthenticator.AuthException)?.let { a -> appContext.getString(a.reason, *a.args) }
                            ?: e.message ?: e.javaClass.simpleName), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun buildAuthClient(server: Server): OkHttpClient {
        // the headers in the form: the server is not the one in use yet
        val context = ServerContext(listOf(server.address, server.localAddress), server.customHeaders)
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .addNetworkInterceptor(ServerHeaders.Interceptor { url -> ServerHeaders.getHeadersForUrl(url, context) })
        com.eddyizm.tempus.util.ClientCertManager.sslSocketFactory?.let {
            builder.sslSocketFactory(it, com.eddyizm.tempus.util.ClientCertManager.trustManager)
        }
        return builder.build()
    }

    private fun saveServer(newServer: Server) {
        run {
            if (selectedServerPosition == 0) {
                serverViewModel.insertServer(newServer)
                Toast.makeText(
                    context,
                    getString(R.string.la_server_toast_created),
                    Toast.LENGTH_SHORT
                ).show()
                updateSelectedServer(0)
            } else {
                serverViewModel.updateServer(newServer)
                Toast.makeText(
                    context,
                    getString(R.string.la_server_toast_updated),
                    Toast.LENGTH_SHORT
                ).show()
                updateSelectedServer(0)
            }
        }
        // Drift: saved: back to the server list, where a tap signs in
        binding.goToLoginButton.performClick()
    }

    private fun inputSanitization(): Boolean {

        val errMsgEmpty: String = getString(R.string.la_server_field_server_empty_error)
        val errMsgUrl: String = getString(R.string.la_server_field_server_url_error)
        // Drift: in the order of the form (the name is optional and comes from the address)
        if (binding.serverPublicUrlField.text.toString().isEmpty()) {
            binding.serverPublicUrlField.error = errMsgEmpty
            return false
        } else if (!urlSanitization(binding.serverPublicUrlField.text.toString().trim())) {
            binding.serverPublicUrlField.error = errMsgUrl
            return false
        } else if (binding.serverUserField.text.toString().isEmpty()) {
            binding.serverUserField.error = errMsgEmpty
            return false
        } else if (binding.serverPasswordField.text.toString().isEmpty()
            && !hasStoredSession(selectedServerType())) {
            binding.serverPasswordField.error = errMsgEmpty
            return false
        } else if (binding.serverNameField.text.toString().isEmpty()) {
            binding.serverNameField.error = errMsgEmpty
            return false
        } else if (binding.serverLocalUrlSwitch.isChecked
            && binding.serverLocalUrlField.text.toString().isEmpty()) {
            binding.serverLocalUrlField.error = errMsgEmpty
            return false
        } else if (binding.serverLocalUrlSwitch.isChecked
            && !urlSanitization(binding.serverLocalUrlField.text.toString().trim())
        ) {
            binding.serverLocalUrlField.error = errMsgUrl
            return false
        } else if (binding.serverHeadersSwitch.isChecked) {
            val invalidLines = CustomHeaders.invalidLineNumbers(binding.serverHeadersField.text.toString())
            if (invalidLines.isNotEmpty()) {
                binding.serverHeadersField.error =
                    getString(R.string.error_custom_headers_invalid, invalidLines.first().toString())
                return false
            }
        }
        return true
    }

    private fun urlSanitization(url: String): Boolean {
        if (!URLUtil.isValidUrl(url)) {
            return false
        } else if (url.toHttpUrlOrNull() == null) {
            return false
        }
        return true
    }

    /** Drift: the server as typed in the form, to test it before saving. */
    private fun formServer(): Server? {
        if (binding.serverNameField.text.isNullOrBlank()) binding.serverNameField.setText(
            binding.serverPublicUrlField.text.toString().trim().toHttpUrlOrNull()?.host ?: "")
        if (!inputSanitization()) return null
        val base = if (selectedServerPosition == 0) null else serverList[selectedServerPosition]
        val typedPassword = binding.serverPasswordField.text.toString()
        return Server(
            serverId = base?.serverId ?: "test",
            serverName = binding.serverNameField.text.toString(),
            username = binding.serverUserField.text.toString(),
            password = typedPassword.ifEmpty { base?.password ?: "" },
            address = binding.serverPublicUrlField.text.toString().trim(),
            localAddress = binding.serverLocalUrlField.text.toString().trim(),
            timestamp = System.currentTimeMillis(),
            isLowSecurity = binding.serverPlaintextPassowrd.isChecked && selectedServerType() == ServerType.SUBSONIC,
            clientCert = binding.serverCertField.text.toString(),
            customHeaders = binding.serverHeadersField.text.toString().trim().ifEmpty { null },
            serverType = selectedServerType()
        )
    }

    private fun testConnection() {
        val server = formServer() ?: return
        // Jellyfin/Emby with a typed password: the test is a real sign-in (nothing is saved)
        if (ServerType.isMediaBrowser(server.serverType) && !JellyfinCredential.isCredential(server.password)) {
            binding.testButton.isEnabled = false
            Toast.makeText(context, getString(R.string.la_server_toast_connection_testing), Toast.LENGTH_SHORT).show()
            Thread {
                val result = runCatching {
                    JellyfinAuthenticator.check(server.address, server.serverType, server.username, server.password, buildAuthClient(server))
                }
                activity?.runOnUiThread {
                    result.onSuccess { showTestResult(R.string.la_server_toast_connection_success, null, Toast.LENGTH_SHORT) }
                        .onFailure { e -> showTestResult(R.string.la_server_toast_connection_failure, e.message, Toast.LENGTH_LONG) }
                }
            }.start()
            return
        }
        binding.testButton.isEnabled = false
        Toast.makeText(
            context,
            getString(R.string.la_server_toast_connection_testing),
            Toast.LENGTH_SHORT
        ).show()

        SystemRepository().checkUserCredential(
            App.getSubsonicClientInstance(server),
            object : SystemCallback {
                override fun onNetworkFailure(exception: Exception) {
                    showTestResult(
                        R.string.la_server_toast_connection_error,
                        exception.message,
                        Toast.LENGTH_LONG
                    )
                }

                override fun onError(exception: Exception) {
                    // The server answered, so this is not a network fault. With no network at
                    // all it never answered, and the cache makes a 504 of its own that arrives
                    // here instead of through onNetworkFailure.
                    val messageId = if (CacheUtil.isConnected())
                        R.string.la_server_toast_connection_failure
                    else
                        R.string.la_server_toast_connection_error

                    showTestResult(messageId, exception.message, Toast.LENGTH_LONG)
                }

                override fun onSuccess(password: String?, token: String?, salt: String?) {
                    showTestResult(
                        R.string.la_server_toast_connection_success,
                        null,
                        Toast.LENGTH_SHORT
                    )
                }
            }
        )
    }

    // The answer can arrive after the screen is gone. The text is resolved past the guard because
    // getString reaches requireContext, which throws once the fragment is detached.
    private fun showTestResult(messageId: Int, detail: String?, duration: Int) {
        val binding = _binding ?: return
        binding.testButton.isEnabled = true

        val message = getString(messageId) + if (detail == null) "" else "\n" + detail
        Toast.makeText(context, message, duration).show()
    }

    companion object {
        @JvmStatic
        fun newInstance(singlePageMode: Boolean = false): LoginServerFragment =
            LoginServerFragment().apply {
                arguments = Bundle().apply {
                    putBoolean(ARG_SINGLE_PAGE_MODE, singlePageMode)
                }
            }
    }
}